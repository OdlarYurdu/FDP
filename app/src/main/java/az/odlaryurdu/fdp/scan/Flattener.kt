package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScanMath
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Takes a page out of its photo and lays it flat: leaning, curled at the spine of a book or crumpled. */
class Flattener(private val models: Models, private val reader: TextReader) {
    /**
     * Where every place of the flat page is in the photo, both as fractions. Works for the photo in any size.
     * @property isBent false when only the direction was wrong from which it was taken
     */
    class Shape(private val cols: Int, private val rows: Int, private val x: FloatArray, private val y: FloatArray, val isBent: Boolean) {
        internal fun at(u: Double, v: Double): Pair<Double, Double> {
            val c = (u * (cols - 1)).toInt().coerceIn(0, cols - 2)
            val r = (v * (rows - 1)).toInt().coerceIn(0, rows - 2)
            val fu = u * (cols - 1) - c
            val fv = v * (rows - 1) - r
            val i = r * cols + c
            fun between(a: FloatArray) = (a[i] * (1 - fu) + a[i + 1] * fu) * (1 - fv) + (a[i + cols] * (1 - fu) + a[i + cols + 1] * fu) * fv
            return between(x) to between(y)
        }

        /** The flat page. */
        fun draw(photo: Pixels, w: Int, h: Int): Pixels {
            val out = IntArray(w * h)
            val gx = FloatArray(cols)
            val gy = FloatArray(cols)
            for (oy in 0 until h) {
                val v = (oy + 0.5f) / h * (rows - 1)
                val r = min(v.toInt(), rows - 2)
                val fv = v - r
                for (c in 0 until cols) {
                    val i = r * cols + c
                    gx[c] = x[i] + (x[i + cols] - x[i]) * fv
                    gy[c] = y[i] + (y[i + cols] - y[i]) * fv
                }
                for (ox in 0 until w) {
                    val u = (ox + 0.5f) / w * (cols - 1)
                    val c = min(u.toInt(), cols - 2)
                    val fu = u - c
                    out[oy * w + ox] = photo.at((gx[c] + (gx[c + 1] - gx[c]) * fu) * photo.w - 0.5f, (gy[c] + (gy[c + 1] - gy[c]) * fu) * photo.h - 0.5f)
                }
            }
            return Pixels(w, h, out)
        }
    }

    /**
     * @param photo about 1000 px are enough
     * @param corners of the sheet as fractions, or null when the page fills the whole photo
     * @param bent whether it may be bent at all; without that only the direction is put right
     * @return null when the page is as flat as it can be already
     */
    fun shape(photo: Pixels, corners: List<PPoint>?, bent: Boolean): Shape? {
        var shape = if (corners != null) sheet(photo, corners, bent) else if (bent) whole(photo, BENT_WHOLE) else null
        if (corners == null && shape == null) return null
        val (w, h) = size(photo.w, photo.h, corners, max(photo.w, photo.h))
        var page = shape?.draw(photo, w, h) ?: photo
        if (shape?.isBent == true) whole(page, LITTLE)?.let { more ->
            // What is nearly flat the model sees better than what is not, so a second look finds the rest.
            shape = shape!!.after(more::at)
            page = shape!!.draw(photo, w, h)
        }
        level(page)?.let { shape = shape!!.after(it) }
        return shape
    }

    /** First to where [then] leads, and from there on as before. */
    private fun Shape.after(then: (Double, Double) -> Pair<Double, Double>): Shape =
        net { u, v -> then(u, v).let { (a, b) -> at(a, b) } }.let { (x, y) -> Shape(FINE, FINE, x, y, isBent) }

