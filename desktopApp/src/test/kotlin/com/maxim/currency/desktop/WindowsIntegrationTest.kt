package com.maxim.currency.desktop

import org.junit.Assert.*
import org.junit.Test
import java.awt.Rectangle
import java.nio.file.Files
import java.util.Base64

class WindowsIntegrationTest {
    @Test fun preferencesSurviveRestartAndOldKeypadSettingIsIgnored() {
        val saved = DesktopPreferences(expandSettings = true, minimizeToTray = true,
            hotkeyEnabled = true, hotkey = "Ctrl+Shift+F8", x = -1400, y = 180, width = 620, height = 750)
        assertEquals(saved, DesktopPreferences.decode(saved.encode()))
        assertEquals(DesktopPreferences(), DesktopPreferences.decode("{\"keypad\":false}"))
        assertEquals(DesktopPreferences(), DesktopPreferences.decode("{invalid"))
        val migrated = DesktopPreferences.decode("{\"alwaysOnTop\":true,\"width\":520,\"height\":640}")
        assertFalse(migrated.expandSettings)
        assertFalse(migrated.encode().contains("alwaysOnTop"))
        assertNull(migrated.width)
        assertNull(migrated.height)
    }

    @Test fun compactSizeAndTrayMenuStayInsideTheChosenWorkArea() {
        val area = Rectangle(-1280, 40, 1280, 960)
        val prefs = DesktopPreferences(x=-600, y=700, width=550, height=380)
        val restored = validatedWindowBounds(DesktopPreferences.decode(prefs.encode()), listOf(area))!!
        assertEquals(java.awt.Dimension(550, 380), restored.size)
        assertTrue(area.contains(restored))
        for (x in listOf(area.x, -1)) for (y in listOf(0, 1030)) {
            val size = java.awt.Dimension(202, 119)
            val anchor = trayMenuPosition(java.awt.Point(x, y), size, area)
            assertTrue(area.contains(Rectangle(anchor, size)))
        }
    }

    @Test fun missingMonitorClampsSavedWindowToVisibleScreen() {
        val saved = DesktopPreferences(x = -3000, y = 2000, width = 600, height = 700)
        val actual = validatedWindowBounds(saved, listOf(Rectangle(0, 0, 1920, 1080)))!!
        assertTrue(actual.x >= 0)
        assertTrue(actual.y < 1080)
        assertEquals(600, actual.width)
        assertEquals(700, actual.height)
    }

    @Test fun shortcutParserAcceptsPlainModifiedFunctionAndNumpadKeys() {
        assertEquals("Ctrl+Alt+C", Hotkey.parse("Ctrl+Alt+C")?.label)
        assertEquals("Ctrl+Shift+F8", Hotkey.parse("Ctrl+Shift+F8")?.label)
        for (label in listOf("F8", "F9", "INSERT", "C", "NumPad 5", "Ctrl+C",
            "Ctrl+Shift+X", "Alt+C", "Shift+F9")) assertNotNull(label, Hotkey.parse(label))
        assertNull(Hotkey.parse("Ctrl+Ctrl+C"))
        assertNull(Hotkey.parse("Ctrl+Alt+Delete"))
        assertTrue(Hotkey.needsTypingWarning("C"))
        assertTrue(Hotkey.needsTypingWarning("Insert"))
        assertTrue(Hotkey.needsTypingWarning("NumPad 5"))
        assertFalse(Hotkey.needsTypingWarning("F8"))
        assertFalse(Hotkey.needsTypingWarning("Ctrl+C"))
    }

    @Test fun shortcutCaptureLabelsPhysicalKeysWithoutMandatoryModifiers() {
        fun label(key: Int, modifiers: Int = 0): String? = shortcutLabel(
            java.awt.event.KeyEvent(java.awt.Canvas(), java.awt.event.KeyEvent.KEY_PRESSED,
                0L, modifiers, key, java.awt.event.KeyEvent.CHAR_UNDEFINED))
        assertEquals("C", label(java.awt.event.KeyEvent.VK_C))
        assertEquals("F8", label(java.awt.event.KeyEvent.VK_F8))
        assertEquals("Insert", label(java.awt.event.KeyEvent.VK_INSERT))
        assertEquals("NumPad 5", label(java.awt.event.KeyEvent.VK_NUMPAD5))
        assertEquals("Ctrl+C", label(java.awt.event.KeyEvent.VK_C,
            java.awt.event.KeyEvent.CTRL_DOWN_MASK))
        assertEquals("Ctrl+Shift+X", label(java.awt.event.KeyEvent.VK_X,
            java.awt.event.KeyEvent.CTRL_DOWN_MASK or java.awt.event.KeyEvent.SHIFT_DOWN_MASK))
    }

