package az.odlaryurdu.fdp.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import kotlin.math.pow

/** Colours for reading. The document itself never changes. */
enum class ColorMode {
    NORMAL,

    /** Holds blue light back, by as much as the user likes. */
    COMFORT,

    /** Black paper and white letters. Pictures stay as they are, so pages are drawn for this mode and need no filter. */
    OLED,

    /** Everything that is printed turns black. */
    HIGH_CONTRAST;

    val isDark get() = this == OLED

    /** @param comfort the share of the blue light that is held back, from 0 to 1 */
    fun paper(comfort: Float): Color = when (this) {
        OLED -> Color.Black
        COMFORT -> warmth(comfort)
        else -> Color.White
    }

    fun filter(comfort: Float): ColorFilter? = matrix(comfort)?.let(ColorFilter::colorMatrix)

    internal fun matrix(comfort: Float): ColorMatrix? = when (this) {
        NORMAL, OLED -> null
        COMFORT -> warmth(comfort).let { row(it.red, 0f, 0f, 0f, 0f, it.green, 0f, 0f, 0f, 0f, it.blue, 0f) }
        HIGH_CONTRAST -> {
            // Up to BLACK all is black, from WHITE on all is paper: the soft edges of letters get dark too, which makes thin lines bolder.
            val k = 1 / (WHITE - BLACK)
            val shift = -255f * BLACK * k
            row(k * R, k * G, k * B, shift, k * R, k * G, k * B, shift, k * R, k * G, k * B, shift)
        }
    }

    companion object {
        private const val R = 0.2126f
        private const val G = 0.7152f
        private const val B = 0.0722f
        private const val BLACK = 0.68f
        private const val WHITE = 0.93f

        const val COMFORT_DEFAULT = 0.25f
        val COMFORT_RANGE = 0.1f..1f

        /**
         * White light with less blue. [comfort] is a share of the light itself, and screens do not show numbers as light
         * in equal steps: half of the light is still 73% of the number. Some green goes with the blue, as in the light of
         * a lamp, or the page would be plainly yellow. The warmest light is a little dimmer too.
         */
        fun warmth(comfort: Float): Color {
            val c = comfort.coerceIn(0f, 1f)
            val bright = 1f - 0.15f * c * c
            val blue = (1f - c).pow(1 / 2.2f)
            return Color(bright, bright * (1f - 0.4f * (1f - blue)), bright * blue)
        }

        /** What modes of earlier versions have become. */
        val FORMER = mapOf("PAPER" to COMFORT, "SEPIA" to COMFORT, "NIGHT" to OLED, "BLACK" to OLED, "INVERT" to OLED)

        private fun row(vararg v: Float) = ColorMatrix(
            floatArrayOf(v[0], v[1], v[2], 0f, v[3], v[4], v[5], v[6], 0f, v[7], v[8], v[9], v[10], 0f, v[11], 0f, 0f, 0f, 1f, 0f),
        )
    }
}
