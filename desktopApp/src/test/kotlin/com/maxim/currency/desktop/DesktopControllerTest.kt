package com.maxim.currency.desktop

import com.google.gson.JsonObject
import com.maxim.currency.data.RateError
import com.maxim.currency.data.RateSources
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.math.BigDecimal

class DesktopControllerTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_790_000_100L
    private fun rates() = JsonObject().apply {
        addProperty("USD", 1); addProperty("RUB", "90"); addProperty("KZT", "500")
        addProperty("EUR", "0.9"); addProperty("CNY", "7")
        repeat(100) { i -> addProperty("A" + ('A' + i / 26) + ('A' + i % 26), "1.25") }
    }
    private fun funPayload() = JsonObject().apply {
        addProperty("base", "USD"); addProperty("timestamp", now - 100); add("rates", rates())
    }.toString()
    private fun storage() = DesktopStorage(folder.root.toPath())

    @Test fun cacheSurvivesRestartAndNetworkFailure() = runBlocking {
        var online = true
        var calls = 0
        val transport = DesktopRateTransport { source ->
            calls++
            if (!online || source.id != RateSources.FUN) throw IOException("offline")
            RateHttpResponse(200, funPayload())
        }
        val first = DesktopController(storage(), transport) { now }
        first.refresh()
        assertEquals(1, calls)
        assertEquals(RateSources.FUN, first.rates.value.snapshot?.sourceId)
        first.refresh()
        assertEquals(1, calls)
        first.close()

        online = false
        now += 7200
        val reopened = DesktopController(storage(), transport) { now }
        assertNotNull(reopened.rates.value.snapshot)
        reopened.refresh()
        assertEquals(RateError.NETWORK, reopened.rates.value.error)
        assertEquals(BigDecimal("90"), reopened.rates.value.snapshot?.rates?.get("RUB"))
        reopened.close()
    }

    @Test fun settingsInputAndAppearancePersistWithoutChangingRawAmount() {
        val controller = DesktopController(storage(), DesktopRateTransport { throw IOException() }) { now }
        controller.key("1")
        controller.key("0")
        controller.key("0")
        controller.key("0")
        assertEquals("1000", controller.input.value.raw)
        controller.edit { it.copy(language = "en", theme = "dark", selected = listOf("USD", "RUB")) }
        controller.close()
        val reopened = DesktopController(storage(), DesktopRateTransport { throw IOException() }) { now }
        assertEquals("1000", reopened.input.value.raw)
        assertEquals("en", reopened.settings.value.language)
        assertEquals("dark", reopened.settings.value.theme)
        assertEquals(listOf("USD", "RUB"), reopened.settings.value.selected)
        reopened.close()
    }

    @Test fun badCacheDoesNotBecomeAZeroRate() {
        val storage = storage()
        storage.write("rates-v2.json", "{bad json")
        val controller = DesktopController(storage, DesktopRateTransport { throw IOException() }) { now }
        assertNull(controller.rates.value.snapshot)
        assertEquals(RateError.CACHE, controller.rates.value.error)
        controller.close()
    }

    @Test fun removingActiveCurrencyWithoutRatesDoesNotDiscardAmount() {
        val controller = DesktopController(storage(), DesktopRateTransport { throw IOException() }) { now }
        controller.edit { it.copy(selected = listOf("USD", "RUB"), active = "USD") }
        controller.key("9")
        assertFalse(controller.removeCurrency("USD"))
        assertEquals("USD", controller.input.value.code)
        assertEquals("USD", controller.settings.value.active)
        assertEquals("9", controller.settings.value.amount)
        controller.close()
    }

    @Test fun pastingGroupedAmountKeepsNumericValueUngrouped() {
        val controller = DesktopController(storage(), DesktopRateTransport { throw IOException() }) { now }
        assertTrue(controller.paste("1 234,56"))
        assertEquals("1234.56", controller.input.value.raw)
        assertEquals("1234.56", controller.settings.value.amount)
        controller.close()
    }

    @Test fun everyCountryInSharedCatalogHasBundledDesktopFlag() {
        val controller = DesktopController(storage(), DesktopRateTransport { throw IOException() }) { now }
        controller.catalog.filter { it.country.length == 2 }.forEach { info ->
            assertNotNull("Missing flag for ${info.code}/${info.country}",
                javaClass.getResource("/flags/${info.country.lowercase()}.svg"))
        }
        controller.close()
    }

    @Test fun frequentlyUsedFlagsHaveHorizontalFourByThreeCanvas() {
        listOf("us", "eu", "ru", "kz", "by", "cn", "jp", "gb").forEach { country ->
            val svg = requireNotNull(javaClass.getResourceAsStream("/flags/$country.svg"))
                .bufferedReader().use { it.readText() }
            assertTrue("Unexpected canvas for $country", "viewBox=\"0 0 640 480\"" in svg)
        }
    }

    @Test fun directEditingKeepsDecimalsAndReorderingPersists() {
        val controller = DesktopController(storage(), DesktopRateTransport { throw IOException() }) { now }
        assertTrue(controller.setAmount("1234.00"))
        assertEquals("1234.00", controller.input.value.raw)
        assertFalse(controller.setAmount("1234.1234567890123"))
        assertTrue(controller.moveCurrency("RUB", -1))
        assertEquals("RUB", controller.settings.value.selected[1])
        controller.close()
        val reopened = DesktopController(storage(), DesktopRateTransport { throw IOException() }) { now }
        assertEquals("1234.00", reopened.input.value.raw)
        assertEquals("RUB", reopened.settings.value.selected[1])
        reopened.close()
    }

    @Test fun preferredSourceReturnsAfterTemporaryFallback() = runBlocking {
        var preferredOnline = false
        val transport = DesktopRateTransport { source ->
            when (source.id) {
                RateSources.FUN -> if (preferredOnline) RateHttpResponse(200, funPayload())
                    else throw IOException("temporary outage")
                RateSources.OPEN_API -> RateHttpResponse(200, JsonObject().apply {
                    addProperty("result", "success"); addProperty("base_code", "USD")
                    addProperty("time_last_update_unix", now - 100)
                    addProperty("time_next_update_unix", now + 86_300)
                    add("rates", rates())
                }.toString())
                else -> throw IOException("unused")
            }
        }
        val controller = DesktopController(storage(), transport) { now }
        controller.refresh()
        assertEquals(RateSources.OPEN_API, controller.rates.value.snapshot?.sourceId)
        assertEquals(RateSources.FUN, controller.settings.value.rateSourceId)
        assertTrue(controller.rateAttempts.value.any { it.outcome == "fallback source" })
        preferredOnline = true
        now += 3600
        controller.refresh()
        assertEquals(RateSources.FUN, controller.rates.value.snapshot?.sourceId)
        assertEquals("preferred source", controller.rateAttempts.value.last().outcome)
        controller.close()
    }
}