    @Test fun captureKeepsPressModifiersThroughReleaseAndClearsPendingKeysOnCancel() {
        val capture = ShortcutCapture()
        val source = java.awt.Canvas()
        fun key(id: Int, code: Int, modifiers: Int = 0) = capture.accept(
            java.awt.event.KeyEvent(source, id, 0L, modifiers, code, java.awt.event.KeyEvent.CHAR_UNDEFINED))
        val pressed = java.awt.event.KeyEvent.KEY_PRESSED
        val released = java.awt.event.KeyEvent.KEY_RELEASED
        val ctrl = java.awt.event.KeyEvent.CTRL_DOWN_MASK
        val alt = java.awt.event.KeyEvent.ALT_DOWN_MASK
        val shift = java.awt.event.KeyEvent.SHIFT_DOWN_MASK
        for ((code, modifiers, expected) in listOf(
            Triple(java.awt.event.KeyEvent.VK_C, ctrl or alt, "Ctrl+Alt+C"),
            Triple(java.awt.event.KeyEvent.VK_C, ctrl or shift, "Ctrl+Shift+C"),
            Triple(java.awt.event.KeyEvent.VK_Q, alt, "Alt+Q"),
            Triple(java.awt.event.KeyEvent.VK_F8, 0, "F8"),
            Triple(java.awt.event.KeyEvent.VK_F9, 0, "F9"))) {
            assertNull(key(pressed, code, modifiers))
            assertNull(key(pressed, code, 0))
            assertEquals(expected, key(released, code))
            assertNull(key(released, code))
        }
        assertNull(key(pressed, java.awt.event.KeyEvent.VK_WINDOWS))
        assertNull(key(pressed, java.awt.event.KeyEvent.VK_F8))
        assertNull(key(released, java.awt.event.KeyEvent.VK_WINDOWS))
        assertEquals("Win+F8", key(released, java.awt.event.KeyEvent.VK_F8))
        assertNotNull(Hotkey.parse("Win+F8"))
        assertNull(key(pressed, java.awt.event.KeyEvent.VK_C))
        capture.reset()
        assertNull(key(released, java.awt.event.KeyEvent.VK_C))
    }

    @Test fun integratedBuildUsesItsOwnWindowsProfile() {
        assertEquals("Konlyut", windowsProfileName(integratedTest = false, experimental = false))
        assertEquals("Konlyut Steam Test", windowsProfileName(integratedTest = false, experimental = true))
        assertEquals("Konlyut Integrated Test", windowsProfileName(integratedTest = true, experimental = false))
        assertEquals("Konlyut Integrated Test", windowsProfileName(integratedTest = true, experimental = true))
    }

    @Test fun globalShortcutConflictsUseWindowsModifierAndKeyIdentity() {
        assertTrue(conflictingShortcuts("Ctrl+Alt+X", true, "alt+ctrl+x", true))
        assertFalse(conflictingShortcuts("Ctrl+Alt+X", false, "alt+ctrl+x", true))
        assertFalse(conflictingShortcuts("Ctrl+Alt+X", true, "Ctrl+Alt+C", true))
        assertFalse(conflictingShortcuts("F8", true, "Win+F8", true))
    }

    @Test fun shortcutChangesKeepPreviousPreferenceOnRegistrationFailure() {
        val previous = DesktopPreferences(hotkeyEnabled = true, hotkey = "F8")
        val registrations = mutableListOf<String?>()
        fun register(label: String?): String? {
            registrations += label
            return "occupied".takeIf { label == "F9" }
        }
        val failed = changeShortcut(previous, previous.copy(hotkey = "F9"), ::register)
        assertEquals(ShortcutUpdate(previous,"occupied"), failed)
        assertEquals(listOf("F9","F8"), registrations)

        val defaults = changeShortcut(previous, previous.copy(hotkey = DesktopPreferences().hotkey), ::register)
        assertEquals("Ctrl+Alt+C", defaults.preferences.hotkey)
        assertNull(defaults.error)
        val disabled = changeShortcut(defaults.preferences, defaults.preferences.copy(hotkeyEnabled = false), ::register)
        assertNull(registrations.last())
        val changedWhileDisabled = changeShortcut(disabled.preferences, disabled.preferences.copy(hotkey = "Alt+Q"), ::register)
        assertFalse(changedWhileDisabled.preferences.hotkeyEnabled)
        assertEquals(listOf("Alt+Q",null), registrations.takeLast(2))
        val restarted = DesktopPreferences.decode(changedWhileDisabled.preferences.encode())
        val reenabled = changeShortcut(restarted, restarted.copy(hotkeyEnabled = true), ::register)
        assertTrue(reenabled.preferences.hotkeyEnabled)
        assertEquals("Alt+Q", registrations.last())
    }

    @Test fun onlyOneDesktopInstanceOwnsTheLock() {
        val directory = Files.createTempDirectory("konlyut-instance-")
        DesktopSingleInstance(directory).use { first ->
            assertTrue(first.acquired)
            DesktopSingleInstance(directory).use { second ->
                assertFalse(second.acquired)
                assertTrue(second.notifyExisting())
            }
        }
        DesktopSingleInstance(directory).use { assertTrue(it.acquired) }
    }

    @Test fun selectionProtocolDistinguishesUiaClipboardAndFailure() {
        val value = Base64.getEncoder().encodeToString("36 426₸".toByteArray())
        assertEquals("36 426₸", WindowsIntegration.decodeSelectionResult("OK|uia|$value", 0).text)
        assertEquals("clipboard", WindowsIntegration.decodeSelectionResult("OK|clipboard|$value", 0).method)
        assertEquals("uia_selection_unavailable,clipboard_has_non_text_data",
            WindowsIntegration.decodeSelectionResult(
                "ERR|uia_selection_unavailable,clipboard_has_non_text_data", 1).reason)
        assertEquals("invalid_selection_response",
            WindowsIntegration.decodeSelectionResult("OK|uia|not-base64", 0).reason)
    }

    @Test fun lateSelectionCannotReplaceNewerResult() {
        val gate = ConversionRequestGate()
        val first = gate.begin()
        val second = gate.begin()
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
    }
}
