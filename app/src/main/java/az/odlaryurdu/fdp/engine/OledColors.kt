package az.odlaryurdu.fdp.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Colours of a page on black paper. Every colour keeps its hue: dark letters get light, light areas get dark, and
 * strong colours stay as they are as long as white letters can be read on them. All colours are 0xRRGGBB.
 */
object OledColors {
    /** Letters, and signs drawn as shapes. */
    fun letter(rgb: Int): Int = change(rgb, { max(it, 1 - it) }, least = 0.36f)

    /** Lines: what was hardly seen on white is hardly seen on black. */
    fun line(rgb: Int): Int = change(rgb, { max(1 - it, 0.16f) }, least = 0.05f)

    /** Areas something can be written on. [isPaper] is for those that are as good as the whole page. */
    fun area(rgb: Int, isPaper: Boolean): Int = change(rgb, { if (it > 0.5f) 1 - it else if (isPaper) it else max(it, 0.13f) }, most = 0.24f)

    fun isLight(rgb: Int) = lightness(rgb) > 0.6f && luminance(rgb) > 0.35f
    /** Whether a small shape of this colour could not be seen on black. */
    fun isDark(rgb: Int) = luminance(rgb).let { it < 0.05f || it < 0.18f && spread(rgb) < 70 }

    /** The light of a colour, from 0 for black to 1 for white, as the eye sees it. */
    fun luminance(rgb: Int): Float = 0.2126f * light(rgb shr 16) + 0.7152f * light(rgb shr 8) + 0.0722f * light(rgb)

    private fun light(v: Int): Float = ((v and 0xFF) / 255f).let { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).pow(2.4f) }

    private fun strongest(rgb: Int) = max(rgb shr 16 and 0xFF, max(rgb shr 8 and 0xFF, rgb and 0xFF))
    private fun weakest(rgb: Int) = min(rgb shr 16 and 0xFF, min(rgb shr 8 and 0xFF, rgb and 0xFF))
    private fun lightness(rgb: Int): Float = (strongest(rgb) + weakest(rgb)) / 510f
    /** How far a colour is from grey. */
    fun spread(rgb: Int): Int = strongest(rgb) - weakest(rgb)

    private inline fun change(rgb: Int, lightness: (Float) -> Float, least: Float = 0f, most: Float = 1f): Int {
        val old = lightness(rgb)
        val new = lightness(old)
        var c = if (abs(new - old) < 0.002f) rgb and 0xFFFFFF else withLightness(rgb, old, new)
        // Small steps towards white or black keep the hue.
        var steps = 0
        while (luminance(c) < least && steps++ < 20) c = mix(c, 0xFF)
        while (luminance(c) > most && steps++ < 20) c = mix(c, 0)
        return c
    }

    private fun mix(rgb: Int, to: Int): Int = each { shift -> (rgb shr shift and 0xFF).let { it + (to - it) * 0.1f } }

    /** The same hue and saturation with another lightness. */
    private fun withLightness(rgb: Int, old: Float, new: Float): Int {
        val room = 1 - abs(2 * old - 1)
        val k = if (room < 0.02f) 0f else (1 - abs(2 * new - 1)) / room
        return each { shift -> (new + ((rgb shr shift and 0xFF) / 255f - old) * k) * 255 }
    }

    private inline fun each(value: (Int) -> Float): Int = listOf(16, 8, 0).fold(0) { all, shift -> all or ((value(shift) + 0.5f).toInt().coerceIn(0, 255) shl shift) }
}
