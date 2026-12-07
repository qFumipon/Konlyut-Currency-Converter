package com.maxim.currency.data

import java.util.Locale

data class CurrencyInfo(val code: String, val en: String, val ru: String, val country: String) {
    fun name(russian: Boolean): String = if (russian) ru else en
    val flag: String get() = if (country.length == 2) country.uppercase(Locale.ROOT).map {
        String(Character.toChars(0x1F1E6 + it.code - 'A'.code))
    }.joinToString("") else "🌐"
}
