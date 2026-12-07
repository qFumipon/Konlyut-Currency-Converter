package com.maxim.currency

import com.maxim.currency.domain.EditableAmount
import com.maxim.currency.domain.InputState
import com.maxim.currency.domain.UserSettings
import com.maxim.currency.data.SettingsCodec
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.util.Locale

class EditableAmountTest {
    @Test fun groupingAppearsAtTheFourthDigitWithoutChangingRawAmount() {
        var state = InputState(raw = "0", replace = true)
        val expected = listOf("1", "10", "100", "1 000", "10 000", "100 000", "1 000 000")
        for ((index, shown) in expected.withIndex()) {
            val digit = "1000000"[index]
            state = state.applyKey(digit.toString())!!
            assertEquals(shown, EditableAmount.format(state.raw, Locale.forLanguageTag("ru")))
        }
        assertEquals("1000000", state.raw)
        assertEquals(BigDecimal("1000000"), state.raw.toBigDecimal())
        assertEquals("1 234 567 890 123", EditableAmount.format("1234567890123", Locale.US))
    }

    @Test fun fractionsTrailingZerosAndDecimalSeparatorStayVisible() {
        var state = InputState(raw = "1234", replace = false)
        state = state.applyKey(".")!!
        assertEquals("1 234,", EditableAmount.format(state.raw, Locale.forLanguageTag("ru")))
        state = state.applyKey("5")!!.applyKey("0")!!
        assertEquals("1 234,50", EditableAmount.format(state.raw, Locale.forLanguageTag("ru")))
        assertEquals("1 234.50", EditableAmount.format(state.raw, Locale.US))
        assertEquals("1 000 000,01", EditableAmount.format("1000000.01", Locale.forLanguageTag("ru")))
    }

    @Test fun backspaceAndDoubleZeroActOnRawDigits() {
        var state = InputState(raw = "1234", replace = false)
        assertEquals("123", state.applyKey("⌫")!!.raw)
        state = state.applyKey("0")!!.applyKey("0")!!
        assertEquals("123400", state.raw)
        assertEquals("123 400", EditableAmount.format(state.raw, Locale.US))
        assertEquals("0", state.applyKey("C")!!.raw)
        assertEquals("0", state.applyKey("C")!!.applyKey("⌫")!!.raw)
    }

    @Test fun currencySwitchKeepsPrecisionUntilEditing() {
        val rates = mapOf("USD" to BigDecimal.ONE, "RUB" to BigDecimal("90.12345"))
        val start = InputState("USD", "1234.5600", replace = false)
        val switched = start.switchCurrency("RUB", rates)!!
        assertEquals("1234.5600", start.raw)
        assertEquals(0, start.raw.toBigDecimal().compareTo(switched.switchCurrency("USD", rates)!!.raw.toBigDecimal()))
        assertEquals("1234.5600", start.raw)
        assertTrue(EditableAmount.format(switched.raw, Locale.US).contains(' '))
    }

    @Test fun switchingUsesPreciseBasisButOnlyTwoEditableDecimals() {
        val rates = mapOf("USD" to BigDecimal.ONE, "KZT" to BigDecimal("456.151196"),
            "RUB" to BigDecimal("83.0128"))
        var state = InputState("USD", "50", replace = false)
        val originalRub = com.maxim.currency.domain.Conversion.convert(state.basisRaw.toBigDecimal(),
            state.basisCode, "RUB", rates)
        repeat(30) {
            state = state.switchCurrency("KZT", rates)!!
            assertEquals("22807.56", state.raw)
            assertEquals("50", state.basisRaw)
            assertEquals("50", state.copy(replace = false).applyKey(".")!!.basisRaw)
            assertEquals(originalRub, com.maxim.currency.domain.Conversion.convert(
                state.basisRaw.toBigDecimal(), state.basisCode, "RUB", rates))
            state = state.switchCurrency("USD", rates)!!
            assertEquals("50", state.raw)
        }
        state = state.switchCurrency("KZT", rates)!!.applyKey("7")!!
        assertEquals("7", state.raw)
        assertEquals("KZT", state.basisCode)
        assertEquals("7", state.basisRaw)
        assertNull(state.copy(raw = "1.23", replace = false).applyKey("4"))
    }

    @Test fun preciseBasisSurvivesSettingsRoundTrip() {
        val saved = UserSettings(active = "KZT", amount = "22807.56",
            amountBasisCode = "USD", amountBasis = "50")
        val restored = SettingsCodec.decode(SettingsCodec.encode(saved))
        assertEquals("22807.56", restored.amount)
        assertEquals("USD", restored.amountBasisCode)
        assertEquals("50", restored.amountBasis)
        assertNull(SettingsCodec.decode("{\"amountBasisCode\":\"bad!\",\"amountBasis\":\"oops\"}").amountBasis)
    }

    @Test fun returningToSourceCurrencyPreservesTypedTrailingZeros() {
        val rates = mapOf("USD" to BigDecimal.ONE, "KZT" to BigDecimal("456.151196"))
        val original = InputState("USD", "1.20", replace = false)
        val returned = original.switchCurrency("KZT", rates)!!.switchCurrency("USD", rates)!!
        assertEquals("1.20", returned.raw)
        assertEquals("1.20", returned.basisRaw)
    }
}