    /** Lines of text lie level, and when most of them do not it is the page that leans. Null when there is nothing to do. */
    private fun level(page: Pixels): ((Double, Double) -> Pair<Double, Double>)? {
        val lines = reader.lines(page).filter { it.width > 6 * it.height && abs(it.corners[1].x - it.corners[0].x) > 5 * abs(it.corners[1].y - it.corners[0].y) }
        if (lines.size < 6) return null
        val at = DoubleArray(lines.size) { lines[it].middle.toDouble() / page.h }
        val slope = DoubleArray(lines.size) { lines[it].corners.let { c -> (c[1].y - c[0].y).toDouble() / (c[1].x - c[0].x) } }
        // It may lean more at the top than at the bottom, but a few lines that go their own way must not count.
        var keep = slope.indices.toList()
        var a = 0.0
        var b = 0.0
        repeat(3) {
            val weight = keep.sumOf { lines[it].width.toDouble() }
            val ma = keep.sumOf { at[it] * lines[it].width } / weight
            val ms = keep.sumOf { slope[it] * lines[it].width } / weight
            val spread = keep.sumOf { (at[it] - ma) * (at[it] - ma) * lines[it].width }
            b = if (spread / weight < 0.02) 0.0 else keep.sumOf { (at[it] - ma) * (slope[it] - ms) * lines[it].width } / spread
            a = ms - b * ma
            keep = slope.indices.sortedBy { abs(slope[it] - a - b * at[it]) }.take(max(5, slope.size * 3 / 4))
        }
        if (max(abs(a), abs(a + b)) !in 0.0015..0.06) return null
        val k = page.w.toDouble() / page.h
        return { u, v -> u to v + (a + b * v) * (u - 0.5) * k }
    }

    /** The page without looking for more than its corners. */
    fun rough(photo: Pixels, corners: List<PPoint>): Shape = sheet(photo, corners, bent = false)

    private fun sheet(photo: Pixels, corners: List<PPoint>, bent: Boolean): Shape {
        val sheet = Perspective.toCorners(corners)
        val flat = net { u, v -> sheet.x(u, v) to sheet.y(u, v) }
        val straight = Shape(FINE, FINE, flat.first, flat.second, false)
        if (!bent) return straight
        // With a little of what is around it the model sees best where the page ends.
        val seen = Pixels(W, H, IntArray(W * H) { i ->
            val u = ((i % W) + 0.5) / W * (1 + 2 * AROUND) - AROUND
            val v = ((i / W) + 0.5) / H * (1 + 2 * AROUND) - AROUND
            photo.at((sheet.x(u, v) * photo.w).toFloat() - 0.5f, (sheet.y(u, v) * photo.h).toFloat() - 0.5f)
        })
        val g = grid(seen, AROUND)
        if (bend(g) < BENT_SHEET) return straight
        val n = g.size / 2
        val x = FloatArray(n) { sheet.x(g[it * 2], g[it * 2 + 1]).toFloat() }
        val y = FloatArray(n) { sheet.y(g[it * 2], g[it * 2 + 1]).toFloat() }
        // A corner that is folded far in must not turn the page over.
        if (g.any { it < -0.25 || it > 1.25 }) return straight
        return Shape(COLS, ROWS, x, y, true)
    }

    /** The frame of the photo stays; only what a flat page would not have is taken out. */
    private fun whole(photo: Pixels, least: Double): Shape? {
        val seen = Pixels(W, H, IntArray(W * H) { i ->
            val u = ((i % W) + 0.5f) / W * (1 + 2 * BORDER) - BORDER
            val v = ((i / W) + 0.5f) / H * (1 + 2 * BORDER) - BORDER
            if (u < 0 || v < 0 || u > 1 || v > 1) 0xff3c3c3c.toInt() else photo.at(u * photo.w - 0.5f, v * photo.h - 0.5f)
        })
        val g = grid(seen, BORDER.toDouble())
        if (bend(g) < least) return null
        val flat = Perspective.fit(places, g)
        val back = flat.inverse()
        val n = net { px, py ->
            val u = back.x(px, py).coerceIn(0.0, 1.0)
            val v = back.y(px, py).coerceIn(0.0, 1.0)
            val c = min((u * (COLS - 1)).toInt(), COLS - 2)
            val r = min((v * (ROWS - 1)).toInt(), ROWS - 2)
            val fu = u * (COLS - 1) - c
            val fv = v * (ROWS - 1) - r
            fun off(col: Int, row: Int, k: Int): Double {
                val i = (row * COLS + col) * 2
                return g[i + k] - if (k == 0) flat.x(places[i], places[i + 1]) else flat.y(places[i], places[i + 1])
            }
            fun between(k: Int) = (off(c, r, k) * (1 - fu) + off(c + 1, r, k) * fu) * (1 - fv) + (off(c, r + 1, k) * (1 - fu) + off(c + 1, r + 1, k) * fu) * fv
            px + between(0) to py + between(1)
        }
        return Shape(FINE, FINE, n.first, n.second, true)
    }

