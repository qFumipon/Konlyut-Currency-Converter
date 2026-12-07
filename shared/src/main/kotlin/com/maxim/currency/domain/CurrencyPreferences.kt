package com.maxim.currency.domain

import java.util.Locale

/** Preferences only disambiguate tokens already matching the selected currency. */
object CurrencyPreferences {
    fun token(value: String): String = TextRecognition.normalize(value)
        .replace(Regex("\\s*\\.\\s*$"), ".")
    fun candidates(designation: String, aliases: Map<String, List<String>>): List<String> {
        val key = token(designation)
        aliases.entries.firstOrNull { token(it.key) == key }?.value?.let { return it }
        val supported = aliases.values.flatten().toSet()
        return (MoneyParser.parse("1$key", supported) as? ParseResult.Success)?.money?.currencies.orEmpty()
    }
    fun put(existing: Map<String, String>, designation: String, code: String,
        aliases: Map<String, List<String>>): Map<String, String>? {
        val key = token(designation)
        val candidates = candidates(key, aliases)
        if (key.isEmpty() || key.length > 80 || !code.matches(Regex("[A-Z]{3}")) ||
            candidates.size < 2 || code !in candidates) return null
        return existing + (key to code)
    }
    fun resolve(preferences: Map<String, String>, designation: String,
        candidates: List<String>): String? {
        if (candidates.size < 2) return candidates.singleOrNull()
        return preferences[token(designation)]?.takeIf { it in candidates }
    }
    /** A group contains only ambiguous single-word inflections with the same candidate set. */
    fun related(designation: String, aliases: Map<String, List<String>>): Set<String> {
        val key = token(designation)
        val root = key.removeSuffix(".")
        val choices = candidates(key, aliases).toSet()
        if (root.length < 3 || !root.all(Char::isLetter) || choices.size < 2) return setOf(key)
        val stem = root.take(3)
        return aliases.entries.asSequence().filter { (alias, codes) ->
            val word = token(alias).removeSuffix(".")
            word.length >= 3 && word.all(Char::isLetter) && word.startsWith(stem) &&
                codes.size >= 2 && codes.toSet() == choices
        }.map { token(it.key) }.toSet() + key
    }
    fun putGroup(existing: Map<String, String>, exact: Map<String, String>,
        designation: String, code: String, aliases: Map<String, List<String>>): Map<String, String>? {
        val key = token(designation)
        val members = related(key, aliases)
        if (key.isEmpty() || key.length > 80 || code !in candidates(key, aliases) ||
            candidates(key, aliases).size < 2) return null
        if (members.any { exact[it]?.let { saved -> saved != code } == true }) return null
        if (existing.keys.any { other -> related(other, aliases).any { it in members } }) return null
        return existing + (key to code)
    }
    fun putExact(existing: Map<String, String>, groups: Map<String, String>,
        designation: String, code: String, aliases: Map<String, List<String>>): Map<String, String>? {
        val key = token(designation)
        if (groups.any { (anchor, saved) -> saved != code && key in related(anchor, aliases) }) return null
        return put(existing, key, code, aliases)
    }
    fun resolve(exact: Map<String, String>, groups: Map<String, String>, designation: String,
        candidates: List<String>, aliases: Map<String, List<String>>): String? {
        if (candidates.size < 2) return candidates.singleOrNull()
        val key = token(designation)
        exact[key]?.takeIf { it in candidates }?.let { return it }
        val matches = groups.filter { (anchor, code) ->
            code in candidates && key in related(anchor, aliases)
        }.values.toSet()
        return matches.singleOrNull()
    }
    fun sanitize(preferences: Map<String, String>, aliases: Map<String, List<String>>): Map<String, String> =
        preferences.entries.take(200).mapNotNull { (key, code) ->
            put(emptyMap(), key, code.uppercase(Locale.ROOT), aliases)?.entries?.singleOrNull()?.toPair()
        }.toMap()
}
