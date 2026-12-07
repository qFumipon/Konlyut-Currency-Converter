package com.maxim.currency

import com.maxim.currency.data.CurrencyCatalogData
import com.maxim.currency.domain.TextRecognition
import org.junit.Assert.*
import org.junit.Test

class TextRecognitionExamplesTest {
    private val aliases = CurrencyCatalogData.parseAliases(
        requireNotNull(javaClass.getResourceAsStream("/currency_aliases.json")).bufferedReader().use { it.readText() })
    private val recognition = TextRecognition(aliases)
    private val supported = setOf("RUB", "KZT", "USD", "EUR", "BYN", "CNY", "JPY", "GBP", "TRY",
        "UAH", "CHF", "CAD", "AUD", "KRW", "INR")

    @Test fun russianRubleForms() {
        listOf("100 RUB", "RUB 100", "100 ₽", "100₽", "100 р.", "100 руб",
            "100 руб.", "100 рублей", "100 российских рублей", "1 российский рубль",
            "2 российских рубля", "994 190,88 Российский рубль",
            "100 Russian rubles", "100 Russian roubles",
            "994 190,88\nРоссийский рубль").forEach { sample ->
            val matches = recognition.recognize(sample, supported)
            assertTrue("RUB not found for $sample: $matches", matches.any { "RUB" in it.money.currencies })
        }
    }

    @Test fun tengeForms() {
        listOf("120000 тенге", "120 000 тенге", "36 426₸", "36 426 ₸",
            "100 тг", "100 тг.", "100 KZT", "KZT 100", "100 казахстанских тенге",
            "100 Kazakhstani tenge", "120000тенге", "36\u00a0426\u202f₸").forEach { sample ->
            val matches = recognition.recognize(sample, supported)
            assertTrue("KZT not found for $sample: $matches", matches.any { "KZT" in it.money.currencies })
        }
    }

    @Test fun dollarEuroAndOtherCurrencies() {
        val cases = mapOf("$100" to "USD", "$59.99" to "USD", "100 USD" to "USD",
            "USD 100" to "USD", "100 долларов" to "USD", "100 долларов США" to "USD",
            "100 долл." to "USD", "100 US dollars" to "USD", "100 EUR" to "EUR",
            "EUR 100" to "EUR", "100 €" to "EUR", "€100" to "EUR",
            "100 евро" to "EUR", "100 euros" to "EUR", "100 BYN" to "BYN",
            "100 CNY" to "CNY", "100 JPY" to "JPY", "100 GBP" to "GBP",
            "100 TRY" to "TRY", "100 UAH" to "UAH", "100 CHF" to "CHF",
            "100 CAD" to "CAD", "100 AUD" to "AUD", "100 KRW" to "KRW",
            "100 INR" to "INR", "RUB 218.0808" to "RUB",
            "1 234,56 RUB" to "RUB", "1,234.56 USD" to "USD", "1.234,56 EUR" to "EUR")
        cases.forEach { (sample, code) ->
            val matches = recognition.recognize(sample, supported)
            assertTrue("$code not found for $sample: $matches", matches.any { code in it.money.currencies })
        }
    }

    @Test fun unrecognizedTextIsNotMoney() {
        assertTrue(recognition.recognize("No monetary value here", supported).isEmpty())
    }
}
