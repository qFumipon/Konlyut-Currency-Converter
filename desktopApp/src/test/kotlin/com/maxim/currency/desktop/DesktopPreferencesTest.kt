package com.maxim.currency.desktop

import org.junit.Assert.*
import org.junit.Test

class DesktopPreferencesTest {
    @Test fun oldProfilesKeepTheirSettings() {
        val prefs = DesktopPreferences.decode("""{"expandSettings":true,"hotkey":"Ctrl+Shift+K"}""")
        assertEquals(100, prefs.homeScale)
        assertFalse(prefs.compactSidebar)
        assertFalse(prefs.encode().contains("expandSettings"))
        assertEquals("Ctrl+Shift+K", prefs.hotkey)
    }

    @Test fun sidebarAndHomeScaleAreIndependentOfBounds() {
        assertEquals((75..150 step 5).toList(), HOME_SCALES.toList())
        for (scale in HOME_SCALES) for (compact in listOf(false, true)) for (width in listOf(500, 1400)) {
            val prefs = DesktopPreferences(x = 0, y = 0, width = width, height = 360,
                compactSidebar = compact, homeScale = scale)
            assertEquals(prefs, DesktopPreferences.decode(prefs.encode()))
            assertEquals(compact, DesktopPreferences.decode(prefs.copy(homeScale = 100).encode()).compactSidebar)
        }
    }

    @Test fun invalidScaleDoesNotResetOtherPreferences() {
        for (bad in listOf("0", "76", "151", "null", "{}", "99.5", "99999999999")) {
            val prefs = DesktopPreferences.decode("""{"compactSidebar":true,"homeScale":$bad,"minimizeToTray":true}""")
            assertEquals(100, prefs.homeScale)
            assertTrue(prefs.compactSidebar && prefs.minimizeToTray)
        }
    }

    @Test fun sliderOnlySelectsPersistableSteps() {
        for (step in HOME_SCALES) {
            assertEquals(step, nearestHomeScale(step + 2.4f))
            assertEquals(step, nearestHomeScale(step - 2.4f))
        }
        assertEquals(75, nearestHomeScale(0f))
        assertEquals(150, nearestHomeScale(200f))
    }

    @Test fun generalGroupsAreNotSeparateRoutes() {
        assertEquals(setOf(Screen.HOME, Screen.SETTINGS, Screen.CURRENCIES, Screen.RATES,
            Screen.REMEMBERED, Screen.TEXT_CONVERSION, Screen.STEAM), Screen.entries.toSet())
    }
}
