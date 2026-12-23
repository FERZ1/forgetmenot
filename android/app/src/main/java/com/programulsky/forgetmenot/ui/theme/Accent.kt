package com.programulsky.forgetmenot.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Свой акцентный цвет (0.10.0) — тот же расчёт, что в tools/themes/gen.py и на
 * компьютере (windows/src/lib/themes.ts): сверяется по общим примерам
 * ACCENT_VECTORS. Цвета здесь — RGB без прозрачности (0xRRGGBB). Округление —
 * floor(x + 0.5), как в образце, а не «к чётному».
 */
object Accent {
    /** «#abc», «17654f», « #17654F » → 0x17654F; не цвет — null. */
    fun parse(text: String): Int? {
        var v = text.trim().uppercase().removePrefix("#")
        if (v.length == 3 && v.all(::isHex)) v = v.map { "$it$it" }.joinToString("")
        if (v.length != 6 || !v.all(::isHex)) return null
        return v.toInt(16)
    }

    fun hex(rgb: Int): String = "#%06X".format(rgb and 0xFFFFFF)

    private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'A'..'F'

    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun rgb(r: Int, g: Int, b: Int) = (r shl 16) or (g shl 8) or b

    private fun channel(v: Int): Double {
        val c = v / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(c: Int): Double = 0.2126 * channel(r(c)) + 0.7152 * channel(g(c)) + 0.0722 * channel(b(c))

    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun toHsl(c: Int): DoubleArray {
        val rr = r(c) / 255.0
        val gg = g(c) / 255.0
        val bb = b(c) / 255.0
        val hi = max(rr, max(gg, bb))
        val lo = min(rr, min(gg, bb))
        val light = (hi + lo) / 2
        if (hi == lo) return doubleArrayOf(0.0, 0.0, light)
        val d = hi - lo
        val sat = if (light > 0.5) d / (2 - hi - lo) else d / (hi + lo)
        val hue = when (hi) {
            rr -> (gg - bb) / d + (if (gg < bb) 6 else 0)
            gg -> (bb - rr) / d + 2
            else -> (rr - gg) / d + 4
        }
        return doubleArrayOf(hue / 6, sat, light)
    }

    private fun huePart(p: Double, q: Double, t0: Double): Double {
        var t = t0
        if (t < 0) t += 1
        if (t > 1) t -= 1
        return when {
            t < 1.0 / 6 -> p + (q - p) * 6 * t
            t < 1.0 / 2 -> q
            t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
            else -> p
        }
    }

    private fun round255(x: Double): Int = floor(x * 255 + 0.5).toInt().coerceIn(0, 255)

    private fun fromHsl(h: Double, s: Double, light: Double): Int {
        if (s == 0.0) {
            val v = round255(light)
            return rgb(v, v, v)
        }
        val q = if (light < 0.5) light * (1 + s) else light + s - light * s
        val p = 2 * light - q
        return rgb(round255(huePart(p, q, h + 1.0 / 3)), round255(huePart(p, q, h)), round255(huePart(p, q, h - 1.0 / 3)))
    }

    /** Свой цвет, который видно на фоне темы: светлее на тёмной, темнее на светлой. */
    fun readable(accent: Int, paper: Int, dark: Boolean): Int {
        if (contrast(accent, paper) >= AccentRules.MIN_CONTRAST) return accent
        val (h, s, light) = toHsl(accent)
        val sign = if (dark) 1 else -1
        var current = accent
        for (i in 1..AccentRules.MAX_STEPS) {
            current = fromHsl(h, s, min(1.0, max(0.0, light + sign * AccentRules.STEP * i)))
            if (contrast(current, paper) >= AccentRules.MIN_CONTRAST) return current
        }
        return current
    }

    /** Мягкий оттенок акцента — для выбранного пункта и включённых меток. */
    fun soft(accent: Int, surface: Int): Int {
        fun mix(a: Int, s: Int) = floor(s + (a - s) * AccentRules.SOFT + 0.5).toInt()
        return rgb(mix(r(accent), r(surface)), mix(g(accent), g(surface)), mix(b(accent), b(surface)))
    }

    /** Текст на кнопке цвета акцента: тёмный или белый — что контрастнее. */
    fun on(accent: Int): Int =
        if (contrast(accent, AccentRules.ON_DARK) >= contrast(accent, AccentRules.ON_LIGHT)) AccentRules.ON_DARK
        else AccentRules.ON_LIGHT
}

/** RGB цвета без прозрачности. */
fun Color.rgb(): Int = toArgb() and 0xFFFFFF

/** Непрозрачный цвет из RGB. */
fun colorOf(rgb: Int): Color = Color((0xFF000000L or (rgb.toLong() and 0xFFFFFFL)))

/** Своя тема поверх выбранной: подправленный акцент и всё, что от него зависит. */
fun Palette.withAccent(accent: Int?): Palette {
    if (accent == null) return this
    val readable = Accent.readable(accent and 0xFFFFFF, paper.rgb(), dark)
    return copy(
        accent = colorOf(readable),
        accentSoft = colorOf(Accent.soft(readable, surface.rgb())),
        onAccent = colorOf(Accent.on(readable)),
    )
}
