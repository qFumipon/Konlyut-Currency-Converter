using System;
using System.Linq;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Automation;
using System.Windows.Forms;

internal static class KonlyutSelection
{
    [DllImport("user32.dll")] private static extern short GetAsyncKeyState(int key);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr window, out uint pid);
    [DllImport("user32.dll")] private static extern uint GetClipboardSequenceNumber();
    [DllImport("user32.dll")] private static extern void keybd_event(byte key, byte scan, uint flags, UIntPtr extra);
    private const uint KeyUp = 2;

    [STAThread]
    private static int Main(string[] args)
    {
        var started = Stopwatch.StartNew();
        try
        {
            uint ownPid;
            int triggerKey;
            if (args.Length != 2 || !UInt32.TryParse(args[0], out ownPid) ||
                !Int32.TryParse(args[1], out triggerKey) || triggerKey < 0 || triggerKey > 255)
                return Fail("invalid_request");
            var foreground = GetForegroundWindow();
            uint foregroundPid;
            GetWindowThreadProcessId(foreground, out foregroundPid);
            if (foregroundPid == 0 || foregroundPid == ownPid) return Fail("own_window_focused");

            string uiaReason;
            var selected = ReadUia(out uiaReason);
            if (!String.IsNullOrWhiteSpace(selected)) return Success("uia", selected);
            if (uiaReason == "protected_field") return Fail(uiaReason);

            string copyReason;
            StringBuilder trace;
            selected = CopyPlainText(foreground, triggerKey, out copyReason, out trace);
            trace.Append(";durationMs=").Append(started.ElapsedMilliseconds);
            if (!String.IsNullOrWhiteSpace(selected)) return Success("clipboard", selected, trace.ToString());
            return Fail(uiaReason + "," + copyReason, trace.ToString());
        }
        catch { return Fail("system_error"); }
    }

    private static string ReadUia(out string reason)
    {
        reason = "uia_selection_unavailable";
        bool patternFound = false;
        bool elementError = false;
        AutomationElement element;
        try { element = AutomationElement.FocusedElement; }
        catch { reason = "uia_focus_error"; return null; }
        for (int depth = 0; element != null && depth < 8; depth++)
        {
            try
            {
                if (element.Current.IsPassword) { reason = "protected_field"; return null; }
                object pattern;
                if (element.TryGetCurrentPattern(TextPattern.Pattern, out pattern))
                {
                    patternFound = true;
                    var ranges = ((TextPattern)pattern).GetSelection();
                    var text = String.Join(" ", ranges.Select(r => r.GetText(4000)).Where(
                        value => !String.IsNullOrWhiteSpace(value)));
                    if (text.Length > 0 && text.Length <= 4000) return text;
                }
            }
            catch { elementError = true; }
            try { element = TreeWalker.ControlViewWalker.GetParent(element); }
            catch { break; }
        }
        reason = elementError ? "uia_element_error" :
            patternFound ? "uia_empty_selection" : "uia_no_text_pattern";
        return null;
    }

    private static string CopyPlainText(IntPtr targetWindow, int triggerKey,
        out string reason, out StringBuilder trace)
    {
        reason = "clipboard_unavailable";
        trace = new StringBuilder("foreground=original");
        try
        {
            var snapshotSequence = GetClipboardSequenceNumber();
            trace.Append(";sequenceSnapshot=").Append(snapshotSequence);
            var original = Clipboard.GetDataObject();
            DataObject backup;
            string[] formats, unsupported;
            if (!TrySnapshot(original, out backup, out formats, out unsupported))
            {
                trace.Append(";formats=").Append(FormatNames(formats));
                trace.Append(";unsupported=").Append(FormatNames(unsupported));
                reason = unsupported.Any(IsProtectedFormat) ? "clipboard_has_non_text_data" :
                    "clipboard_format_not_reproducible";
                trace.Append(";copy=skipped");
                return null;
            }
            trace.Append(";formats=").Append(FormatNames(formats));
            trace.Append(";unsupported=none");
            var beforeSequence = GetClipboardSequenceNumber();
            trace.Append(";sequenceBefore=").Append(beforeSequence);
            if (beforeSequence != snapshotSequence)
            {
                reason = "clipboard_changed_during_backup";
                return null;
            }
            uint capturedSequence = beforeSequence;
            string captured = null;
            try
            {
                var untilRelease = Environment.TickCount + 1200;
                while ((Down(0x11) || Down(0x12) || Down(0x10) || Down(triggerKey)) &&
                    Environment.TickCount < untilRelease) Thread.Sleep(20);
                if (Down(0x11) || Down(0x12) || Down(0x10) || Down(triggerKey))
                {
                    reason = "shortcut_keys_held";
                    trace.Append(";keys=held");
                    return null;
                }
                if (GetForegroundWindow() != targetWindow)
                {
                    reason = "foreground_changed";
                    trace.Append(";foreground=changed");
                    return null;
                }
                if (GetClipboardSequenceNumber() != beforeSequence)
                {
                    reason = "clipboard_changed_before_copy";
                    return null;
                }
                trace.Append(";copy=sent");
                keybd_event(0x11, 0, 0, UIntPtr.Zero);
                keybd_event(0x43, 0, 0, UIntPtr.Zero);
                keybd_event(0x43, 0, KeyUp, UIntPtr.Zero);
                keybd_event(0x11, 0, KeyUp, UIntPtr.Zero);
                var deadline = Environment.TickCount + 1100;
                var lastChange = Environment.TickCount;
                var sequenceChanges = 0;
                while (Environment.TickCount < deadline)
                {
                    Thread.Sleep(30);
                    var sequence = GetClipboardSequenceNumber();
                    if (sequence == beforeSequence) continue;
                    if (sequence != capturedSequence)
                    {
                        capturedSequence = sequence;
                        lastChange = Environment.TickCount;
                        sequenceChanges++;
                    }
                    if (Environment.TickCount - lastChange < 75) continue;
                    captured = Clipboard.ContainsText(TextDataFormat.UnicodeText)
                        ? Clipboard.GetText(TextDataFormat.UnicodeText) :
                        Clipboard.ContainsText() ? Clipboard.GetText() : null;
                    if (GetClipboardSequenceNumber() != capturedSequence)
                    {
                        capturedSequence = GetClipboardSequenceNumber();
                        lastChange = Environment.TickCount;
                        captured = null;
                        continue;
                    }
                    break;
                }
                trace.Append(";sequenceChanges=").Append(sequenceChanges);
                trace.Append(";sequenceAfter=").Append(capturedSequence);
                trace.Append(";unicodeText=").Append(!String.IsNullOrWhiteSpace(captured));
                if (String.IsNullOrWhiteSpace(captured) || captured.Length > 4000)
                {
                    reason = capturedSequence == beforeSequence ? "selection_not_copied" :
                        "copied_without_text";
                    return null;
                }
                return captured;
            }
            finally
            {
                // Never overwrite something the user copied after our read.
                if (capturedSequence != beforeSequence && GetClipboardSequenceNumber() == capturedSequence)
                {
                    if (formats.Length == 0) Clipboard.Clear();
                    else Clipboard.SetDataObject(backup, true);
                    trace.Append(";restore=done");
                }
                else trace.Append(";restore=skipped_sequence_changed");
            }
        }
        catch { reason = "clipboard_error"; trace.Append(";copy=error"); return null; }
    }

    internal static bool TrySnapshot(System.Windows.Forms.IDataObject original, out DataObject backup,
        out string[] formats, out string[] unsupported)
    {
        backup = new DataObject();
        formats = original == null ? new string[0] : original.GetFormats(false) ?? new string[0];
        var bad = new List<string>();
        foreach (var format in formats)
        {
            if (IsProtectedFormat(format)) { bad.Add(format); continue; }
            try
            {
                var data = original.GetData(format, false);
                if (data is string)
                {
                    var value = (string)data;
                    if (value.Length > 4000000) { bad.Add(format); continue; }
                    backup.SetData(format, false, value);
                }
                else if (data is byte[])
                {
                    var bytes = (byte[])data;
                    if (bytes.Length > 8000000) { bad.Add(format); continue; }
                    backup.SetData(format, false, (byte[])bytes.Clone());
                }
                else if (data is Stream)
                {
                    var stream = (Stream)data;
                    if (!stream.CanRead || !stream.CanSeek || stream.Length > 8000000)
                    { bad.Add(format); continue; }
                    var position = stream.Position;
                    var copy = new MemoryStream();
                    try
                    {
                        stream.Position = 0;
                        stream.CopyTo(copy);
                    }
                    finally { stream.Position = position; }
                    copy.Position = 0;
                    backup.SetData(format, false, copy);
                }
                else bad.Add(format);
            }
            catch { bad.Add(format); }
        }
        unsupported = bad.ToArray();
        return bad.Count == 0;
    }

    private static bool IsProtectedFormat(string format)
    {
        return new[] { DataFormats.Bitmap, DataFormats.FileDrop, DataFormats.Dib,
            DataFormats.EnhancedMetafile, DataFormats.MetafilePict, DataFormats.WaveAudio,
            "PNG", "JFIF", "image/png", "image/jpeg", "FileName", "FileNameW",
            "Shell IDList Array", "FileGroupDescriptor", "FileGroupDescriptorW", "FileContents" }
            .Contains(format, StringComparer.OrdinalIgnoreCase);
    }

    private static string FormatNames(IEnumerable<string> formats)
    {
        return String.Join(",", formats.Take(24).Select(format =>
            new String(format.Take(60).Where(c => Char.IsLetterOrDigit(c) ||
                c == ' ' || c == '_' || c == '-' || c == '.').ToArray())));
    }

    private static bool Down(int key) { return (GetAsyncKeyState(key) & 0x8000) != 0; }
    private static int Success(string method, string text, string details = "")
    {
        Console.Write("OK|" + method + "|" + Convert.ToBase64String(Encoding.UTF8.GetBytes(text)) +
            "|" + Convert.ToBase64String(Encoding.UTF8.GetBytes(details)));
        return 0;
    }
    private static int Fail(string reason, string details = "")
    {
        Console.Write("ERR|" + reason + "|" + Convert.ToBase64String(Encoding.UTF8.GetBytes(details)));
        return 1;
    }
}
