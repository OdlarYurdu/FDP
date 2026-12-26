package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** All geometry in the engine is in page space: points (1/72 inch), origin top-left, y grows down. */
data class PPoint(val x: Float, val y: Float) {
    operator fun plus(o: PPoint) = PPoint(x + o.x, y + o.y)
    operator fun minus(o: PPoint) = PPoint(x - o.x, y - o.y)
    fun distanceTo(o: PPoint) = hypot(x - o.x, y - o.y)
    fun toFitz() = Point(x, y)
}

data class PRect(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val width get() = x1 - x0
    val height get() = y1 - y0
    val centerX get() = (x0 + x1) / 2
    val centerY get() = (y0 + y1) / 2
    val isEmpty get() = width <= 0f || height <= 0f

    fun contains(p: PPoint) = p.x in x0..x1 && p.y in y0..y1
    fun inset(d: Float) = PRect(x0 + d, y0 + d, x1 - d, y1 - d)
    fun offset(dx: Float, dy: Float) = PRect(x0 + dx, y0 + dy, x1 + dx, y1 + dy)
    fun union(o: PRect) = PRect(min(x0, o.x0), min(y0, o.y0), max(x1, o.x1), max(y1, o.y1))
    fun intersects(o: PRect) = x0 < o.x1 && o.x0 < x1 && y0 < o.y1 && o.y0 < y1

    /** The part that lies in [o]. */
    fun within(o: PRect) = PRect(max(x0, o.x0), max(y0, o.y0), min(x1, o.x1), min(y1, o.y1))

    /** Moves the rectangle so that it stays inside [bounds] where it fits. */
    fun coerceInside(bounds: PRect): PRect {
        val dx = when {
            x0 < bounds.x0 -> bounds.x0 - x0
            x1 > bounds.x1 -> max(bounds.x1 - x1, bounds.x0 - x0)
            else -> 0f
        }
        val dy = when {
            y0 < bounds.y0 -> bounds.y0 - y0
            y1 > bounds.y1 -> max(bounds.y1 - y1, bounds.y0 - y0)
            else -> 0f
        }
        return offset(dx, dy)
    }

    fun toFitz() = Rect(x0, y0, x1, y1)

    companion object {
        fun of(a: PPoint, b: PPoint) = PRect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))

        fun bounding(points: Iterable<PPoint>): PRect = PRect(
            points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y },
        )
    }
}

data class PQuad(val ul: PPoint, val ur: PPoint, val ll: PPoint, val lr: PPoint) {
    val bounds get() = PRect(
        min(min(ul.x, ur.x), min(ll.x, lr.x)), min(min(ul.y, ur.y), min(ll.y, lr.y)),
        max(max(ul.x, ur.x), max(ll.x, lr.x)), max(max(ul.y, ur.y), max(ll.y, lr.y)),
    )
}

fun Rect.toPRect() = PRect(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
fun Point.toPPoint() = PPoint(x, y)
fun Quad.toPQuad() = PQuad(PPoint(ul_x, ul_y), PPoint(ur_x, ur_y), PPoint(ll_x, ll_y), PPoint(lr_x, lr_y))

/** Affine transform with PDF conventions: `[x y 1] * M`, so `a.then(b)` applies [a] first. */
data class Affine(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    fun then(o: Affine) = Affine(
        a * o.a + b * o.c, a * o.b + b * o.d,
        c * o.a + d * o.c, c * o.b + d * o.d,
        e * o.a + f * o.c + o.e, e * o.b + f * o.d + o.f,
    )

    fun apply(p: PPoint) = PPoint(p.x * a + p.y * c + e, p.x * b + p.y * d + f)

    fun inverted(): Affine {
        val det = a * d - b * c
        require(abs(det) > 1e-9f) { "Singular matrix" }
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        return Affine(ia, ib, ic, id, -(e * ia + f * ic), -(e * ib + f * id))
    }

    companion object {
        fun from(m: Matrix) = Affine(m.a, m.b, m.c, m.d, m.e, m.f)
    }
}