    private fun net(place: (Double, Double) -> Pair<Double, Double>): Pair<FloatArray, FloatArray> {
        val x = FloatArray(FINE * FINE)
        val y = FloatArray(FINE * FINE)
        for (i in x.indices) place((i % FINE) / (FINE - 1.0), (i / FINE) / (FINE - 1.0)).let { (a, b) ->
            x[i] = a.toFloat()
            y[i] = b.toFloat()
        }
        return x to y
    }

    /** Where every point of an even net over the flat page lies on the sheet (x, y, x, y, …), whose own corners are 0 and 1. */
    private fun grid(seen: Pixels, around: Double): DoubleArray {
        val a = models.run("flatten", seen.planes(), 1, 3, H, W).data
        val n = COLS * ROWS
        check(a.size == 2 * n)
        return DoubleArray(2 * n) { (a[if (it % 2 == 0) it / 2 else n + it / 2] + 1.0) / 2 * (1 + 2 * around) - around }
    }

    /** How far the points of a net are from those of a flat sheet, in hundredths of its width, but for the worst few. */
    private fun bend(g: DoubleArray): Double {
        val flat = Perspective.fit(places, g)
        val off = DoubleArray(g.size / 2) { hypot(flat.x(places[it * 2], places[it * 2 + 1]) - g[it * 2], (flat.y(places[it * 2], places[it * 2 + 1]) - g[it * 2 + 1]) * 1.414) }
        off.sort()
        return off[off.size * 95 / 100] * 100
    }

    companion object {
        private const val W = 488
        private const val H = 712
        private const val COLS = 31
        private const val ROWS = 45
        /** Points of a net fine enough for perspective. */
        private const val FINE = 65
        private const val AROUND = 0.06
        private const val BORDER = 0.08f
        /** Flat sheets have up to 0.45, visibly bent ones 1.5 and more. */
        private const val BENT_SHEET = 0.7
        /** Without edges one can be less certain. */
        private const val BENT_WHOLE = 0.9
        private const val LITTLE = 0.3
        private val places = DoubleArray(COLS * ROWS * 2) { val i = it / 2; if (it % 2 == 0) (i % COLS) / (COLS - 1.0) else (i / COLS) / (ROWS - 1.0) }

        /** How large the sheet with these [corners] (fractions) of a photo is when it lies flat, at most [side] px long. */
        fun size(w: Int, h: Int, corners: List<PPoint>?, side: Int): Pair<Int, Int> {
            if (corners == null) return min(1f, side.toFloat() / max(w, h)).let { (w * it).roundToInt().coerceAtLeast(1) to (h * it).roundToInt().coerceAtLeast(1) }
            val p = corners.map { PPoint(it.x * w, it.y * h) }
            fun side(a: Int, b: Int) = hypot(p[a].x - p[b].x, p[a].y - p[b].y)
            var sw = max(side(0, 1), side(3, 2)).coerceAtLeast(16f)
            var sh = max(side(0, 3), side(1, 2)).coerceAtLeast(16f)
            // Nearly all paper is A4 or alike; what is almost that is that.
            val aspect = ScanMath.aspect(p, w, h).let { a -> listOf(1 / sqrt(2f), sqrt(2f)).firstOrNull { a / it in 0.955f..1.045f } ?: a }
            if (sw / sh < aspect) sw = sh * aspect else sh = sw / aspect
            val k = min(1f, side / max(sw, sh))
            return (sw * k).roundToInt().coerceAtLeast(16) to (sh * k).roundToInt().coerceAtLeast(16)
        }
    }
}
