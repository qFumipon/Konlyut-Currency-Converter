package com.maxim.currency

import com.maxim.currency.data.CurrencyCatalogData
import com.maxim.currency.data.SettingsCodec
import com.maxim.currency.domain.CurrencyPreferences
import com.maxim.currency.domain.TextRecognition
import org.junit.Assert.*
import org.junit.Test

class CurrencyPreferencesTest {
    private val aliases = CurrencyCatalogData.parseAliases(
        requireNotNull(javaClass.getResourceAsStream("/currency_aliases.json")).bufferedReader().use { it.readText() })
    private val recognition = TextRecognition(aliases)

    @Test fun rememberedAmbiguitySurvivesPersistenceAndCanBeChangedOrRemoved() {
        val first = requireNotNull(CurrencyPreferences.put(emptyMap(), " РУБ. ", "RUB", aliases))
        assertEquals("RUB", CurrencyPreferences.resolve(first, "руб.", listOf("BYN", "RUB")))
        val restored = SettingsCodec.decode(SettingsCodec.encode(SettingsCodec.decode(null).copy(currencyPreferences = first)))
        assertEquals("RUB", CurrencyPreferences.resolve(restored.currencyPreferences, "РУБ.", listOf("BYN", "RUB")))
        val changed = requireNotNull(CurrencyPreferences.put(first, "руб.", "BYN", aliases))
        assertEquals("BYN", CurrencyPreferences.resolve(changed, "руб.", listOf("BYN", "RUB")))
        assertNull(CurrencyPreferences.resolve(changed - "руб.", "руб.", listOf("BYN", "RUB")))
    }

    @Test fun explicitCodesAndFullNamesTakePriorityAndDuplicatesReplace() {
        val saved = requireNotNull(CurrencyPreferences.put(emptyMap(), "руб.", "RUB", aliases))
        assertEquals(1, requireNotNull(CurrencyPreferences.put(saved, "РУБ.", "RUB", aliases)).size)
        assertEquals("BYN", CurrencyPreferences.resolve(saved, "BYN", listOf("BYN")))
        assertEquals("BYN", CurrencyPreferences.resolve(saved, "белорусских рублей", listOf("BYN")))
        assertNull(CurrencyPreferences.put(saved, "USD", "RUB", aliases))
        assertNull(CurrencyPreferences.put(saved, "случайный текст", "RUB", aliases))
    }

    @Test fun ambiguousSymbolsOnlyAcceptActualCandidates() {
        val saved = requireNotNull(CurrencyPreferences.put(emptyMap(), "¥", "CNY", aliases))
        assertEquals("CNY", CurrencyPreferences.resolve(saved, "¥", listOf("JPY", "CNY")))
        assertNull(CurrencyPreferences.put(saved, "¥", "RUB", aliases))
        val match = recognition.recognize("500 руб.", setOf("RUB", "BYN")).single().money
        assertEquals("RUB", CurrencyPreferences.resolve(
            requireNotNull(CurrencyPreferences.put(emptyMap(), match.token, "RUB", aliases)),
            match.token, match.currencies))
    }

    @Test fun groupedRublesCoverInflectionsButNeverExplicitBelarusianName() {
        val group = requireNotNull(CurrencyPreferences.putGroup(emptyMap(), emptyMap(), "руб", "RUB", aliases))
        val restored = SettingsCodec.decode(SettingsCodec.encode(SettingsCodec.decode(null)
            .copy(currencyPreferenceGroups = group)))
        for (text in listOf("100 руб", "100 руб.", "100 рублей", "100 рубля", "100 рубль")) {
            val money = recognition.recognize(text, setOf("BYN", "RUB")).single().money
            assertEquals(text, "RUB", CurrencyPreferences.resolve(emptyMap(), restored.currencyPreferenceGroups,
                money.token, money.currencies, aliases))
        }
        for (text in listOf("100 BYN", "100 белорусских рублей")) {
            val money = recognition.recognize(text, setOf("BYN", "RUB")).single().money
            assertEquals("BYN", CurrencyPreferences.resolve(emptyMap(), group, money.token,
                money.currencies, aliases))
        }
    }

    @Test fun groupScopeConflictsAndLegacyExactStayIndependent() {
        val legacy = requireNotNull(CurrencyPreferences.put(emptyMap(), "руб.", "BYN", aliases))
        assertNull(CurrencyPreferences.putGroup(emptyMap(), legacy, "руб", "RUB", aliases))
        val group = requireNotNull(CurrencyPreferences.putGroup(emptyMap(), emptyMap(), "руб", "RUB", aliases))
        assertNull(CurrencyPreferences.putGroup(group, emptyMap(), "рублей", "BYN", aliases))
        assertNull(CurrencyPreferences.putExact(emptyMap(), group, "руб.", "BYN", aliases))
        assertEquals("BYN", CurrencyPreferences.resolve(legacy, group, "руб.",
            listOf("BYN", "RUB"), aliases))
        assertNull(CurrencyPreferences.resolve(emptyMap(), group - "руб", "рублей",
            listOf("BYN", "RUB"), aliases))
        assertNull(CurrencyPreferences.resolve(legacy, emptyMap(), "рублей",
            listOf("BYN", "RUB"), aliases))
    }

    @Test fun dollarGroupCoversInflectionsButNotIndependentSymbol() {
        val group = requireNotNull(CurrencyPreferences.putGroup(emptyMap(), emptyMap(), "долларов", "USD", aliases))
        for (word in listOf("доллар", "доллара", "долларов", "долл.")) {
            assertEquals("USD", CurrencyPreferences.resolve(emptyMap(), group, word,
                CurrencyPreferences.candidates(word, aliases), aliases))
        }
        assertNull(CurrencyPreferences.resolve(emptyMap(), group, "$", listOf("USD", "CAD"), aliases))
    }

    @Test fun legacyExactRuleDoesNotExpandUntilUserChangesScope() {
        val oldJson = """{"currencyPreferences":{"руб":"RUB"}}"""
        val old = SettingsCodec.decode(oldJson)
        assertTrue(old.currencyPreferenceGroups.isEmpty())
        assertNull(CurrencyPreferences.resolve(old.currencyPreferences, old.currencyPreferenceGroups,
            "рублей", listOf("BYN", "RUB"), aliases))
        val upgraded = requireNotNull(CurrencyPreferences.putGroup(old.currencyPreferenceGroups,
            old.currencyPreferences - "руб", "руб", "RUB", aliases))
        assertEquals("RUB", CurrencyPreferences.resolve(old.currencyPreferences - "руб", upgraded,
            "рублей", listOf("BYN", "RUB"), aliases))
        val reverted = requireNotNull(CurrencyPreferences.putExact(emptyMap(), upgraded - "руб",
            "руб", "RUB", aliases))
        assertNull(CurrencyPreferences.resolve(reverted, emptyMap(), "рублей",
            listOf("BYN", "RUB"), aliases))
    }
}
