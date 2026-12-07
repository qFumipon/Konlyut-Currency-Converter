package com.maxim.currency.desktop

import com.maxim.currency.data.StyleFileCodec
import com.maxim.currency.domain.ColorRole
import com.maxim.currency.domain.ThemePreset
import org.junit.Assert.*
import org.junit.Test

class ThemeCompatibilityTest {
    @Test fun androidKeypadColorsSurviveDesktopRoundTrip() {
        val androidTheme = ThemePreset(id = "android-sample", name = "Общая тема", mode = "dark")
            .withColor(ColorRole.KEYPAD, false, "123456")
            .withColor(ColorRole.KEY, true, "654321")
            .withColor(ColorRole.MAIN, false, "ABCDEF")
        val imported = StyleFileCodec.decode(StyleFileCodec.encode(androidTheme))
            as StyleFileCodec.DecodeResult.Success
        val reimported = StyleFileCodec.decode(StyleFileCodec.encode(imported.preset.copy(id = "desktop")))
            as StyleFileCodec.DecodeResult.Success
        assertEquals("Общая тема", reimported.preset.name)
        assertEquals("123456", reimported.preset.hex(ColorRole.KEYPAD, false))
        assertEquals("654321", reimported.preset.hex(ColorRole.KEY, true))
        assertEquals("ABCDEF", reimported.preset.hex(ColorRole.MAIN, false))
        assertEquals(ColorRole.entries.size, reimported.preset.light.size)
    }

    @Test fun contrastWarningThresholdUsesActualColors() {
        assertTrue(contrastRatio("000000", "FFFFFF") > 4.5f)
        assertTrue(contrastRatio("777777", "888888") < 4.5f)
    }
}
