package com.maxim.currency.domain

import java.math.BigDecimal
import java.util.Locale

/** Raw input stays ungrouped; only this display representation contains spaces. */
object EditableAmount {
    fun format(raw: String, locale: Locale): String {
        val parts = raw.split('.', limit = 2)
        val integer = parts[0]
        if (!integer.matches(Regex("[+-]?[0-9]+")) ||
            (parts.size == 2 && !parts[1].matches(Regex("[0-9]*")))) return raw
        val sign = if (integer.startsWith('-') || integer.startsWith('+')) integer.take(1) else ""
        val digits = integer.removePrefix("-").removePrefix("+")
        val grouped = digits.reversed().chunked(3).joinToString(" ").reversed()
        val separator = if (locale.language == "ru") ',' else java.text.DecimalFormatSymbols(locale).decimalSeparator
        return sign + grouped + if (parts.size == 2) separator + parts[1] else ""
    }
}

data class InputState(val code: String = "USD", val raw: String = "1", val replace: Boolean = true,
    val ready: Boolean = false, val basisCode: String = code, val basisRaw: String = raw) {
    fun switchCurrency(to: String, rates: Map<String, BigDecimal>): InputState? {
        if (to == code) return this
        val converted = Conversion.convert(basisRaw.toBigDecimalOrNull() ?: BigDecimal.ZERO,
            basisCode, to, rates) ?: return null
        return copy(code = to,
            raw = if (to == basisCode) Conversion.visibleInput(basisRaw) else Conversion.editable(converted),
            replace = true, ready = true)
    }

    fun applyKey(key: String): InputState? {
        val editable = if (replace) Conversion.editable(raw.toBigDecimalOrNull() ?: BigDecimal.ZERO) else raw
        val next = when (key) {
            "C" -> "0"
            "⌫" -> editable.dropLast(1).takeUnless { it.isEmpty() || it == "-" } ?: "0"
            "." -> if (replace) "0." else if ('.' in raw) raw else raw + "."
            else -> if (key.singleOrNull()?.isDigit() != true) return null else if (replace || raw == "0") key else raw + key
        }
        if (key !in listOf("C", "⌫") && (next.count(Char::isDigit) > 36 || next.substringAfter('.', "").length > 2)) return null
        return if (next == raw && key == ".") copy(replace = false)
            else copy(raw = next, replace = false, basisCode = code, basisRaw = next)
    }
}
