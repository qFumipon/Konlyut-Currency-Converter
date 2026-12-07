package com.maxim.currency.desktop

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.maxim.currency.domain.EditableAmount
import java.util.Locale

/** Editing always uses the canonical value; grouping never enters persisted input. */
internal class AmountVisualTransformation(private val locale: Locale) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val formatted = EditableAmount.format(raw, locale)
        val originalToVisual = IntArray(raw.length + 1)
        var source = 0
        for (visual in formatted.indices) {
            if (source < raw.length && (formatted[visual] == raw[source] ||
                    raw[source] == '.' && (formatted[visual] == ',' || formatted[visual] == '.'))) {
                originalToVisual[++source] = visual + 1
            }
        }
        while (source < raw.length) originalToVisual[++source] = formatted.length
        val map = object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = originalToVisual[offset.coerceIn(0, raw.length)]
            override fun transformedToOriginal(offset: Int): Int {
                val target = offset.coerceIn(0, formatted.length)
                return (0..raw.length).lastOrNull { originalToVisual[it] <= target } ?: 0
            }
        }
        return TransformedText(AnnotatedString(formatted), map)
    }
}

internal fun normalizeAmountEdit(value: String): String? {
    val mixed = if ('.' in value && ',' in value) {
        val amount = com.maxim.currency.domain.MoneyParser.parseNumbers(value)?.singleOrNull()
            ?: return null
        com.maxim.currency.domain.Conversion.canonical(amount)
    } else value
    val cleaned = mixed.replace(" ", "").replace("\u00a0", "").replace("\u202f", "")
        .replace(',', '.').ifEmpty { "0" }.let { if (it.startsWith('.')) "0$it" else it }
    return cleaned.takeIf { it.matches(Regex("[0-9]{1,36}(\\.[0-9]{0,2})?")) &&
        it.count(Char::isDigit) <= 36 }
}

/** Preserve the selection when a typed comma or grouped paste is normalized. */
internal fun normalizedAmountSelection(value: String, selection: TextRange, raw: String): TextRange {
    if (value == raw) return selection
    if ('.' in value && ',' in value) return TextRange(raw.length)
    fun map(offset: Int): Int {
        val before = value.take(offset.coerceIn(0, value.length))
        val kept = before.count { it != ' ' && it != '\u00a0' && it != '\u202f' }
        val leadingZero = if (value.startsWith('.') || value.startsWith(',')) 1 else 0
        return (kept + leadingZero).coerceIn(0, raw.length)
    }
    return TextRange(map(selection.start), map(selection.end))
}

internal fun displayAmount(value: java.math.BigDecimal, locale: Locale): String =
    com.maxim.currency.domain.Conversion.display(value, locale)
        .replace('\u00a0', ' ').replace('\u202f', ' ')
