package com.maxim.currency.desktop

import org.junit.Assert.*
import org.junit.Test
import java.awt.Canvas
import java.awt.Frame
import java.awt.event.KeyEvent

class HsvAndEscapeTest {
    @Test fun paletteKeepsHueThroughGrayAndBlack() {
        listOf("00BFFF", "00CC44", "AA22DD", "FF8800").forEach { original ->
            val selected = HsvColor.fromHex(original)
            val gray = selected.withSaturationValue(0f, .5f)
            assertEquals(selected.hue, gray.hue)
            assertEquals(selected.hue, HsvColor.fromHex(gray.hex(), selected).hue)
            val restored = gray.withSaturationValue(selected.saturation, selected.value)
            assertEquals(original, restored.hex())
            val black = selected.withSaturationValue(selected.saturation, 0f)
            assertEquals(selected.hue, black.hue)
            assertEquals(selected.saturation, HsvColor.fromHex("000000", black).saturation)
            assertEquals(original, black.withSaturationValue(selected.saturation, selected.value).hex())
        }
    }

    @Test fun manualAchromaticHexPreservesPriorHue() {
        val cyan = HsvColor.fromHex("00BFFF")
        assertEquals(cyan.hue, HsvColor.fromHex("FFFFFF", cyan).hue)
        assertEquals(cyan.hue, HsvColor.fromHex("808080", cyan).hue)
        assertEquals(cyan.hue, HsvColor.fromHex("000000", cyan).hue)
        assertNotEquals(cyan.hue, HsvColor.fromHex("FF0000", cyan).hue)
    }

    @Test fun escapeRoutesOneActionByPriority() {
        assertEquals(EscapeAction.NONE, escapeAction(Screen.HOME, false, false, false))
        assertEquals(EscapeAction.BACK_HOME, escapeAction(Screen.SETTINGS, false, false, false))
        assertEquals(EscapeAction.BACK_TO_SETTINGS, escapeAction(Screen.CURRENCIES, false, false, false))
        assertEquals(EscapeAction.BACK_TO_SETTINGS, escapeAction(Screen.RATES, false, false, false))
        assertEquals(EscapeAction.EDITOR_BACK, escapeAction(Screen.SETTINGS, false, false, true))
        assertEquals(EscapeAction.DISMISS_DIALOG, escapeAction(Screen.SETTINGS, false, true, false))
        assertEquals(EscapeAction.CANCEL_SHORTCUT, escapeAction(Screen.TEXT_CONVERSION, true, true, false))
    }

    @Test fun dispatcherDoesNotHandleUnrelatedComponents() {
        val dispatcher = ScopedEscapeDispatcher({ null }, { null }, { fail("main"); true },
            { fail("popup"); true })
        val key = KeyEvent(Canvas(), KeyEvent.KEY_PRESSED, 0L, 0, KeyEvent.VK_ESCAPE, '\u001b')
        assertFalse(dispatcher.dispatchKeyEvent(key))
        assertFalse(key.isConsumed)
    }

    @Test fun captureWorksBeforeComposeFocusAndEscapeCancelsIt() {
        val main = Frame()
        val other = Frame()
        try {
            val child = Canvas().also(main::add)
            val outside = Canvas().also(other::add)
            val capture = ShortcutCapture()
            val received = mutableListOf<String>()
            var listening = true
            val dispatcher = ScopedEscapeDispatcher({ main }, { null },
                { listening = false; capture.reset(); true }, { false }, { event ->
                    if (listening) capture.accept(event)?.let(received::add)
                    listening
                })
            fun key(source: Canvas, id: Int, code: Int) = KeyEvent(source, id, 0L, 0, code, KeyEvent.CHAR_UNDEFINED)
            assertFalse(dispatcher.dispatchKeyEvent(key(outside, KeyEvent.KEY_PRESSED, KeyEvent.VK_F9)))
            assertTrue(dispatcher.dispatchKeyEvent(key(child, KeyEvent.KEY_PRESSED, KeyEvent.VK_F8)))
            assertTrue(dispatcher.dispatchKeyEvent(key(child, KeyEvent.KEY_RELEASED, KeyEvent.VK_F8)))
            assertTrue(dispatcher.dispatchKeyEvent(key(child, KeyEvent.KEY_PRESSED, KeyEvent.VK_F9)))
            assertTrue(dispatcher.dispatchKeyEvent(key(child, KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE)))
            assertFalse(dispatcher.dispatchKeyEvent(key(child, KeyEvent.KEY_RELEASED, KeyEvent.VK_F9)))
            assertEquals(listOf("F8"), received)
        } finally { main.dispose(); other.dispose() }
    }

    @Test fun dispatcherRunsOneActionPerPressOnlyInItsWindow() {
        val main = Frame()
        val popup = Frame()
        try {
            val mainChild = Canvas().also(main::add)
            val popupChild = Canvas().also(popup::add)
            var mainActions = 0
            var popupActions = 0
            val dispatcher = ScopedEscapeDispatcher({ main }, { popup },
                { mainActions++; true }, { popupActions++; true })
            fun key(source: Canvas, id: Int) = KeyEvent(source, id, 0L, 0, KeyEvent.VK_ESCAPE, '\u001b')
            assertTrue(dispatcher.dispatchKeyEvent(key(mainChild, KeyEvent.KEY_PRESSED)))
            assertTrue(dispatcher.dispatchKeyEvent(key(mainChild, KeyEvent.KEY_PRESSED)))
            assertEquals(1, mainActions)
            dispatcher.dispatchKeyEvent(key(mainChild, KeyEvent.KEY_RELEASED))
            assertTrue(dispatcher.dispatchKeyEvent(key(popupChild, KeyEvent.KEY_PRESSED)))
            assertEquals(1, popupActions)
        } finally { main.dispose(); popup.dispose() }
    }
}
