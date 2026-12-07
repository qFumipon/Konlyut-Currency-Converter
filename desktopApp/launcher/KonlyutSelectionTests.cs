using System;
using System.IO;
using System.Windows.Forms;

// In-memory checks only: never reads or changes the user's real clipboard.
internal static class KonlyutSelectionTests
{
    private static void Check(bool condition, string name)
    {
        if (!condition) throw new Exception(name);
        Console.WriteLine("PASS " + name);
    }

    private static bool Snapshot(IDataObject source)
    {
        DataObject backup;
        string[] formats, unsupported;
        return KonlyutSelection.TrySnapshot(source, out backup, out formats, out unsupported);
    }

    private static void Main()
    {
        Check(Snapshot(new DataObject()), "empty");
        var plain = new DataObject();
        plain.SetData(DataFormats.UnicodeText, false, "36 426₸");
        plain.SetData(DataFormats.Text, false, "120000 tenge");
        Check(Snapshot(plain), "plain and Unicode text");
        var rich = new DataObject();
        rich.SetData(DataFormats.UnicodeText, false, "25 999₸");
        rich.SetData(DataFormats.Html, false, "<b>25 999₸</b>");
        rich.SetData(DataFormats.Rtf, false, "{\\rtf1 25 999}");
        rich.SetData("Chromium Web Custom MIME Data Format", false,
            new MemoryStream(new byte[] { 1, 2, 3 }));
        Check(Snapshot(rich), "HTML RTF and Chromium companion data");
        var image = new DataObject();
        image.SetData(DataFormats.Bitmap, false, new System.Drawing.Bitmap(1, 1));
        Check(!Snapshot(image), "image is protected");
        var files = new DataObject();
        files.SetData(DataFormats.FileDrop, false, new string[] { "C:\\example.txt" });
        Check(!Snapshot(files), "files are protected");
        var unknown = new DataObject();
        unknown.SetData("unsupported custom object", false, new object());
        Check(!Snapshot(unknown), "unreproducible custom object is protected");
    }
}
