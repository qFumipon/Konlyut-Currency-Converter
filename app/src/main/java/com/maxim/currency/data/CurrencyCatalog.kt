package com.maxim.currency.data

import android.content.Context
import java.util.Currency
import java.util.Locale

class CurrencyCatalog(context: Context) {
    val aliases = CurrencyCatalogData.parseAliases(
        context.assets.open("currency_aliases.json").bufferedReader().use { it.readText() })
    val recognition = com.maxim.currency.domain.TextRecognition(aliases)
    val entries: List<CurrencyInfo> = CurrencyCatalogData.parseCurrencies(
        context.assets.open("currencies.json").bufferedReader().use { it.readText() })
    private val byCode = entries.associateBy { it.code }
    fun info(code: String): CurrencyInfo = byCode[code] ?: CurrencyInfo(code,
        runCatching { Currency.getInstance(code).getDisplayName(Locale.ENGLISH) }.getOrDefault(code),
        runCatching { Currency.getInstance(code).getDisplayName(Locale.forLanguageTag("ru")) }.getOrDefault(code), "")
    fun supported(rates: RateSnapshot?): List<CurrencyInfo> = entries
        .filter { rates == null || it.code in rates.rates }
        .sortedBy { it.code }
}
