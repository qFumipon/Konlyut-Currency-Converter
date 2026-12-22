package com.maxim.currency.desktop

import com.maxim.currency.desktop.steam.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SteamPlacementTest {
    @Test fun release110ProfileSurvivesUpgrade() {
        val storage = DesktopStorage(folder.root.toPath())
        val desktop = DesktopPreferences(true, true, true, "Ctrl+Alt+P", 40, 50, 900, 600)
        storage.write("desktop.json", desktop.encode())
        val source = com.maxim.currency.data.RateSources.all.last().id
        storage.write("settings.json", """{"language":"en","selected":["EUR","KZT"],"active":"KZT","amount":"777",
            "currencyPreferences":{"$":"USD"},"theme":"dark","presets":[{"id":"mine","name":"Oak"}],
            "presetId":"mine","rateSourceId":"$source","updateMode":"manual"}""")
        storage.write("steam.json", """{"auto":true,"target":"EUR","source":"KZT","beside":false,"previous":true,
            "warningVersion":$STEAM_WARNING_VERSION,"shortcutEnabled":true,"shortcut":"Ctrl+Alt+L","shortcutVersion":2}""")
        val controller = DesktopController(storage, DesktopRateTransport { error("Offline") })
        val steam = SteamExperiment(controller, storage)
        try {
            assertEquals(desktop, controller.desktop.value)
            with(controller.settings.value) {
                assertEquals(listOf("EUR","KZT"), selected)
                assertEquals("KZT", active)
                assertEquals("777", amount)
                assertEquals("en", language)
                assertEquals("dark", theme)
                assertEquals("Oak", preset.name)
                assertEquals("USD", currencyPreferences["$"])
                assertEquals(source, rateSourceId)
                assertEquals("manual", updateMode)
            }
            with(steam.preferences) {
                assertTrue(active && previous && shortcutEnabled)
                assertEquals("Ctrl+Alt+L", shortcut)
                assertEquals("EUR", target)
                assertEquals("KZT", this.source)
                assertTrue(fullPage)
                assertEquals(PricePlacement.BELOW, placement)
                assertEquals(this, SteamPreferences.decode(encode(), controller.catalogByCode.keys))
            }
        } finally { steam.close(); controller.close() }
    }
    @get:Rule val folder=TemporaryFolder()
    private val saved=SteamPreferences(target="KZT",source="USD",previous=true,fullPage=true,shortcutEnabled=true,
        enabled=true,warningVersion=STEAM_WARNING_VERSION)
    private fun migrated(storage: DesktopStorage) = migrateSteamAppearance(storage,"""{"beside":false}""",
        saved.copy(placement=PricePlacement.BELOW))

    @Test fun v1GlobalSettingsAndOneTimeMigration() {
        val storage=DesktopStorage(folder.root.toPath())
        val raw="""{"version":1,"active":1,"profiles":[{},{"rules":{"BASE":{"enabled":true,"values":{"POSITION":"right","SIZE":"15","COLOR":"#81EFEF","CODE":"on"}}}}]}"""
        storage.write("steam-appearance-v1.json",raw)
        val simple=migrated(storage)
        assertEquals(saved.copy(placement=PricePlacement.BESIDE,size="large",priceColor="#81EFEF",currencyCode=true),simple)
        assertEquals(raw,storage.read("steam-appearance-v1.json"))
        for(mode in PricePlacement.entries) {
            val current=simple.copy(placement=mode,priceColor="#123456")
            val decoded=SteamPreferences.decode(current.encode(),setOf("USD","KZT"))
            assertEquals(current,migrateSteamAppearance(storage,current.encode(),decoded))
        }
    }

    @Test fun conflictingOrUnreadableRulesKeepData() {
        val storage=DesktopStorage(folder.root.toPath())
        storage.write("steam-appearance-v1.json","invalid")
        val key="steam-appearance-v2.json"
        val raw="""{"version":2,"format":"profiles","active":0,"profiles":[{"rules":{"BASE":{"enabled":true,"values":{"SIZE":"20","COLOR":"bad","POSITION":"below"}}},"blocks":{"HOME":{"FX":{"POSITION":"right"}}}}]}"""
        storage.write(key,raw)
        assertEquals(saved,migrated(storage))
        assertEquals(raw,storage.read(key))
        for(text in listOf("invalid"," ".repeat(262145),raw.replace("right","above"))) {
            storage.write(key,text)
            assertEquals(saved,migrated(storage))
            assertEquals(text,storage.read(key))
        }
    }
}
