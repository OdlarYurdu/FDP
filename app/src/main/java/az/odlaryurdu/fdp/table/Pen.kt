package az.odlaryurdu.fdp.table

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** What charts and shapes are drawn with, on the screen as well as on a page. */
interface Pen {
    /** @param box what a fill of several colours goes over, or null for the line itself */
    fun draw(route: Route, fill: Ground?, line: Stroke?, box: FloatArray? = null)

    /** Writes from [x] on the line [y], turned around that place to the left. */
    fun write(text: String, x: Float, y: Float, letters: Letters, turn: Float = 0f)
    fun width(text: String, letters: Letters): Float
    /** A picture as a file, as wide and high as the place. Returns whether it could be read.
     *  @param alpha 1 when nothing shines through it */
    fun picture(bytes: ByteArray, left: Float, top: Float, right: Float, bottom: Float, alpha: Float = 1f): Boolean

    /** Draws [what] with its corner at [x] and [y], turned to the right around the middle of [w] × [h]. */
    fun at(x: Float, y: Float, w: Float, h: Float, turn: Float = 0f, flipX: Boolean = false, flipY: Boolean = false, what: () -> Unit)
    fun within(left: Float, top: Float, right: Float, bottom: Float, what: () -> Unit)
    /** Draws [what] only inside of [route]. */
    fun through(route: Route, what: () -> Unit)

    /** How high letters rise above their line, and how deep they go. */
    fun rise(l: Letters) = l.size * PX * 0.92f
    fun depth(l: Letters) = l.size * PX * 0.25f
    fun line(l: Letters) = l.size * PX * 1.22f

    companion object {
        const val PX = 4f / 3
    }
}

/**
 * A line that a pen follows.
 * @property holes whether a part inside of another one is a hole, whichever way around it goes
 */
class Route(val holes: Boolean = false) {
    /** M, L, C and Z as in [Outline.Step]. */
    val kinds = StringBuilder()
    var points = FloatArray(16)
        private set
    var size = 0
        private set
    private var x = 0f
    private var y = 0f

    private fun add(vararg p: Float) {
        if (size + p.size > points.size) points = points.copyOf(points.size * 2)
        // What is far outside is still outside when it is a little nearer, and nothing computes with it any more.
        for (v in p) points[size++] = if (v.isNaN()) 0f else v.coerceIn(-1e5f, 1e5f)
        x = p[p.size - 2]
        y = p[p.size - 1]
    }

    fun move(x: Float, y: Float) = apply { kinds.append('M'); add(x, y) }
    fun line(x: Float, y: Float) = apply { kinds.append(if (kinds.isEmpty()) 'M' else 'L'); add(x, y) }
    fun curve(a: Float, b: Float, c: Float, d: Float, x: Float, y: Float) = apply { kinds.append('C'); add(a, b, c, d, x, y) }
    fun close() = apply { kinds.append('Z') }

    fun rect(l: Float, t: Float, r: Float, b: Float) = move(l, t).line(r, t).line(r, b).line(l, b).close()

    fun rounded(l: Float, t: Float, r: Float, b: Float, by: Float): Route {
        val q = by.coerceIn(0f, minOf(abs(r - l), abs(b - t)) / 2)
        val k = q * 0.4477f
        return move(l + q, t).line(r - q, t).curve(r - k, t, r, t + k, r, t + q).line(r, b - q).curve(r, b - k, r - k, b, r - q, b)
            .line(l + q, b).curve(l + k, b, l, b - k, l, b - q).line(l, t + q).curve(l, t + k, l + k, t, l + q, t).close()
    }

    /** Along an ellipse from one angle to another, in degrees to the right from going rightwards. A line leads to the beginning unless [begins]. */
    fun arc(cx: Float, cy: Float, rx: Float, ry: Float, from: Float, sweep: Float, begins: Boolean = false): Route {
        fun rad(d: Float) = d * PI.toFloat() / 180
        val n = ceil(abs(sweep) / 45f).toInt().coerceIn(1, 32)
        val step = rad(sweep) / n
        val k = 4f / 3 * tan(step / 4)
        var a = rad(from)
        val sx = cx + rx * cos(a)
        val sy = cy + ry * sin(a)
        if (begins) move(sx, sy) else line(sx, sy)
        repeat(n) {
            val b = a + step
            curve(cx + rx * (cos(a) - k * sin(a)), cy + ry * (sin(a) + k * cos(a)), cx + rx * (cos(b) + k * sin(b)), cy + ry * (sin(b) - k * cos(b)), cx + rx * cos(b), cy + ry * sin(b))
            a = b
        }
        return this
    }

    fun ellipse(l: Float, t: Float, r: Float, b: Float) = arc((l + r) / 2, (t + b) / 2, (r - l) / 2, (b - t) / 2, 0f, 360f, true).close()

    /** Left, top, right and bottom of all points. */
    fun bounds(): FloatArray {
        val b = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (i in 0 until size step 2) {
            b[0] = minOf(b[0], points[i]); b[2] = maxOf(b[2], points[i])
            b[1] = minOf(b[1], points[i + 1]); b[3] = maxOf(b[3], points[i + 1])
        }
        return if (size == 0) FloatArray(4) else b
    }

    /** Goes through all steps. */
    inline fun each(what: (kind: Char, p: FloatArray, at: Int) -> Unit) {
        var i = 0
        for (k in kinds) {
            what(k, points, i)
            i += when (k) { 'C' -> 6; 'Z' -> 0; else -> 2 }
        }
    }

    companion object {
        /** A curve through all [points] that does not swing out far. */
        fun smooth(route: Route, points: List<Pair<Float, Float>>) {
            for (i in 0 until points.size - 1) {
                val (x0, y0) = points[(i - 1).coerceAtLeast(0)]
                val (x1, y1) = points[i]
                val (x2, y2) = points[i + 1]
                val (x3, y3) = points[(i + 2).coerceAtMost(points.size - 1)]
                route.curve(x1 + (x2 - x0) / 6, y1 + (y2 - y0) / 6, x2 - (x3 - x1) / 6, y2 - (y3 - y1) / 6, x2, y2)
            }
        }
    }
}
