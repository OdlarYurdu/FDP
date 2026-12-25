package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScanMath
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Why a photo would better be taken again. */
enum class Flaw {
    /** There is no sheet of paper in it. */
    NO_PAGE,
    /** It was shaken or out of focus. */
    BLURRED,
    DARK,
    /** A part of the sheet is outside. */
    CUT,
    /** Taken from the side, the far end of the page has few pixels. */
    SLANTED,
    /** The page is only a small part of the picture. */
    FAR;

    companion object {
        /**
         * The worst flaw of a photo, or null when it is good.
         * @param corners of the sheet as fractions, or null when none was found
         * @param isDocument whether there is something written on paper in it
         */
        fun of(photo: Pixels, corners: List<PPoint>?, isDocument: Boolean, blurred: Boolean): Flaw? = when {
            corners == null && !isDocument -> NO_PAGE
            blurred -> BLURRED
            brightness(photo, corners) < DARKEST -> DARK
            corners == null -> CUT.takeUnless { ScanMath.PaperMap.of(photo).reachesAllEdges }
            corners.any { it.x <= 0f || it.x >= 1f || it.y <= 0f || it.y >= 1f } -> CUT
            slant(photo, corners) > SLANT -> SLANTED
            area(corners) < SMALLEST -> FAR
            else -> null
        }

        /** How light the paper is, from 0 to 255. */
        fun brightness(p: Pixels, corners: List<PPoint>?): Int {
            val q = corners ?: listOf(PPoint(0f, 0f), PPoint(1f, 0f), PPoint(1f, 1f), PPoint(0f, 1f))
            val n = 40
            val seen = IntArray(n * n) { i ->
                val u = (i % n + 0.5f) / n
                val v = (i / n + 0.5f) / n
                fun mix(of: (PPoint) -> Float) = (of(q[0]) * (1 - u) + of(q[1]) * u) * (1 - v) + (of(q[3]) * (1 - u) + of(q[2]) * u) * v
                ScanMath.luma(p.data[(mix { it.y } * p.h).toInt().coerceIn(0, p.h - 1) * p.w + (mix { it.x } * p.w).toInt().coerceIn(0, p.w - 1)])
            }
            seen.sort()
            return seen[n * n * 9 / 10]
        }

        /** Share of the picture that the sheet takes. */
        fun area(q: List<PPoint>) = q.indices.sumOf { i -> (q[i].x * q[(i + 1) % 4].y - q[(i + 1) % 4].x * q[i].y).toDouble() }.toFloat() / 2

        /** How many times longer the near edge of the sheet is than the far one. */
        private fun slant(p: Pixels, q: List<PPoint>): Float {
            val sides = q.indices.map { i -> hypot((q[i].x - q[(i + 1) % 4].x) * p.w, (q[i].y - q[(i + 1) % 4].y) * p.h) }
            fun ratio(a: Float, b: Float) = max(a, b) / max(1f, min(a, b))
            return max(ratio(sides[0], sides[2]), ratio(sides[1], sides[3]))
        }

        const val DARKEST = 78
        const val SMALLEST = 0.2f
        private const val SLANT = 1.7f
    }
}
