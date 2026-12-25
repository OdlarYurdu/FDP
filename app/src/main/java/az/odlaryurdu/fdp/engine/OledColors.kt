package az.odlaryurdu.fdp.engine

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Colours of a page on black paper. Every colour keeps its hue: dark letters get light, light areas get dark, and
 * strong colours stay as they are as long as white letters can be read on them. All colours are 0xRRGGBB.
 */
object OledColors {
    /** Letters, and signs drawn as shapes. */
    fun letter(rgb: Int): Int = glowing(rgb, 1f, change(rgb, { max(it, 1 - it) }, least = 0.36f))

    /** Lines: what was hardly seen on white is hardly seen on black. */
    fun line(rgb: Int): Int = glowing(rgb, 1 - ramp(lightness(rgb), 0.55f, 0.8f), change(rgb, { max(1 - it, 0.16f) }, least = 0.05f))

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

    private fun ramp(v: Float, from: Float, to: Float) = ((v - from) / (to - from)).coerceIn(0f, 1f)

    /**
     * [plain] for greys, and for real colours one that glows: dark red becomes red and not pink, as it would if it were only made lighter.
     * @param share how much of the glow is wanted
     */
    private fun glowing(rgb: Int, share: Float, plain: Int): Int {
        val seen = Seen(rgb)
        val much = ramp(seen.strength, 0.04f, 0.11f) * share
        if (much == 0f) return plain
        // Red and blue are at their best when they are darker than green and yellow.
        val weak = weakest(rgb)
        val pure = each { shift -> ((rgb shr shift and 0xFF) - weak) * 255f / spread(rgb) }
        val light = 0.66f + 0.4f * max(0f, Seen(pure).light - 0.628f)
        val glow = if (seen.light >= light) rgb and 0xFFFFFF else seen.at(light)
        return each { shift -> (plain shr shift and 0xFF).let { it + ((glow shr shift and 0xFF) - it) * much } }
    }

    /** A colour as the eye tells it from others (Oklab): how light it is, and how far from grey towards red and towards yellow. */
    private class Seen(rgb: Int) {
        val light: Float
        private val red: Float
        private val yellow: Float
        init {
            val r = light(rgb shr 16)
            val g = light(rgb shr 8)
            val b = light(rgb)
            val l = cbrt(0.41222147f * r + 0.53633254f * g + 0.05144599f * b)
            val m = cbrt(0.2119035f * r + 0.68069955f * g + 0.10739696f * b)
            val s = cbrt(0.08830246f * r + 0.28171884f * g + 0.6299787f * b)
            light = 0.21045426f * l + 0.7936178f * m - 0.00407205f * s
            red = 1.9779985f * l - 2.4285922f * m + 0.4505937f * s
            yellow = 0.02590404f * l + 0.78277177f * m - 0.80867577f * s
        }

        val strength get() = hypot(red, yellow)

        /** Red, green and blue of the same hue, [k] times as strong. */
        private fun parts(light: Float, k: Float): FloatArray {
            fun cube(v: Float) = v * v * v
            val l = cube(light + (0.39633778f * red + 0.21580376f * yellow) * k)
            val m = cube(light - (0.10556135f * red + 0.06385417f * yellow) * k)
            val s = cube(light - (0.08948418f * red + 1.2914855f * yellow) * k)
            return floatArrayOf(4.0767417f * l - 3.3077116f * m + 0.23096993f * s, -1.268438f * l + 2.6097574f * m - 0.3413194f * s, -0.00419609f * l - 0.7034186f * m + 1.7076147f * s)
        }

        /** The most that [k] of [parts] can be on a screen. */
        private fun most(light: Float): Float {
            var least = 0f
            var most = 0.4f / strength
            repeat(14) {
                val k = (least + most) / 2
                if (parts(light, k).all { it in -0.0005f..1.0005f }) least = k else most = k
            }
            return least
        }

        /** The same hue with another lightness, as near to the strongest colour as before. */
        fun at(light: Float): Int {
            val parts = parts(light, most(light) / max(1f, most(this.light)))
            return each { shift -> parts[2 - shift / 8].coerceIn(0f, 1f).let { if (it <= 0.0031308f) it * 12.92f else 1.055f * it.pow(1 / 2.4f) - 0.055f } * 255 }
        }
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
