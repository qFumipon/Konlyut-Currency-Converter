package com.maxim.currency.desktop

import java.awt.Color
import java.util.Locale

/** Editing state keeps hue even when the visible RGB value is achromatic. */
internal data class HsvColor(val hue: Float, val saturation: Float, val value: Float) {
    fun withHue(next: Float): HsvColor = copy(hue = next.coerceIn(0f, 1f))
    fun withSaturationValue(s: Float, v: Float): HsvColor =
        copy(saturation = s.coerceIn(0f, 1f), value = v.coerceIn(0f, 1f))

    fun hex(): String = String.format(Locale.ROOT, "%06X",
        Color.HSBtoRGB(hue, saturation, value) and 0xFFFFFF)

    companion object {
        fun fromHex(hex: String, previous: HsvColor? = null): HsvColor {
            require(hex.matches(Regex("[0-9A-Fa-f]{6}")))
            val components = (0..2).map { hex.substring(it * 2, it * 2 + 2).toInt(16) }
            val hsv = Color.RGBtoHSB(components[0], components[1], components[2], null)
            val achromatic = hsv[1] == 0f || hsv[2] == 0f
            return HsvColor(
                if (achromatic) previous?.hue ?: hsv[0] else hsv[0],
                if (hsv[2] == 0f) previous?.saturation ?: hsv[1] else hsv[1],
                hsv[2])
        }
    }
}
