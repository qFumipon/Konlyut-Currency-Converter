package com.maxim.currency

import com.google.gson.JsonObject
import com.maxim.currency.data.RateSources
import com.maxim.currency.data.CurrencyCatalogData
import com.maxim.currency.data.SettingsCodec
import com.maxim.currency.data.StyleFileCodec
import com.maxim.currency.domain.Conversion
import com.maxim.currency.domain.MoneyParser
import com.maxim.currency.domain.ParseResult
import com.maxim.currency.domain.TextRecognition
import com.maxim.currency.domain.ThemePreset
import com.maxim.currency.domain.UserSettings
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/** These tests run on a plain desktop JVM, without Android or its test runner. */
class SharedCoreTest {
    private val now = 1_796_133_600L
    private fun rates() = JsonObject().apply {
        addProperty("USD", 1)
        addProperty("RUB", "82.869714")
        addProperty("KZT", "457.821295")
        addProperty("EUR", "0.917752")
        addProperty("CNY", "6.6647")
        repeat(100) { i -> addProperty("A" + ('A' + i / 26) + ('A' + i % 26), "1.25") }
    }

    @Test fun allProvidersProduceOneUsdSnapshotAndRejectBadRates() {
        val funResponse = JsonObject().apply {
            addProperty("base", "USD"); addProperty("timestamp", now - 60); add("rates", rates())
        }
        val openResponse = JsonObject().apply {
            addProperty("result", "success"); addProperty("base_code", "USD")
            addProperty("time_last_update_unix", now - 3600)
            addProperty("time_next_update_unix", now + 82_800)
            add("rates", rates())
        }
        val date = LocalDate.ofEpochDay(now / 86_400).toString()
        val currencyResponse = JsonObject().apply { addProperty("date", date); add("usd", rates()) }
        listOf(
            RateSources.FUN to funResponse,
            RateSources.OPEN_API to openResponse,
            RateSources.CURRENCY_API to currencyResponse
        ).forEach { (id, body) ->
            val snapshot = RateSources.parse(id, body.toString(), now)
            assertEquals(id, snapshot.sourceId)
            assertEquals(0, snapshot.rates["USD"]!!.compareTo(BigDecimal.ONE))
            assertTrue(snapshot.rates.keys.containsAll(listOf("RUB", "KZT", "EUR", "CNY")))
            assertEquals(if (id == RateSources.CURRENCY_API) "date" else "instant", snapshot.timestampPrecision)
        }
        funResponse.getAsJsonObject("rates").addProperty("RUB", -1)
        assertThrows(IllegalArgumentException::class.java) {
            RateSources.parse(RateSources.FUN, funResponse.toString(), now)
        }
        funResponse.add("rates", rates().apply { remove("KZT") })
        assertThrows(IllegalArgumentException::class.java) {
            RateSources.parse(RateSources.FUN, funResponse.toString(), now)
        }
        openResponse.addProperty("time_last_update_unix", now + 7200)
        assertThrows(IllegalArgumentException::class.java) {
            RateSources.parse(RateSources.OPEN_API, openResponse.toString(), now)
        }
    }

    @Test fun crossRatesTextAndFormattingWorkOnDesktopJvm() {
        val converted = Conversion.convert(BigDecimal("10000"), "KZT", "RUB",
            mapOf("KZT" to BigDecimal("500"), "RUB" to BigDecimal("100")))
        assertEquals(0, converted!!.compareTo(BigDecimal("2000")))
        assertEquals("2,000", Conversion.display(converted, Locale.US))
        assertEquals("0", Conversion.editable(BigDecimal.ZERO))
        assertTrue(MoneyParser.parse("10 000 ₸", setOf("KZT")) is ParseResult.Success)
        val recognition = TextRecognition(mapOf("тенге" to listOf("KZT"), "dollars" to listOf("USD")))
        assertTrue(recognition.recognize("Цена 10 000 тенге", setOf("KZT")).any { "KZT" in it.money.currencies })
        assertTrue(recognition.recognize("Price 29 dollars", setOf("USD")).any { "USD" in it.money.currencies })
    }

    @Test fun settingsAndThemeFilesRemainPortable() {
        val oldJson = """{"selected":["USD","RUB","KZT"],"amount":"12.5","language":"ru"}"""
        val old = SettingsCodec.decode(oldJson)
        assertEquals(RateSources.FUN, old.rateSourceId)
        assertEquals(listOf("USD", "RUB", "KZT"), old.selected)
        val updated = old.copy(rateSourceId = RateSources.CURRENCY_API)
        assertEquals(updated, SettingsCodec.decode(SettingsCodec.encode(updated)))
        assertEquals(RateSources.FUN,
            SettingsCodec.decode("""{"rateSourceId":"unknown"}""").rateSourceId)

        val bytes = StyleFileCodec.encode(ThemePreset(id = "personal", name = "My theme"))
        val decoded = StyleFileCodec.decode(bytes)
        assertTrue(decoded is StyleFileCodec.DecodeResult.Success)
        assertEquals("My theme", (decoded as StyleFileCodec.DecodeResult.Success).preset.name)
        assertEquals(StyleFileCodec.DecodeResult.Failure(StyleFileCodec.Error.INVALID),
            StyleFileCodec.decode("not JSON".toByteArray()))
    }

    @Test fun catalogAndAliasesAreAvailableToDesktopJvm() {
        val catalog = javaClass.getResourceAsStream("/currencies.json")!!.bufferedReader().use { it.readText() }
        val aliases = javaClass.getResourceAsStream("/currency_aliases.json")!!.bufferedReader().use { it.readText() }
        val currencies = CurrencyCatalogData.parseCurrencies(catalog)
        assertTrue(currencies.size > 100)
        assertTrue(currencies.any { it.code == "KZT" })
        assertTrue(CurrencyCatalogData.parseAliases(aliases).values.any { "RUB" in it })
    }
}
