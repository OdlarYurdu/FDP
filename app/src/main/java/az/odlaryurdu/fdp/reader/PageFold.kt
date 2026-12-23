package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A sheet of a book on its way over. Its corner has been pulled across, and the sheet is folded along
 * the line half way between where the corner was and where it is now.
 *
 * @param sheet the flat sheet, from the spine to its free edge
 * @param freeRight the free edge is on the right, as in books read from left to right
 * @param turned 0 while the sheet still lies flat, 1 when it has been turned over completely
 * @param pull which corner leads: 1 the lower one, -1 the upper one, 0 the whole edge evenly
 */
class PageFold(sheet: PRect, freeRight: Boolean, val turned: Float, pull: Float) {
    /** A point on the fold. */
    val at: PPoint
    /** Points from the fold to the part that is turned over. Length 1. */
    val nx: Float
    val ny: Float

    init {
        val outward = if (freeRight) 1f else -1f
        val edge = if (freeRight) sheet.x1 else sheet.x0
        val corner = if (pull >= 0) sheet.y1 else sheet.y0
        // The corner stays within reach of the spine all the way, so the sheet never seems to tear off.
        val dx = outward * 2 * sheet.width * turned.coerceAtLeast(1e-4f)
        val dy = pull.coerceIn(-1f, 1f) * TILT * 4 * sheet.width * turned.coerceAtLeast(1e-4f) * (1 - turned)
        val d = hypot(dx, dy)
        at = PPoint(edge - dx / 2, corner - dy / 2)
        nx = dx / d
        ny = dy / d
    }

    /** Distance from the fold: positive on the part that is turned over. */
    fun side(p: PPoint) = (p.x - at.x) * nx + (p.y - at.y) * ny

    /** Where a point of the flat sheet is now that the sheet is folded over it. */
    fun over(p: PPoint): PPoint = side(p).let { PPoint(p.x - 2 * it * nx, p.y - 2 * it * ny) }

    /** The part of a convex area on one side of the fold. */
    fun cut(area: List<PPoint>, turnedSide: Boolean): List<PPoint> {
        val result = ArrayList<PPoint>(area.size + 1)
        for (i in area.indices) {
            val a = area[i]
            val b = area[(i + 1) % area.size]
            val da = if (turnedSide) side(a) else -side(a)
            val db = if (turnedSide) side(b) else -side(b)
            if (da >= 0) result += a
            if (da > 0 && db < 0 || da < 0 && db > 0) result += (da / (da - db)).let { PPoint(a.x + (b.x - a.x) * it, a.y + (b.y - a.y) * it) }
        }
        return result
    }

    /** How much of the bend is to be seen: none when the sheet lies flat on the other side. */
    val bend get() = minOf(1f, abs(1 - turned) * 4)

    private companion object {
        /** Slant of the fold at the start when a corner is pulled. */
        const val TILT = 0.36f
    }
}
