package com.maxim.currency.desktop

import com.google.gson.JsonParser

internal val HOME_SCALES = 75..150 step 5

internal fun nearestHomeScale(value: Float): Int =
    HOME_SCALES.minBy { kotlin.math.abs(it - value) }

internal data class DesktopPreferences(
    val minimizeToTray: Boolean = false,
    val autoStart: Boolean = false,
    val hotkeyEnabled: Boolean = false,
    val hotkey: String = "Ctrl+Alt+C",
    val x: Int? = null, val y: Int? = null, val width: Int? = null, val height: Int? = null,
    val layoutVersion: Int = 2,
    val compactSidebar: Boolean = false,
    val homeScale: Int = 100
) {
    companion object {
        fun decode(json: String?): DesktopPreferences = runCatching {
            val data = JsonParser.parseString(json ?: return DesktopPreferences()).asJsonObject
            fun bool(key: String) = data.get(key)?.asBoolean ?: false
            fun int(key: String) = data.get(key)?.asInt
            val currentLayout = (data.get("layoutVersion")?.asInt ?: 1) >= 2
            DesktopPreferences(bool("minimizeToTray"), bool("autoStart"),
                bool("hotkeyEnabled"), data.get("hotkey")?.asString ?: "Ctrl+Alt+C",
                if (currentLayout) int("x") else null, if (currentLayout) int("y") else null,
                if (currentLayout) int("width") else null,
                if (currentLayout) int("height") else null,
                compactSidebar = data.get("compactSidebar")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                    ?.asBoolean ?: false,
                homeScale = data.get("homeScale")?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull()
                    ?.takeIf { it in HOME_SCALES } ?: 100)
        }.getOrDefault(DesktopPreferences())
    }

    fun encode(): String = com.google.gson.JsonObject().apply {
        addProperty("minimizeToTray", minimizeToTray)
        addProperty("autoStart", autoStart)
        addProperty("hotkeyEnabled", hotkeyEnabled)
        addProperty("hotkey", hotkey)
        addProperty("layoutVersion", layoutVersion)
        addProperty("compactSidebar", compactSidebar)
        addProperty("homeScale", homeScale)
        x?.let { addProperty("x", it) }; y?.let { addProperty("y", it) }
        width?.let { addProperty("width", it) }; height?.let { addProperty("height", it) }
    }.toString()
}

internal fun validatedWindowBounds(preferences: DesktopPreferences,
    screens: List<java.awt.Rectangle>): java.awt.Rectangle? {
    val x = preferences.x ?: return null
    val y = preferences.y ?: return null
    val width = (preferences.width ?: return null).coerceAtLeast(500)
    val height = (preferences.height ?: return null).coerceAtLeast(360)
    val requested = java.awt.Rectangle(x, y, width, height)
    val screen = screens.firstOrNull { it.intersects(requested) &&
        it.intersection(requested).width >= 100 && it.intersection(requested).height >= 100 }
        ?: screens.firstOrNull() ?: return null
    val w = width.coerceAtMost(screen.width)
    val h = height.coerceAtMost(screen.height)
    return java.awt.Rectangle(x.coerceIn(screen.x, screen.x + screen.width - w),
        y.coerceIn(screen.y, screen.y + screen.height - h), w, h)
}
