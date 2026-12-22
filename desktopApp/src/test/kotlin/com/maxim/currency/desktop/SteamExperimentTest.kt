package com.maxim.currency.desktop

import com.maxim.currency.desktop.steam.*
import com.maxim.currency.data.CurrencyCatalogData
import com.maxim.currency.domain.Conversion
import com.maxim.currency.domain.TextRecognition
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.math.BigDecimal
import java.util.Locale
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Base64
import com.sun.net.httpserver.HttpServer

class SteamExperimentTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun publicPageAndSocketAreNarrowlyScoped() {
        assertTrue(publicSteamApp("https://store.steampowered.com/app/12345/example/"))
        assertTrue(publicSteamApp("https://store.steampowered.com/app/12345/example/?l=russian"))
        listOf("https://store.steampowered.com/checkout/",
            "http://store.steampowered.com/app/12345/",
            "https://store.steampowered.com.evil.test/app/12345/",
            "https://store.steampowered.com:8443/app/12345/").forEach {
            assertFalse(it, publicSteamApp(it))
        }
        assertNotNull(checkedSocket("ws://127.0.0.1:8080/devtools/page/ABC-123", 8080))
        assertEquals("::1", checkedSocket("ws://[::1]:8080/devtools/page/ABC-123", 8080, "::1")
            ?.host?.removeSurrounding("[", "]"))
        assertNull(checkedSocket("ws://192.168.1.1:8080/devtools/page/ABC", 8080))
        assertNull(checkedSocket("ws://127.0.0.1:8080/devtools/browser/ABC", 8080))
    }

    @Test fun listenerMustBeOnlyOnLoopback() {
        val local = "TCP 127.0.0.1:8080 0.0.0.0:0 LISTENING 4567"
        assertEquals(4567L, listeningPid(local, 8080))
        assertEquals("connected", scanListeners("TCP [::1]:8080 [::]:0 LISTENING 4567", 8080).state)
        assertEquals("::1", scanListeners("TCP [::1]:8080 [::]:0 LISTENING 4567", 8080).host)
        assertEquals("connected", scanListeners("TCP [::1]:8080 [::]:0 ПРОСЛУШИВАНИЕ 4567", 8080).state)
        assertEquals("connected", scanListeners("$local\nTCP [::1]:8080 [::]:0 LISTENING 4567", 8080).state)
        assertNull(listeningPid("TCP 0.0.0.0:8080 0.0.0.0:0 LISTENING 4567", 8080))
        assertNull(listeningPid("$local\nTCP 192.168.1.2:8080 0.0.0.0:0 LISTENING 4567", 8080))
        assertEquals("port_external_address", scanListeners("TCP 0.0.0.0:8080 0.0.0.0:0 LISTENING 4567", 8080).state)
        assertEquals("port_multiple_listeners", scanListeners("$local\nTCP [::1]:8080 [::]:0 LISTENING 7890", 8080).state)
        assertEquals("debug_port_missing", scanListeners("TCP 127.0.0.1:9090 0.0.0.0:0 LISTENING 4567", 8080).state)
        assertEquals("process_info_unavailable", scanListeners("TCP 127.0.0.1:8080 0.0.0.0:0 LISTENING ?", 8080).state)
    }

    @Test fun ownerCheckRejectsUnknownProcessFlagAndAncestry() {
        val helper = "C:\\Steam\\bin\\cef\\steamwebhelper.exe"
        val command = "$helper --remote-debugging-port=8080"
        assertNull(verifySteamOwner(SteamOwnerSnapshot(helper, command,
            listOf("C:\\Steam\\steam.exe")), 8080))
        assertEquals("port_other_process", verifySteamOwner(SteamOwnerSnapshot("C:\\Other\\fake.exe",
            command, listOf("C:\\Steam\\steam.exe")), 8080))
        assertEquals("port_other_process", verifySteamOwner(SteamOwnerSnapshot("C:\\Steam\\notsteamwebhelper.exe",
            command, listOf("C:\\Steam\\steam.exe")), 8080))
        assertEquals("debug_flag_unconfirmed", verifySteamOwner(SteamOwnerSnapshot(helper,
            "$helper --remote-debugging-port=80800", listOf("C:\\Steam\\steam.exe")), 8080))
        assertEquals("steam_parent_unconfirmed", verifySteamOwner(SteamOwnerSnapshot(helper,
            command, emptyList()), 8080))
        assertEquals("owner_not_steam", verifySteamOwner(SteamOwnerSnapshot(helper,
            command, listOf("C:\\Other\\steam.exe")), 8080))
        assertNull(verifySteamOwner(SteamOwnerSnapshot(helper, null,
            listOf("C:\\Steam\\steam.exe"), listOf("--remote-debugging-port=8080")), 8080))
        assertEquals("debug_flag_unconfirmed", verifySteamOwner(SteamOwnerSnapshot(helper, null,
            listOf("C:\\Steam\\steam.exe"), listOf("--remote-debugging-port=80800")), 8080))
    }

    @Test fun cimFallbackConfirmsOnlyMatchingOwnerAndExactFlag() {
        val helper = "C:\\Steam\\bin\\cef\\steamwebhelper.exe"
        val encoded = Base64.getEncoder().encodeToString(helper.toByteArray(Charsets.UTF_16LE))
        fun response(pid: Int = 4567, name: String = "steamwebhelper.exe",
            path: String = encoded, known: Boolean = true, flag: Boolean = true) =
            """{"ProcessId":$pid,"Name":"$name","ExecutablePathBase64":"$path","CommandKnown":$known,"FlagPresent":$flag}"""
        val confirmed = validateCimResponse(response(), 4567, helper)
        assertEquals("confirmed", confirmed.state)
        assertEquals(null, resolveDebugFlag(null, confirmed))
        assertEquals("pid_mismatch", validateCimResponse(response(pid = 9999), 4567, helper).state)
        assertEquals("name_mismatch", validateCimResponse(response(name = "other.exe"), 4567, helper).state)
        assertEquals("path_mismatch", validateCimResponse(response(), 4567,
            "C:\\Other\\steamwebhelper.exe").state)
        assertEquals("command_unavailable", validateCimResponse(response(known = false), 4567, helper).state)
        assertEquals("flag_missing", validateCimResponse(response(flag = false), 4567, helper).state)
        assertEquals("invalid_json", validateCimResponse("not JSON", 4567, helper).state)
        assertEquals("empty_response", validateCimResponse("  ", 4567, helper).state)
        assertEquals("missing_fields", validateCimResponse("{}", 4567, helper).state)
        assertEquals("base64_error", validateCimResponse(response(path = "%%%"), 4567, helper).state)
        assertEquals("encoding_error", validateCimResponse(response(path = "YQ=="), 4567, helper).state)
        assertEquals("cim_access_denied", validateCimResponse("""{"Error":"access_denied"}""", 4567, helper).state)
        assertEquals("owner_not_steam", resolveDebugFlag(null,
            validateCimResponse(response(name = "other.exe"), 4567, helper)))
        assertEquals("debug_flag_unconfirmed", resolveDebugFlag(null,
            validateCimResponse(response(flag = false), 4567, helper)))
        assertEquals("process_info_unavailable", resolveDebugFlag(null, CimFlagResult("timeout")))
        assertEquals("debug_flag_unconfirmed", resolveDebugFlag(null, null))
    }

    @Test fun encodedPowerShellTransportParsesSyntheticCimProcess() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val helper = "C:\\Steam\\bin\\cef\\steamwebhelper.exe"
        val stub = """
            function Get-CimInstance {
                param([string]${'$'}ClassName, [string]${'$'}Filter, [string]${'$'}ErrorAction)
                [pscustomobject]@{
                    ProcessId = 4567
                    Name = 'steamwebhelper.exe'
                    ExecutablePath = '$helper'
                    CommandLine = 'TEST_LINE'
                }
            }
        """.trimIndent()
        val flag = "--remote-debugging-port=8080"
        val exe = """"C:\Steam Client\steamwebhelper.exe""""
        for ((line, expected) in listOf(
            "$exe $flag" to true,
            "$exe --first \"$flag\" --last" to true,
            "$exe --first $flag --last" to true,
            "$exe --first" to false,
            "$exe \"${flag}0\"" to false,
            "$exe --description=\"example $flag only\"" to false,
            "$exe --other=\"$flag\"" to false,
        )) {
            assertEquals(line, expected, debugPortInCommand(line, 8080))
            val fixture = stub.replace("TEST_LINE", line)
            val (transport, output) = runSteamPowerShell("$fixture\n${steamCimScript(4567, 8080)}")
            assertEquals("transport_ok", transport.state)
            assertEquals(0, transport.exitCode)
            assertEquals(if (expected) "confirmed" else "flag_missing",
                validateCimResponse(requireNotNull(output), 4567, helper).state)
        }
    }

    @Test fun cimQueryErrorWithSuccessfulPowerShellExitStillRejectsOwner() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val failingQuery = "function Get-CimInstance { Write-Error 'synthetic query error' }"
        val (transport, output) = runSteamPowerShell("$failingQuery\n${steamCimScript(4567, 8080)}")
        assertEquals(0, transport.exitCode)
        val evidence = validateCimResponse(requireNotNull(output), 4567, "unused")
        assertEquals("cim_query_failed", evidence.state)
        assertEquals("process_info_unavailable", resolveDebugFlag(null, evidence))
    }

    @Test fun powerShellKeepsStderrOutOfStructuredResponse() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val (transport, output) = runSteamPowerShell("""
            [Console]::OutputEncoding = [Text.UTF8Encoding]::new(${'$'}false)
            [Console]::Error.WriteLine('synthetic warning')
            [Console]::WriteLine('{"Error":"access_denied"}')
        """.trimIndent())
        assertEquals("transport_ok", transport.state)
        assertTrue(transport.stderrBytes > 0)
        assertEquals("cim_access_denied", validateCimResponse(requireNotNull(output), 4567,
            "C:\\Steam\\bin\\cef\\steamwebhelper.exe").state)
    }

    @Test fun actualCimProbeReturnsClassifiedResult() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val process = ProcessHandle.current()
        val path = process.info().command().orElse(null) ?: return
        val result = checkSteamCimArguments(process.pid(), 8080, path)
        println("actualCimState=${result.state};exit=${result.exitCode};stdoutBytes=${result.stdoutBytes};stderrBytes=${result.stderrBytes}")
        assertTrue(result.state, result.state in setOf("name_mismatch", "cim_access_denied",
            "cim_query_failed", "process_missing", "nonzero_exit", "timeout"))
    }

    @Test fun preferencesDefaultOffAndPreserveTarget() {
        val supported = setOf("RUB", "KZT", "USD")
        assertEquals(SteamPreferences(), SteamPreferences.decode(null, supported))
        val chosen = SteamPreferences(true, "KZT")
        assertEquals(chosen, SteamPreferences.decode(chosen.encode(), supported))
        assertEquals("USD", SteamPreferences.decode("{\"enabled\":true,\"target\":\"BAD\"}", supported).target)
    }

    @Test fun steamTargetFollowsFormatRegionAndFallsBackToUsd() {
        val supported = setOf("USD", "GBP", "AUD", "RUB", "KZT", "CHF", "JPY", "KWD")
        val expected = mapOf(
            "en-US" to "USD", "en-GB" to "GBP", "en-AU" to "AUD",
            "ru-RU" to "RUB", "ru-KZ" to "KZT", "fr-CH" to "CHF",
            "ja-JP" to "JPY", "ar-KW" to "KWD",
            "ru" to "USD", "en" to "USD", "fr-FR" to "USD", "en-ZZ" to "USD"
        )
        expected.forEach { (tag, code) ->
            assertEquals(tag, code, defaultSteamCurrency(Locale.forLanguageTag(tag), supported))
        }
        assertEquals("USD", SteamPreferences.decode("""{"target":"BAD"}""", supported) {
            error("A saved target must not trigger locale detection")
        }.target)
    }

    @Test fun steamTargetIsSavedAndIndependentOfAppLanguageAndLaterRegion() {
        val storage = DesktopStorage(folder.root.toPath())
        val controller = DesktopController(storage, DesktopRateTransport { error("Offline") })
        val cdp = SteamCdp(listenerCheck = { error("Steam contact not needed for currency selection") })
        fun launch(tag: String) = SteamExperiment(controller, storage, cdp, formatLocale = Locale.forLanguageTag(tag))
        try {
            storage.write("steam.json", """{"source":"JPY","closeSteamOnExit":false}""")
            val initial = launch("en-GB")
            assertEquals("GBP", initial.preferences.target)
            assertEquals("JPY", initial.preferences.source)
            assertFalse(initial.preferences.closeSteamOnExit)
            assertEquals("GBP", SteamPreferences.decode(storage.read("steam.json"), setOf("GBP")).target)
            controller.edit { it.copy(language = "ru") }
            assertEquals("GBP", initial.preferences.target)
            initial.close()
            val next = launch("ru-KZ")
            assertEquals("GBP", next.preferences.target)
            next.setTarget("CHF")
            next.close()
            controller.edit { it.copy(language = "en") }
            val reopened = launch("en-US")
            assertEquals("CHF", reopened.preferences.target)
            assertEquals("JPY", reopened.preferences.source)
            reopened.close()
        } finally { controller.close() }
    }

    @Test fun steamColorAndPlacementKeepSavedPreferences() {
        val supported = setOf("RUB", "KZT")
        assertEquals(PricePlacement.AUTO,SteamPreferences.decode(null,supported).placement)
        assertEquals(PricePlacement.BESIDE,SteamPreferences.decode("""{"beside":true}""",supported).placement)
        assertEquals(PricePlacement.AUTO,SteamPreferences.decode("""{"beside":"invalid"}""",supported).placement)
        val old = SteamPreferences.decode("""{"auto":true,"beside":false,"target":"KZT","size":"medium"}""",supported)
        assertEquals(PricePlacement.BELOW,old.placement)
        assertEquals("#FFFFFF",old.priceColor)
        val custom=old.copy(priceColor="#C0FFEE")
        assertEquals(custom,SteamPreferences.decode(custom.encode(),supported))
        assertNull(validSteamColor("red; background:black"))
    }

    @Test fun currencyDenominationUsesCatalogCountryAndCanKeepInternationalCode() {
        assertEquals("₽", steamCurrencyLabel("RUB", "RU", false))
        assertEquals("$", steamCurrencyLabel("USD", "US", false))
        assertEquals("€", steamCurrencyLabel("EUR", "EU", false))
        assertEquals("XDR", steamCurrencyLabel("XDR", "", false))
        assertEquals("RUB", steamCurrencyLabel("RUB", "RU", true))
        for ((code, sign) in mapOf("RUB" to "₽", "USD" to "$", "EUR" to "€", "KZT" to "₸", "GBP" to "£", "JPY" to "¥")) {
            assertEquals(sign, steamCurrencyLabel(code, null, false))
            assertEquals(code, steamCurrencyLabel(code, null, true))
        }
        val olderProfile = SteamPreferences.decode("""{"target":"RUB","size":"large"}""", setOf("RUB"))
        assertFalse(olderProfile.currencyCode)
        assertEquals("large", olderProfile.size)
        val codeProfile = olderProfile.copy(currencyCode = true)
        assertEquals(codeProfile, SteamPreferences.decode(codeProfile.encode(), setOf("RUB")))
    }

    @Test fun steamAmountsRequireAnEntirePriceAndSupportCurrencyNames() {
        val supported = setOf("KZT","USD")
        val recognition = com.maxim.currency.domain.TextRecognition(mapOf("тенге" to listOf("KZT")))
        for(value in listOf("23 499₸","27 999₸","27 999 тенге","USD 10.99")) {
            assertNotNull(value, parseSteamAmount(value,recognition,supported))
        }
        assertNull(parseSteamAmount("23 499₸ after discount",recognition,supported))
        assertNull(parseSteamAmount("28 000 тенге до скидки",recognition,supported))
        assertTrue(parseSteamAmount("2026",recognition,supported)!!.currencies.isEmpty())
    }

    @Test fun steamObservedPricesAndWholeCatalog() {
        fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream("/$name"))
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val codes = com.maxim.currency.data.CurrencyCatalogData.parseCurrencies(resource("currencies.json"))
            .map { it.code }.toSet()
        val recognition = com.maxim.currency.domain.TextRecognition(
            com.maxim.currency.data.CurrencyCatalogData.parseAliases(resource("currency_aliases.json")))
        for (code in codes) assertEquals(code, parseSteamAmount("19.99 $code",recognition,codes)?.currencies?.singleOrNull())
        for (row in resource("steam-source-prices.tsv").lineSequence().filter(String::isNotBlank)) {
            val (code,value,amount) = row.split('|')
            val metadata = row.split('|').getOrNull(3)
            val money = requireNotNull(parseSteamAmount(value,recognition,codes)) { value }
            val (selected,_) = resolveSteamSource(listOf(money),metadata,null)
            assertEquals(value,code,selected)
            assertEquals(value,0,BigDecimal(amount).compareTo(steamNumber(value,money,selected)))
        }
        for ((value,override) in listOf("$"+"19.99" to "USD","¥1500" to "JPY","¥128" to "CNY","105 kr" to "SEK")) {
            val money = requireNotNull(parseSteamAmount(value,recognition,codes))
            assertEquals(value,null,resolveSteamSource(listOf(money),null,null).first)
            assertEquals(value,override,resolveSteamSource(listOf(money),null,override).first)
        }
        val rub = requireNotNull(parseSteamAmount("384 руб.",recognition,codes))
        assertEquals(null to "metadataConflict",resolveSteamSource(listOf(rub),"BYN",null))
        assertEquals(listOf("BYN","RUB"), recognition.recognize("384 руб.",codes).single().money.currencies)
    }

    @Test fun onlyKnownContextFailuresAreTreatedAsNavigation() {
        val error = com.google.gson.JsonObject().apply {
            addProperty("code",-32000)
            addProperty("message","Execution context was destroyed.")
        }
        assertTrue(isNavigationContextError(error))
        error.addProperty("message","Inspector is unavailable")
        assertFalse(isNavigationContextError(error))
    }

    @Test fun cachedRateMathUsesSharedEngine() {
        val rates = mapOf("USD" to BigDecimal.ONE, "KZT" to BigDecimal("500"),
            "RUB" to BigDecimal("90"))
        val converted = Conversion.convert(BigDecimal("3398"), "KZT", "RUB", rates)
        assertEquals("611.64", Conversion.display(converted!!, java.util.Locale.US))
        assertNull(Conversion.convert(BigDecimal("3398"), "KZT", "RUB", emptyMap()))
    }

    @Test fun displayedPriceGoesThroughSharedCatalog() {
        val aliases = CurrencyCatalogData.parseAliases(
            requireNotNull(javaClass.getResourceAsStream("/currency_aliases.json"))
                .bufferedReader().use { it.readText() })
        val parser = TextRecognition(aliases)
        val supported = setOf("KZT", "RUB", "USD", "EUR", "CAD")
        listOf("3 398 ₸" to "KZT", "14 999 ₸" to "KZT", "€19,99" to "EUR",
            "100 RUB" to "RUB").forEach { (text, expected) ->
            assertEquals(expected, parser.recognize(text, supported).single().money.currencies.single())
        }
        assertTrue(parser.recognize("$100", supported).single().money.currencies.size > 1)
    }

    @Test fun disabledExperimentDoesNotProbeAndSettingsSurviveRestart() {
        val storage = DesktopStorage(folder.root.toPath())
        val controller = DesktopController(storage, DesktopRateTransport { throw IOException("offline") })
        var probes = 0
        val cdp = SteamCdp(listenerCheck = { probes++; SteamListenerCheck("steam_not_running") })
        val experiment = SteamExperiment(controller, storage, cdp)
        assertEquals("disabled", experiment.check().state)
        assertEquals(0, probes)
        experiment.setTarget("KZT")
        experiment.acceptWarning(true)
        assertEquals("steam_not_running", experiment.check().state)
        assertEquals(1, probes)
        assertEquals(SteamPreferences(true, "KZT", warningVersion = STEAM_WARNING_VERSION), SteamExperiment(controller, storage, cdp).preferences)
        controller.close()
    }

    @Test fun probePreservesSpecificDiagnosticFailure() {
        val result = SteamCdp(listenerCheck = {
            SteamListenerCheck("diagnostic_timeout", "step=netstat;durationMs=8000")
        }).probe()
        assertEquals("diagnostic_timeout", result.state)
        assertEquals("step=netstat;durationMs=8000", result.detail)
    }

    @Test fun cdpProbeAcceptsOnlyPublicAppTargetFromLocalFixture() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var response = """[{"type":"page","url":"https://store.steampowered.com/app/12345/example/","webSocketDebuggerUrl":"ws://127.0.0.1:${server.address.port}/devtools/page/ABC-123"}]"""
        server.createContext("/json/list") { exchange ->
            val body = response.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val cdp = SteamCdp(port) { SteamListenerCheck("connected", host = "127.0.0.1", pid = 4567) }
            assertEquals("connected", cdp.probe().state)
            response = """[{"type":"page","url":"https://store.steampowered.com/wishlist/profiles/12345/","webSocketDebuggerUrl":"ws://127.0.0.1:$port/devtools/page/ABC-123"}]"""
            assertEquals("/wishlist/", cdp.probe().target?.url?.path)
            response = """[{"type":"page","url":"https://store.steampowered.com/checkout/","webSocketDebuggerUrl":"ws://127.0.0.1:$port/devtools/page/ABC-123"}]"""
            assertEquals("no_public_app", cdp.probe().state)
            response = """[{"type":"page","url":"https://store.steampowered.com/app/12345/","webSocketDebuggerUrl":"ws://192.168.1.1:$port/devtools/page/ABC-123"}]"""
            assertEquals("cdp_incompatible_response", cdp.probe().state)
        } finally { server.stop(0) }
    }
}
