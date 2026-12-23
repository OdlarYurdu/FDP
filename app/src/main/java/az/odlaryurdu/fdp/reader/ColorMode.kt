package az.odlaryurdu.fdp.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix

/** Accessibility colours, applied while drawing: the document itself never changes. */
enum class ColorMode(val paper: Color) {
    NORMAL(Color.White),
    PAPER(Color(0xFFF7EEDC)),
    SEPIA(Color(0xFFE9D8B4)),
    GREEN(Color(0xFFD3E8CF)),

    /** Dark background; hues stay recognisable, so charts and links keep their meaning. */
    NIGHT(Color(0xFF16181C)),
    /** The same on true black, for OLED screens. */
    BLACK(Color.Black),
    INVERT(Color.Black),
    GRAYSCALE(Color.White),
    HIGH_CONTRAST(Color.White);

    val isDark get() = this == NIGHT || this == BLACK || this == INVERT

    val filter: ColorFilter? by lazy {
        when (this) {
            NORMAL -> null
            PAPER, SEPIA, GREEN -> ColorFilter.colorMatrix(tint(paper))
            INVERT -> ColorFilter.colorMatrix(row(-1f, 0f, 0f, 255f, 0f, -1f, 0f, 255f, 0f, 0f, -1f, 255f))
            NIGHT, BLACK -> ColorFilter.colorMatrix(night(paper, Color(0xFFE3E3E6)))
            GRAYSCALE -> ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
            HIGH_CONTRAST -> {
                val k = 2.6f
                val shift = 255f * (0.5f - k * 0.62f)
                ColorFilter.colorMatrix(row(k * R, k * G, k * B, shift, k * R, k * G, k * B, shift, k * R, k * G, k * B, shift))
            }
        }
    }

    private companion object {
        const val R = 0.2126f
        const val G = 0.7152f
        const val B = 0.0722f

        fun row(vararg v: Float) = ColorMatrix(
            floatArrayOf(v[0], v[1], v[2], 0f, v[3], v[4], v[5], v[6], 0f, v[7], v[8], v[9], v[10], 0f, v[11], 0f, 0f, 0f, 1f, 0f),
        )

        fun tint(c: Color) = row(c.red, 0f, 0f, 0f, 0f, c.green, 0f, 0f, 0f, 0f, c.blue, 0f)

        /** Mirrors the brightness (new = colour + 1 - 2 * brightness), then fits it between [dark] and [light]. */
        fun night(dark: Color, light: Color): ColorMatrix {
            val d = floatArrayOf(dark.red, dark.green, dark.blue)
            val l = floatArrayOf(light.red, light.green, light.blue)
            val w = floatArrayOf(R, G, B)
            val m = FloatArray(12)
            for (i in 0..2) {
                val span = l[i] - d[i]
                for (j in 0..2) m[i * 4 + j] = span * ((if (i == j) 1f else 0f) - 2 * w[j])
                m[i * 4 + 3] = 255f * (d[i] + span)
            }
            return row(*m)
        }
    }
}
