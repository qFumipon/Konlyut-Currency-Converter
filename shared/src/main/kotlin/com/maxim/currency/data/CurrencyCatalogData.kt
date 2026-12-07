package com.maxim.currency.data

import com.google.gson.JsonParser

/** Platform-neutral catalog parsing. Android loads the same packaged JSON as the future desktop app. */
object CurrencyCatalogData {
    fun parseAliases(json: String): Map<String, List<String>> =
        JsonParser.parseString(json).asJsonObject.entrySet().associate { (name, codes) ->
            name to codes.asJsonArray.map { it.asString }
        }

    fun parseCurrencies(json: String): List<CurrencyInfo> =
        JsonParser.parseString(json).asJsonArray.map {
            val o = it.asJsonObject
            CurrencyInfo(o["code"].asString, o["en"].asString, o["ru"].asString, o["country"].asString)
        }
}
