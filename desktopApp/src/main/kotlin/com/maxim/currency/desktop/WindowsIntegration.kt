package com.maxim.currency.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import java.awt.event.KeyEvent
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities

internal data class Hotkey(val modifiers: Int, val virtualKey: Int, val label: String) {
    companion object {
        fun needsTypingWarning(label: String): Boolean = !label.contains('+') &&
            !label.uppercase(java.util.Locale.ROOT).matches(Regex("F([1-9]|1[0-9]|2[0-4])"))
        fun parse(label: String): Hotkey? {
            val parts = label.uppercase(java.util.Locale.ROOT).split('+').map(String::trim)
            if (parts.isEmpty() || parts.any(String::isEmpty) || parts.size != parts.distinct().size) return null
            val key = parts.last()
            val modifiers = parts.dropLast(1).fold(0) { flags, part ->
                flags or when (part) {
                    "CTRL" -> WinUser.MOD_CONTROL
                    "ALT" -> WinUser.MOD_ALT
                    "SHIFT" -> WinUser.MOD_SHIFT
                    "WIN" -> WinUser.MOD_WIN
                    else -> return null
                }
            }
            val code = when {
                key.length == 1 && key[0] in 'A'..'Z' -> KeyEvent.VK_A + key[0].code - 'A'.code
                key.length == 1 && key[0] in '0'..'9' -> KeyEvent.VK_0 + key[0].code - '0'.code
                key.matches(Regex("F([1-9]|1[0-9]|2[0-4])")) -> 0x70 + key.drop(1).toInt() - 1
                key.matches(Regex("NUMPAD [0-9]")) -> 0x60 + key.last().digitToInt()
                key == "INSERT" -> 0x2D
                key == "DELETE" -> 0x2E
                key == "HOME" -> 0x24
                key == "END" -> 0x23
                key == "PAGEUP" -> 0x21
                key == "PAGEDOWN" -> 0x22
                else -> return null
            }
            if (key == "DELETE" && modifiers and WinUser.MOD_CONTROL != 0 &&
                modifiers and WinUser.MOD_ALT != 0) return null
            return Hotkey(modifiers or WinUser.MOD_NOREPEAT, code,
                (parts.dropLast(1).map { it.lowercase().replaceFirstChar(Char::uppercase) } +
                    key.let { if (it.startsWith("NUMPAD ")) "NumPad ${it.last()}" else it }).joinToString("+"))
        }
    }
}

internal data class ShortcutUpdate(val preferences: DesktopPreferences, val error: String? = null)

internal fun changeShortcut(saved: DesktopPreferences, candidate: DesktopPreferences,
    register: (String?) -> String?): ShortcutUpdate {
    val error = registerShortcutChange(saved.hotkey, saved.hotkeyEnabled,
        candidate.hotkey, candidate.hotkeyEnabled, register)
    return ShortcutUpdate(if (error == null) candidate else saved, error)
}

internal fun registerShortcutChange(saved: String, savedEnabled: Boolean, candidate: String,
    enabled: Boolean, register: (String?) -> String?): String? {
    val trial = candidate.takeIf { enabled || candidate != saved }
    val error = register(trial)
    if (error != null) {
        val restoreError = register(saved.takeIf { savedEnabled })
        return if (restoreError == null) error else "Previous shortcut unavailable"
    }
    if (!enabled && trial != null) register(null)
    return null
}

internal fun conflictingShortcuts(candidate: String, enabled: Boolean, other: String, otherEnabled: Boolean): Boolean {
    if (!enabled || !otherEnabled) return false
    val first = Hotkey.parse(candidate) ?: return false
    val second = Hotkey.parse(other) ?: return false
    return first.modifiers == second.modifiers && first.virtualKey == second.virtualKey
}

/** Registers one explicit system hotkey; no keyboard hook or key polling. */
internal class GlobalHotkey(private val onPressed: () -> Unit) : AutoCloseable {
    private val id = 0x4B4F
    @Volatile private var worker: Thread? = null
    private var threadId = 0
    private var active: Hotkey? = null

