package com.maxim.currency.desktop.steam

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

internal const val STEAM_PRICE_SCRIPT = "4.18"

private val traceWord = Regex("[A-Za-z0-9_-]{1,48}")
private val tracePrice = Regex("""[\p{L}\p{Sc}\d .,/'’\u00A0\u202F–—-]{1,96}""")
private val cssValue = Regex("""(?:auto|none|static|relative|absolute|fixed|sticky|line-through|underline|overline|-?\d+(?:\.\d+)?(?:px|%)?)""")

/** Never export a page-provided response verbatim, including unknown nested fields. */
internal fun sanitizedTrace(raw: JsonObject): JsonObject {
    fun JsonObject.copyScalar(source: JsonObject, key: String, accepts: (JsonPrimitive) -> Boolean) {
        source[key]?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.takeIf(accepts)?.let { add(key, it) }
    }
    fun JsonObject.words(source: JsonObject, vararg keys: String) {
        for (key in keys) copyScalar(source, key) { it.isString && traceWord.matches(it.asString) }
    }
    fun JsonObject.flags(source: JsonObject, vararg keys: String) {
        for (key in keys) copyScalar(source, key) { it.isBoolean }
    }
    fun JsonObject.counts(source: JsonObject, vararg keys: String) {
        for (key in keys) copyScalar(source, key) { it.isNumber && it.asString.toIntOrNull() in 0..200 }
    }
    val result = JsonObject()
    result.words(raw, "state", "kind", "doc")
    result.copyScalar(raw, "scriptBuild") { it.isString && it.asString == STEAM_PRICE_SCRIPT }
    result.flags(raw, "active", "previous", "runningPrevious")
    result.counts(raw, "legacyPresent", "retired")
    if (!raw.has("rows")) return result
    val rows = JsonArray()
    for (element in raw.getAsJsonArray("rows").take(12)) {
        if (!element.isJsonObject) continue
        val source = element.asJsonObject
        val row = JsonObject()
        row.copyScalar(source, "value") { it.isString && tracePrice.matches(it.asString) && it.asString.any(Char::isDigit) }
        if (!row.has("value")) continue
        row.words(source, "area", "role", "result", "visibility", "decoration")
        row.copyScalar(source, "currency") { it.isString && it.asString.matches(Regex("[A-Z]{3}")) }
        row.copyScalar(source, "batchId") { it.asString.toIntOrNull() in 0..199 }
        row.flags(source, "note", "noteInView", "fallback", "defaultDirection")
        row.copyScalar(source, "structure") {
            it.isString && it.asString in setOf("search", "column", "dlc", "purchase", "tab", "card", "unknown")
        }
        row.copyScalar(source, "direction") { it.isString && it.asString in setOf("beside", "below") }
        source.getAsJsonArray("rect")?.takeIf { it.size() == 4 && it.all { v ->
            v.isJsonPrimitive && v.asJsonPrimitive.isNumber && v.asString.toIntOrNull() != null
        } }?.let { row.add("rect", it) }
        source.getAsJsonArray("classes")?.let { values ->
            row.add("classes", JsonArray().apply { values.take(6).filter { v ->
                v.isJsonPrimitive && v.asJsonPrimitive.isString && traceWord.matches(v.asString)
            }.forEach { add(it) } })
        }
        source.getAsJsonArray("pseudo")?.let { styles ->
            row.add("pseudo", JsonArray().apply {
                for (style in styles.take(2).filter { it.isJsonObject }) add(JsonObject().apply {
                    flags(style.asJsonObject, "empty")
                    for (key in listOf("top", "height", "position", "borderBottom", "decoration"))
                        copyScalar(style.asJsonObject, key) { it.isString && cssValue.matches(it.asString) }
                })
            })
        }
        rows.add(row)
    }
    result.add("rows", rows)
    return result
}
