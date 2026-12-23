package app.gumpaper.core.model

import kotlin.math.abs

/** A plain word for a colour, for screen readers: a pen has no typed name (UX-06), only how it looks. */
object ColourName {
    fun of(argb: Int): String {
        val r = (argb shr 16) and 255; val g = (argb shr 8) and 255; val b = argb and 255
        val max = maxOf(r, g, b); val min = minOf(r, g, b); val d = max - min
        val light = (max + min) / 510.0
        val sat = if (d == 0) 0.0 else d / (255.0 * (1 - abs(2 * light - 1)))
        if (light < 0.09) return "black"
        if (light > 0.96) return "white"
        if (d < 14 || sat < 0.1) return when { light > 0.88 -> "white"; light > 0.62 -> "light grey"; light > 0.32 -> "grey"; light > 0.15 -> "dark grey"; else -> "black" }
        val hue = 60 * when (max) { r -> ((g - b).toDouble() / d).mod(6.0); g -> (b - r).toDouble() / d + 2; else -> (r - g).toDouble() / d + 4 }
        // Dull or deep oranges are what people call brown, and pale ones cream.
        if (hue in 15.0..50.0) {
            if (light > 0.82) return "cream"
            if (light < 0.42 && (hue < 40 || sat < 0.6) || light < 0.6 && sat < 0.45) return if (light < 0.2) "dark brown" else "brown"
        }
        val name = when {
            hue < 15 || hue >= 345 -> if (light > 0.68) "pink" else "red"
            hue < 42 -> "orange"
            hue < 68 -> "yellow"
            hue < 165 -> "green"
            hue < 195 -> "teal"
            hue < 255 -> "blue"
            hue < 290 -> "purple"
            else -> "pink"
        }
        return when {
            light < 0.345 -> "dark $name"
            light > 0.72 && name != "pink" && name != "yellow" -> "light $name"
            else -> name
        }
    }
}