    @Synchronized fun configure(label: String?): String? {
        if (label == null) { close(); return null }
        val requested = Hotkey.parse(label) ?: return "Invalid shortcut"
        if (active?.let { it.modifiers == requested.modifiers && it.virtualKey == requested.virtualKey } == true) return null
        val ready = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val candidateId = AtomicInteger()
        var registered = false
        val candidate = Thread({
            val user = User32.INSTANCE
            val message = WinUser.MSG()
            try {
                // Create the thread message queue before another thread can send WM_QUIT.
                user.PeekMessage(message, null, 0, 0, 0)
                candidateId.set(Kernel32.INSTANCE.GetCurrentThreadId())
                if (!cancelled.get())
                    registered = user.RegisterHotKey(null, id, requested.modifiers, requested.virtualKey)
            } finally { ready.countDown() }
            if (!registered) return@Thread
            val owner = Thread.currentThread()
            try {
                while (!cancelled.get() && user.GetMessage(message, null, 0, 0) > 0) {
                    if (message.message == WinUser.WM_HOTKEY && message.wParam.toInt() == id)
                        SwingUtilities.invokeLater {
                            if (worker === owner) runCatching { onPressed() }
                        }
                }
            } finally { user.UnregisterHotKey(null, id) }
        }, "Konlyut global shortcut").apply { isDaemon = true }
        candidate.start()
        if (!ready.await(3, TimeUnit.SECONDS) || !registered) {
            cancelled.set(true)
            candidateId.get().takeIf { it != 0 }?.let { User32.INSTANCE.PostThreadMessage(it, WinUser.WM_QUIT, null, null) }
            return "Shortcut is already used or unavailable"
        }
        val oldId = threadId
        worker = candidate
        threadId = candidateId.get()
        active = requested
        if (oldId != 0) User32.INSTANCE.PostThreadMessage(oldId, WinUser.WM_QUIT, null, null)
        return null
    }

    @Synchronized override fun close() {
        val previous = worker
        worker = null
        if (threadId != 0) User32.INSTANCE.PostThreadMessage(threadId, WinUser.WM_QUIT, null, null)
        previous?.takeIf { it !== Thread.currentThread() }?.join(1_000)
        threadId = 0
        active = null
    }
}

internal object WindowsIntegration {
    private const val RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    fun systemDark(): Boolean = runCatching {
        Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER,
            "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
            "AppsUseLightTheme") == 0
    }.getOrElse {
        val color = javax.swing.UIManager.getColor("Panel.background")
        color != null && color.red + color.green + color.blue < 384
    }
    fun packagedExecutable(): Path? = Path.of(System.getProperty("user.dir"), "Konlyut.exe")
        .takeIf(Files::isRegularFile)

    fun setAutoStart(enabled: Boolean): String? = runCatching {
        val entry = when {
            SteamBuild.portable -> "KonlyutPortable"
            SteamBuild.integratedTest -> "KonlyutIntegratedTest"
            else -> "Konlyut"
        }
        if (enabled) {
            val executable = packagedExecutable() ?: error("Autostart requires the packaged Konlyut.exe")
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, RUN_KEY,
                entry, "\"${executable.toAbsolutePath()}\"")
        } else if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN_KEY, entry)) {
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, entry)
        }
    }.exceptionOrNull()?.message

    data class SelectionRead(val text: String? = null, val method: String? = null,
        val reason: String? = null, val diagnostics: String = "")

    internal fun decodeSelectionResult(output: String, exitCode: Int): SelectionRead = runCatching {
        val fields = output.trim().split('|', limit = 4)
        fun details(index: Int) = fields.getOrNull(index)?.let { encoded ->
            runCatching { String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8).take(2000) }
                .getOrDefault("")
        }.orEmpty()
        if (exitCode != 0) return SelectionRead(reason = fields.getOrNull(1) ?: "selection_failed",
            diagnostics = details(2))
        if (fields.size < 3 || fields[0] != "OK" || fields[2].length > 6000)
            return SelectionRead(reason = "invalid_selection_response")
        val selected = String(Base64.getDecoder().decode(fields[2]), StandardCharsets.UTF_8)
        SelectionRead(selected.takeIf { it.length in 1..4000 }, fields[1],
            if (selected.isBlank()) "selection_empty" else null, details(3))
    }.getOrElse { SelectionRead(reason = "invalid_selection_response") }

    /** UI Automation first; a guarded plain-text clipboard copy is the fallback. */
    fun selectedText(shortcut: String): SelectionRead = runCatching {
        val helper = Path.of(System.getProperty("user.dir"), "app", "KonlyutSelection.exe")
            .takeIf(Files::isRegularFile) ?: return SelectionRead(reason = "helper_missing")
        val trigger = Hotkey.parse(shortcut)?.virtualKey ?: 0
        val process = ProcessBuilder(helper.toString(), ProcessHandle.current().pid().toString(),
            trigger.toString())
            .redirectErrorStream(true).start()
        if (!process.waitFor(7, TimeUnit.SECONDS)) {
            process.destroyForcibly(); return SelectionRead(reason = "selection_timeout")
        }
        decodeSelectionResult(process.inputStream.bufferedReader().use { it.readText() },
            process.exitValue())
    }.getOrElse { SelectionRead(reason = "selection_system_error") }
}
