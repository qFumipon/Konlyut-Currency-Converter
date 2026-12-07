package com.maxim.currency.desktop

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextRange
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.util.Locale

class AmountFieldTest {
    @Test fun liveGroupingPreservesRawTextAndCursorOffsets() {
        val result = AmountVisualTransformation(Locale.forLanguageTag("ru-RU"))
            .filter(AnnotatedString("1234567.00"))
        assertEquals("1 234 567,00", result.text.text)
        assertEquals(9, result.offsetMapping.originalToTransformed(7))
        assertEquals(7, result.offsetMapping.transformedToOriginal(9))
        assertEquals(1, result.offsetMapping.transformedToOriginal(2))
    }

    @Test fun editingAcceptsLocaleSeparatorAndGroupedPaste() {
        assertEquals("1234.56", normalizeAmountEdit("1 234,56"))
        assertEquals("1234.56", normalizeAmountEdit("1,234.56"))
        assertEquals("0.", normalizeAmountEdit(","))
        assertEquals("0", normalizeAmountEdit(""))
        assertNull(normalizeAmountEdit("1.2.3"))
        assertNull(normalizeAmountEdit("22 807,5598"))
        assertEquals("22807.56", normalizeAmountEdit("22 807,56"))
    }

    @Test fun calculatedValuesUseConsistentGrouping() {
        assertEquals("411 817,57", displayAmount(BigDecimal("411817.57"), Locale.forLanguageTag("ru-RU")))
        assertEquals("411,817.57", displayAmount(BigDecimal("411817.57"), Locale.US))
    }

    @Test fun commaAndGroupingKeepCaretPosition() {
        assertEquals(TextRange(3), normalizedAmountSelection("12,345", TextRange(3), "12.345"))
        assertEquals(TextRange(5), normalizedAmountSelection("1 234,56", TextRange(6), "1234.56"))
        assertEquals(TextRange(1), normalizedAmountSelection(",", TextRange(0), "0."))
    }

    @Test fun paletteDragCoordinatesStayInsideColorBounds() {
        assertEquals(0f to 1f, paletteCoordinates(Offset(-20f, -10f), 100, 100))
        assertEquals(.5f to .25f, paletteCoordinates(Offset(50f, 75f), 100, 100))
        assertEquals(1f to 0f, paletteCoordinates(Offset(150f, 200f), 100, 100))
    }
}
