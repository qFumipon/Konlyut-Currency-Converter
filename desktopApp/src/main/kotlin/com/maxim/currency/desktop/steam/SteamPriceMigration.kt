package com.maxim.currency.desktop.steam

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxim.currency.desktop.DesktopStorage
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

// Read only the compatible global values. Writing steam.json with placement ends migration.
internal fun migrateSteamAppearance(storage: DesktopStorage, raw: String?, saved: SteamPreferences): SteamPreferences {
    if (raw != null && runCatching { JsonParser.parseString(raw).asJsonObject.has("placement") }.getOrDefault(true))
        return saved
    val fallback = saved.copy(placement = PricePlacement.AUTO)
    return runCatching {
        val version = listOf(2, 1).firstOrNull {
            !Files.notExists(storage.directory.resolve("steam-appearance-v$it.json"), NOFOLLOW_LINKS)
        } ?: return saved
        val path = storage.directory.resolve("steam-appearance-v$version.json")
        require(Files.isRegularFile(path, NOFOLLOW_LINKS))
        val data = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(262145) }
        require(data.size <= 262144)
        val root = JsonParser.parseString(data.decodeToString(throwOnInvalidSequence = true)).asJsonObject
        require(root["version"].asInt == version)
        if (version == 2) require(root["format"].asString == "profiles")
        val profiles = root.getAsJsonArray("profiles")
        require(profiles.size() in 1..12)
        val active = profiles[root["active"].asInt].asJsonObject
        val rules = active.getAsJsonObject("rules")
        val base = rules.getAsJsonObject("BASE")?.getAsJsonObject("values") ?: JsonObject()
        fun value(key: String) = base.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val specific = rules.entrySet().any { (key, rule) ->
            key != "BASE" && rule.asJsonObject["enabled"].asBoolean &&
                rule.asJsonObject.getAsJsonObject("values").has("POSITION")
        } || active.getAsJsonObject("blocks")?.entrySet()?.any { (_, block) ->
            block.asJsonObject.entrySet().any { (_, props) -> props.asJsonObject.has("POSITION") }
        } == true
        saved.copy(
            placement = if (specific) PricePlacement.AUTO else when (value("POSITION")) {
                "right" -> PricePlacement.BESIDE
                "below" -> PricePlacement.BELOW
                null -> saved.placement
                else -> PricePlacement.AUTO
            },
            size = when (value("SIZE")) {
                "11" -> "small"
                "13" -> "medium"
                "15" -> "large"
                else -> saved.size
            },
            priceColor = validSteamColor(value("COLOR")) ?: saved.priceColor,
            currencyCode = when (value("CODE")) {
                "on" -> true
                "off" -> false
                else -> saved.currencyCode
            }
        )
    }.getOrDefault(fallback)
}
