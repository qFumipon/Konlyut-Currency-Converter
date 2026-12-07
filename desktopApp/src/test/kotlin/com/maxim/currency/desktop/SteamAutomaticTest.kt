package com.maxim.currency.desktop

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxim.currency.data.RateSources
import com.maxim.currency.desktop.steam.*
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.nio.file.Path
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SteamAutomaticTest {
    @get:Rule val folder = TemporaryFolder()

    private class Host : SteamHost {
        var installed = true
        var live = false
        var launches = 0
        var busy = false
        override fun running() = live
        override fun paths() = if (installed) listOf(Path.of("Steam", "steam.exe")) else emptyList()
        override fun startupRegistration() = "registered"
        override fun restartWithDebugging(allowed: () -> Boolean): String {
            check(live)
            if (busy) return "steam_busy"
            live = false
            return startWithDebugging(allowed)
        }
        override fun startWithDebugging(allowed: () -> Boolean): String {
            check(!live && allowed())
            launches++
            live = true
            return "starting"
        }
    }

    private class Link : StoreConnection {
        var pid = 100L
        var state = "debug_port_missing"
        var probes = 0
        var removed = 0
        var inspections = 0
        var insertions = 0
        var labels = listOf<String>()
        var color = ""
        var path = "/search/"
        var disconnected = 0
        var nextInspect: String? = null
        val traceSettings = mutableListOf<String>()
        override fun disconnect() { disconnected++ }
        val page get() = SteamTarget(URI("https://store.steampowered.com$path"),
            URI("ws://127.0.0.1:8080/devtools/page/P$pid"), pid)
        override fun probe(): SteamProbe {
            probes++
            return SteamProbe(state, if (state=="connected") page else null)
        }
        override fun evaluate(target: SteamTarget, action: String, arguments: List<String>): JsonObject {
            assertEquals(page,target)
            return when(action) {
                "inspect" -> { inspections++; java.util.UUID.fromString(arguments[0]); JsonParser.parseString(nextInspect ?: """{"state":"batch","doc":"doc","items":[
                    {"id":"1","value":"500 ₸"},{"id":"2","value":"1 USD"},{"id":"3","value":"100 RUB"},
                    {"id":"4","value":"10–20 EUR"},{"id":"5","value":"$59.99"},
                    {"id":"6","value":"10 899,00₸"},{"id":"7","value":"5 084,00₸"},{"id":"8","value":"18 179,00₸"},
                    {"id":"9","value":"25 000,00₸"},{"id":"10","value":"3 999₸ / мес."}]}""").asJsonObject }
                "insert" -> {
                    insertions++
                    color = arguments[4]
                    labels = JsonParser.parseString(arguments[1]).asJsonArray.map { it.asJsonObject["label"].asString }
                    JsonObject().apply { addProperty("state","processed");addProperty("shown",labels.size) }
                }
                "remove" -> JsonObject().apply { removed++;addProperty("state","removed") }
                "tracePrices" -> JsonObject().apply {
                    traceSettings += arguments.single()
                    addProperty("state", "traced")
                }
                else -> error(action)
            }
        }
    }

    private fun setup(cached: Boolean = false, test: (SteamExperiment,Host,Link) -> Unit) =
        withRates(cached) { app, host, link, _ -> test(app, host, link) }

    private fun withRates(cached: Boolean, test: (SteamExperiment,Host,Link,DesktopController) -> Unit) {
        val storage = DesktopStorage(folder.root.toPath())
        if(cached) {
            val rates = JsonObject().apply {
                repeat(100){ addProperty("A"+('A'+it/26)+('A'+it%26),1) }
                addProperty("USD",1);addProperty("KZT",500);addProperty("EUR",1);addProperty("CNY",7);addProperty("RUB",90);addProperty("CAD",2)
            }
            val payload = JsonObject().apply {addProperty("base","USD");addProperty("timestamp",1790000000);add("rates",rates)}
            storage.write("rates-v2.json",JsonObject().apply {
                addProperty("sourceId",RateSources.FUN);addProperty("payload",payload.toString());addProperty("fetchedAt",1790000000)
            }.toString())
        }
        val host=Host(); val link=Link()
        val controller=DesktopController(storage, DesktopRateTransport {
            val payload = JsonParser.parseString(storage.read("rates-v2.json")).asJsonObject.get("payload").asString
            val updated = JsonParser.parseString(payload).asJsonObject
            updated.addProperty("timestamp", 1790000050)
            updated.getAsJsonObject("rates").addProperty("KZT", 625)
            RateHttpResponse(200, updated.toString())
        }) { 1790000100 }
        val app=SteamExperiment(controller,storage,link,host,0, formatLocale = Locale.forLanguageTag("ru-RU"))
        try {test(app,host,link,controller)} finally {app.close();controller.close()}
    }

    @Test fun visibilityShortcutDoesNotEnableIntegrationOrProcessHiddenPrices() = withRates(cached=true) { app, host, link, controller ->
        app.togglePrices()
        assertFalse(app.pricesHidden.value)
        assertEquals(0, link.probes)
        app.acceptWarning(true)
        host.live = true
        link.state = "connected"
        assertEquals("connected", app.cycle().state)
        val inserted = link.insertions
        val inspected = link.inspections
        app.togglePrices()
        assertEquals("prices_hidden", app.cycle().state)
        assertEquals(1, link.removed)
        assertTrue(app.preferences.enabled)
        val disconnected = link.disconnected
        link.path = "/bundle/12/"
        app.setTarget("KZT")
        runBlocking { controller.refresh(force=true) }
        link.nextInspect = """{"state":"batch","doc":"new","items":[{"id":"0","value":"1 USD"}]}"""
        repeat(3) { assertEquals("prices_hidden", app.cycle().state) }
        assertEquals(inspected, link.inspections)
        assertEquals(inserted, link.insertions)
        assertEquals(disconnected, link.disconnected)
        assertEquals(0, host.launches)
        app.togglePrices()
        assertEquals("connected", app.cycle().state)
        assertEquals(inserted+1, link.insertions)
        assertEquals(listOf("≈ 625 ₸"), link.labels)
        repeat(3) {
            app.togglePrices()
            assertEquals("prices_hidden", app.cycle().state)
            app.togglePrices()
            assertEquals("connected", app.cycle().state)
        }
        app.togglePrices()
        app.setEnabled(false)
        assertEquals("disabled", app.cycle().state)
        assertFalse(app.pricesHidden.value)
        assertTrue(link.disconnected > disconnected)
    }

    @Test fun shortcutPreferencesAndPreviewSourceRoundTrip() {
        val supported = setOf("RUB", "KZT", "USD", "EUR", "GBP")
        val stored = SteamPreferences(true, "KZT", shortcutEnabled=true, shortcut="Ctrl+Shift+F8")
        assertEquals(stored, SteamPreferences.decode(stored.encode(), supported))
        assertEquals(DEFAULT_STEAM_SHORTCUT, SteamPreferences.decode("""{"shortcut":"bad"}""", supported).shortcut)
        assertFalse(SteamPreferences.decode("""{"auto":true}""", supported).shortcutEnabled)
        for (target in supported) {
            val (source, rate) = steamPreviewRate(target)
            assertNotEquals(target, source)
            assertTrue(rate.signum() > 0)
        }
    }

    @Test fun legacySteamShortcutMigratesOnlyWhenTheReplacementIsAvailable() {
        val supported = setOf("RUB", "KZT")
        val enabled = SteamPreferences.decode(
            """{"target":"KZT","previous":true,"shortcut":"Alt+Ctrl+S","shortcutEnabled":true}""", supported)
        assertTrue(enabled.legacyShortcut)
        assertEquals(enabled, SteamPreferences.decode(enabled.encode(), supported))
        val defaults = DesktopPreferences()
        val calls = mutableListOf<String>()
        val failed = migrateSteamShortcut(enabled, defaults) { calls.add(it); "occupied" }
        assertEquals(enabled, failed)
        assertEquals(listOf("Ctrl+Alt+X"), calls)
        calls.clear()
        val reserved = defaults.copy(hotkey = "Alt+Ctrl+X", hotkeyEnabled = true)
        assertEquals(enabled, migrateSteamShortcut(enabled, reserved) { error("text shortcut wins") })
        val updated = migrateSteamShortcut(enabled, defaults) { calls.add(it); null }
        assertEquals(listOf("Ctrl+Alt+X"), calls)
        assertEquals(enabled.copy(shortcut = "Ctrl+Alt+X", legacyShortcut = false), updated)
        assertEquals(updated, SteamPreferences.decode(updated.encode(), supported))
        val disabled = migrateSteamShortcut(enabled.copy(shortcutEnabled = false), defaults) { error("shortcut disabled") }
        assertEquals(updated.copy(shortcutEnabled = false), disabled)
        val chosen = enabled.copy(shortcut = "Ctrl+Alt+S", legacyShortcut = false)
        val decoded = SteamPreferences.decode(chosen.encode(), supported)
        assertEquals(chosen, migrateSteamShortcut(decoded, defaults) { error("explicit choice") })
        val custom = SteamPreferences.decode("""{"shortcut":"Ctrl+Shift+F8"}""", supported)
        assertEquals("Ctrl+Shift+F8", migrateSteamShortcut(custom, defaults) { error("custom shortcut") }.shortcut)
        assertEquals("Ctrl+Alt+X", SteamPreferences.decode(null, supported).shortcut)
        assertEquals("Ctrl+Alt+C", defaults.hotkey)
    }

    @Test fun loginWaitsForSteamAndNeverRestartsAnActiveSession() = setup { app,h,c ->
        assertEquals("disabled",app.cycle().state)
        h.installed=false;app.acceptWarning(true)
        assertEquals("not_installed",app.cycle().state)
        h.installed=true
        assertEquals("steam_not_running",app.cycle().state)
        assertEquals(0,c.probes)
        h.live=true
        assertEquals("debug_port_missing",app.cycle().state)
        assertEquals(0,h.launches)
        h.live=false
        assertEquals("steam_not_running",app.cycle().state)
        h.live=true;h.busy=true
        assertEquals("steam_busy",app.launchSteam(restart=true))
        assertEquals(0,h.launches)
        h.busy=false
        assertEquals("starting",app.launchSteam(restart=true))
        repeat(3){app.cycle()}
        assertEquals(1,h.launches)
    }

    @Test fun existingClientRejectsForeignPortAndRecoversAfterRestart() = setup { app,h,c ->
        h.live=true;app.acceptWarning(true)
        for (error in listOf("port_other_process","security_rejected","cdp_unavailable")) {
            c.state=error;assertEquals(error,app.cycle().state)
        }
        c.state="connected"
        assertTrue(app.cycle().detail.contains("missingRate=8"))
        h.live=false;app.cycle();c.pid=101;h.live=true
        assertTrue(app.cycle().detail.contains("sessions=2"))
        app.setEnabled(false);assertEquals("disabled",app.cycle().state)
        assertEquals(1,c.removed);assertEquals(0,h.launches)
    }

    @Test fun navigationSeparatesPageDiagnosticsAndKeepsConnection() = setup(true) { app,h,c ->
        h.live = true
        c.state = "connected"
        app.acceptWarning(true)
        c.nextInspect = """{"state":"batch","kind":"search","ready":"complete","reason":"document",
            "doc":"11111111-1234-1234-abcd-000000000001","items":[{"id":"1","value":"500 ₸"}]}"""
        val search=app.cycle().detail
        assertTrue(search.contains("kind=search generation=11111111"))
        assertTrue(search.contains("visible=1"))
        c.nextInspect = """{"state":"page_changed"}"""
        val navigated=app.cycle()
        assertEquals("page_changed",navigated.state)
        assertFalse(navigated.detail.contains("visible=1"))
        assertEquals(0,c.disconnected)
        c.path="/app/100/football/"
        c.nextInspect = """{"state":"document_waiting","kind":"app","ready":"loading","reason":"loading","doc":null}"""
        assertFalse(app.cycle().detail.contains("11111111"))
        c.nextInspect = """{"state":"batch","kind":"app","ready":"complete","reason":"document",
            "doc":"22222222-1234-1234-abcd-000000000001","items":[]}"""
        val game=app.cycle().detail
        assertTrue(game.contains("kind=app generation=22222222"))
        assertTrue(game.contains("lastProcessedAt=- lastBatch=found=0"))
        assertFalse(game.contains("visible=1"))
    }

    @Test fun captureIsExplicitAndReadsPublicOfferTargets() = setup { app,_,c ->
        assertTrue(app.capturePriceTrace().contains("state=disabled"))
        assertEquals(0,c.probes)
        app.acceptWarning(true)
        assertTrue(app.capturePriceTrace().contains("state=debug_port_missing"))
        c.state = "connected"
        assertTrue(app.capturePriceTrace().contains("traced"))
        assertEquals(listOf("false"),c.traceSettings)
        c.path = "/"
        assertTrue(app.capturePriceTrace().contains("state\":\"traced"))
        c.path = "/app/42/game"
        app.configure(app.preferences.copy(previous=true))
        app.capturePriceTrace()
        assertEquals(listOf("false","false","true"),c.traceSettings)
        assertEquals(0,c.removed)
        assertTrue(c.labels.isEmpty())
    }

    @Test fun oldPricesAndDisplayChangesReuseOnlyCompatibleCalculations() = setup(true) { app,h,c ->
        h.live=true
        c.state="connected"
        app.acceptWarning(true)
        c.nextInspect="""{"state":"batch","doc":"doc","items":[
            {"id":"1","value":"500 ₸"},{"id":"2","value":"1 000 ₸","previous":true,"fallback":true}]}"""
        assertTrue(app.cycle().detail.contains("cacheHits=0"))
        assertEquals(1,c.labels.size)
        val current=c.labels.single()

        app.configure(app.preferences.copy(previous=true, beside=false))
        assertTrue(app.cycle().detail.contains("cacheHits=1"))
        assertEquals(2,c.labels.size)
        assertEquals(current,c.labels.first())

        app.configure(app.preferences.copy(previous=false, priceColor="#FFEECC"))
        val reused=app.cycle().detail
        assertTrue(reused.contains("cacheHits=1"))
        assertTrue(reused.contains("recognizeUs=0 convertUs=0"))
        assertEquals(listOf(current),c.labels)
        assertEquals("#FFEECC",c.color)

        app.configure(app.preferences.copy(currencyCode=true))
        val codeBatch=app.cycle().detail
        assertTrue(codeBatch.contains("cacheHits=1"))
        assertTrue(codeBatch.contains("recognizeUs=0 convertUs=0"))
        assertEquals(current.removeSuffix("₽") + "RUB", c.labels.single())
        app.configure(app.preferences.copy(currencyCode=false))
        val symbolBatch=app.cycle().detail
        assertTrue(symbolBatch.contains("cacheHits=1"))
        assertEquals(current,c.labels.single())

        app.setTarget("EUR")
        assertTrue(app.cycle().detail.contains("cacheHits=0"))
        assertTrue(c.labels.single().endsWith("€"))
    }

    @Test fun russianRublesConvertToTengeAndCurrencyMetadataDoesNotShareCacheEntries() = setup(true) { app,h,c ->
        h.live=true
        c.state="connected"
        app.acceptWarning(true)
        app.configure(app.preferences.copy(target="KZT",currencyCode=true))
        c.nextInspect="""{"state":"batch","doc":"doc","items":[
            {"id":"1","value":"384 руб."},{"id":"2","value":"611 руб."},
            {"id":"3","value":"3974,95 руб."},{"id":"4","value":"$19.99"},
            {"id":"5","value":"$19.99","currency":"CAD"},{"id":"6","value":"$19.99","currency":"USD"},
            {"id":"7","value":"10 ZZZ"}]}"""
        val first=app.cycle().detail
        assertTrue(first.contains("converted=5 visible=5"))
        assertTrue(first.contains("ambiguous=1"))
        assertTrue(first.contains("unknown=1"))
        assertTrue(first.contains("cacheHits=0"))
        assertNotEquals(c.labels[3],c.labels[4])
        val again=app.cycle().detail
        assertTrue(again.contains("cacheHits=7"))
        assertTrue(again.contains("recognizeUs=0 convertUs=0"))
        app.configure(app.preferences.copy(source="USD"))
        val overridden=app.cycle().detail
        assertTrue(overridden.contains("converted=6"))
        assertTrue(overridden.contains("cacheHits=0"))
    }

    @Test fun batchUsesCachedRatesAndAmbiguityOverride() = setup(true) { app,h,c ->
        h.live=true;c.state="connected";app.acceptWarning(true)
        val first=app.cycle()
        println(first.report())
        assertEquals("connected",first.state)
        assertEquals(8,c.labels.size)
        assertTrue(c.labels.first().contains("90"))
        assertTrue(c.labels.any { "–" in it })
        assertTrue(c.labels.last().endsWith("/ мес."))
        assertEquals("#FFFFFF",c.color)
        assertTrue(first.detail.contains("sameCurrency=1"))
        app.configure(app.preferences.copy(source="USD",beside=true,previous=true,size="large",priceColor="#FFEECC"))
        assertEquals("connected",app.cycle().state)
        assertEquals(9,c.labels.size)
        assertEquals("#FFEECC",c.color)
        app.close();assertEquals(1,c.removed)
    }
}
