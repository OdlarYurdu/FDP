package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Pixels in rows, 0xAARRGGBB. */
class Pixels(val w: Int, val h: Int, val data: IntArray)

/** The arithmetic of scanning, free of Android so that it can be tested on its own. */
object ScanMath {
    fun luma(c: Int) = ((c shr 16 and 0xFF) * 54 + (c shr 8 and 0xFF) * 183 + (c and 0xFF) * 19) shr 8
    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    // ---- Finding the sheet --------------------------------------------------------------------

    /** A straight edge: points with x * nx + y * ny = d. The normal points to the brighter side. */
    private class Line(val nx: Float, val ny: Float, val d: Float, val real: Boolean = true) {
        fun meet(o: Line): PPoint? {
            val det = nx * o.ny - o.nx * ny
            if (abs(det) < 0.2f) return null
            return PPoint((d * o.ny - o.d * ny) / det, (nx * o.d - o.nx * d) / det)
        }
    }

    /** How fast the brightness changes, in proportion to itself: a shadow does not hide an edge. */
    private class Slopes(p: Pixels) {
        val w = p.w
        val h = p.h
        val x = FloatArray(w * h)
        val y = FloatArray(w * h)
        /** Brightness without noise. */
        val light = FloatArray(w * h)

        init {
            val v = FloatArray(w * h) { ln(luma(p.data[it]) + 12f) }
            for (yy in 1 until h - 1) for (xx in 1 until w - 1) {
                val i = yy * w + xx
                x[i] = (v[i + 1 - w] + 2 * v[i + 1] + v[i + 1 + w] - v[i - 1 - w] - 2 * v[i - 1] - v[i - 1 + w]) / 8
                light[i] = (-1..1).sumOf { d -> luma(p.data[i + d - w]) + luma(p.data[i + d]) + luma(p.data[i + d + w]) } / 9f
                y[i] = (v[i + w - 1] + 2 * v[i + w] + v[i + w + 1] - v[i - w - 1] - 2 * v[i - w] - v[i - w + 1]) / 8
            }
        }

        /** A letter has an edge as well, but behind it the paper goes on. Behind the end of the sheet it does not. */
        fun isEnd(px: Float, py: Float, nx: Float, ny: Float): Boolean {
            fun brightest(from: Int, to: Int): Float {
                var m = 0f
                for (d in from..to) {
                    val xx = (px + nx * d + 0.5f).toInt()
                    val yy = (py + ny * d + 0.5f).toInt()
                    if (xx in 0 until w && yy in 0 until h) m = max(m, light[yy * w + xx])
                }
                return m
            }
            return brightest(-16, -3) < brightest(2, 9) * 0.96f
        }

        /** Steepest rise along the normal of [l] near a point, and how far from the point it is. */
        fun rise(l: Line, px: Float, py: Float, reach: Int): Pair<Float, Float> {
            var best = 0f
            var at = 0f
            for (k in -reach * 2..reach * 2) {
                val xx = (px + l.nx * k / 2 + 0.5f).toInt()
                val yy = (py + l.ny * k / 2 + 0.5f).toInt()
                if (xx !in 0 until w || yy !in 0 until h) continue
                val r = x[yy * w + xx] * l.nx + y[yy * w + xx] * l.ny
                if (r > best) {
                    best = r
                    at = k / 2f
                }
            }
            return best to at
        }
    }

    /**
     * Corners of a sheet of paper (top left, top right, bottom right, bottom left) as fractions, or
     * null unless it is beyond doubt: a picture cut in the wrong place is worse than one not cut.
     * Meant for a small version of the photo, about 320 px.
     */
    fun findPaper(p: Pixels): List<PPoint>? {
        val w = p.w
        val h = p.h
        val slopes = Slopes(p)
        val sides = lines(slopes)
        val map = PaperMap.of(p)

        class Candidate(val lines: List<Line>, val q: List<PPoint>, val score: Float)

        /** Judges four sides by how much of them is really there, [reach] px to either side; null when that is too little. */
        fun judge(l: List<Line>, q: List<PPoint>, reach: Int): Candidate? {
            var total = 0f
            var weakest = 1f
            var faintest = STRONG
            for (k in 0..3) {
                var share = 0.8f
                if (l[k].real) support(slopes, l[k], q[k], q[(k + 1) % 4], reach).let { (edge, strength) ->
                    share = edge
                    faintest = min(faintest, strength)
                }
                total += share / 4
                weakest = min(weakest, share)
            }
            if (weakest < 0.72f || total < 0.82f) return null
            return Candidate(l, q, sqrt(area(q) / (w * h)) * total * total * total * faintest)
        }

        /** The same sides laid exactly along the edges. Wrong ones do not fit any better for it. */
        fun exact(c: Candidate): Candidate? {
            val l = c.lines.mapIndexed { k, l -> if (l.real) refine(slopes, l, c.q[k], c.q[(k + 1) % 4]) else l }
            val q = listOf(l[3].meet(l[0]) ?: return null, l[0].meet(l[1]) ?: return null, l[1].meet(l[2]) ?: return null, l[2].meet(l[3]) ?: return null)
            if (!isSheetShaped(q, min(w, h) * 0.2f)) return null
            val c2 = judge(l, q, 1) ?: return null
            var fit = 1f
            for (k in 0..3) if (l[k].real) fit *= cornerFit(slopes, l[k], q[k], q[(k + 1) % 4]) * cornerFit(slopes, l[k], q[(k + 1) % 4], q[k])
            return Candidate(l, q, c2.score * fit)
        }

        val found = ArrayList<Candidate>()
        for (top in sides[0]) for (right in sides[1]) for (bottom in sides[2]) for (left in sides[3]) {
            val l = listOf(top, right, bottom, left)
            // One side may lie outside the photo.
            if (l.count { !it.real } > 1) continue
            val q = listOf(left.meet(top) ?: continue, top.meet(right) ?: continue, right.meet(bottom) ?: continue, bottom.meet(left) ?: continue)
            if (q.any { it.x < -0.04f * w || it.y < -0.04f * h || it.x > 1.04f * w || it.y > 1.04f * h }) continue
            if (!isSheetShaped(q, min(w, h) * 0.2f)) continue
            val area = area(q) / (w * h)
            val cx = q.sumOf { it.x.toDouble() }.toFloat() / 4
            val cy = q.sumOf { it.y.toDouble() }.toFloat() / 4
            // All sides must be brighter towards the middle.
            if (l.any { cx * it.nx + cy * it.ny < it.d }) continue
            if (area < 0.12f) continue
            judge(l, q, 4)?.let { found += it }
        }
        // Four real sides are better evidence than three and the end of the photo.
        fun pick(whole: Boolean) = found.filter { c -> c.lines.all { it.real } == whole }.sortedByDescending { it.score }.take(60)
            .mapNotNull(::exact).sortedByDescending { it.score }
            .firstOrNull { c -> paperShare(map, c.q, w, h) >= 0.45f && c.lines.indices.all {
                val a = c.q[it]
                val b = c.q[(it + 1) % 4]
                if (c.lines[it].real) endsAt(slopes, c.lines[it], a, b) else reachesBorder(map, c.lines[it], a, b)
            } }
        val best = pick(whole = true) ?: pick(whole = false) ?: return null
        // A hair inside the edge, so that no strip of the desk is left around the page.
        val l = best.lines.map { if (it.real) Line(it.nx, it.ny, it.d + 1.2f) else it }
        val inner = List(4) { i -> l[(i + 3) % 4].meet(l[i]) ?: best.q[i] }
        return inner.map { PPoint(((it.x + 0.5f) / w).coerceIn(0f, 1f), ((it.y + 0.5f) / h).coerceIn(0f, 1f)) }
    }

    private const val EDGE = 0.035f
    /** Beyond this an edge is as clear as it can be. */
    private const val STRONG = 0.2f
    private const val ANGLES = 360

    /** The strongest straight edges that could be the top, right, bottom and left side of a sheet. */
    private fun lines(s: Slopes): List<List<Line>> {
        val far = hypot(s.w.toFloat(), s.h.toFloat())
        val bins = (far + 2).toInt()
        val votes = Array(ANGLES) { FloatArray(bins + 1) }
        val cos = FloatArray(ANGLES) { cos(it * 2 * PI / ANGLES).toFloat() }
        val sin = FloatArray(ANGLES) { sin(it * 2 * PI / ANGLES).toFloat() }
        // Distances reach from -far to far; two px share a bin.
        fun bin(d: Float) = ((d + far) / 2 + 0.5f).toInt().coerceIn(0, bins)
        for (y in 1 until s.h - 1) for (x in 1 until s.w - 1) {
            val i = y * s.w + x
            val m = hypot(s.x[i], s.y[i])
            if (m < EDGE || !s.isEnd(x.toFloat(), y.toFloat(), s.x[i] / m, s.y[i] / m)) continue
            val a = (atan2(s.y[i], s.x[i]) * ANGLES / (2 * PI)).roundToInt()
            val weight = min(m, 0.15f)
            for (da in -8..8) {
                val k = (a + da + ANGLES) % ANGLES
                votes[k][bin(x * cos[k] + y * sin[k])] += weight
            }
        }
        // Inside is brighter, so the normals of the four sides point down, left, up and right.
        val quarter = ANGLES / 4
        return listOf(quarter, 2 * quarter, 3 * quarter, 0).mapIndexed { side, middle ->
            val picked = ArrayList<Line>()
            val taken = ArrayList<Pair<Int, Int>>()
            val ranked = ArrayList<Triple<Float, Int, Int>>()
            for (da in -quarter * 2 / 5..quarter * 2 / 5) {
                val k = (middle + da + ANGLES) % ANGLES
                for (b in 0..bins) if (votes[k][b] > 1.2f) ranked += Triple(votes[k][b], da, b)
            }
            ranked.sortByDescending { it.first }
            for ((_, da, b) in ranked) {
                if (picked.size == 8) break
                if (taken.any { abs(it.first - da) <= 6 && abs(it.second - b) <= 4 }) continue
                taken += da to b
                val k = (middle + da + ANGLES) % ANGLES
                picked += Line(cos[k], sin[k], b * 2 - far)
            }
            picked += when (side) {
                0 -> Line(0f, 1f, 0f, false)
                1 -> Line(-1f, 0f, -(s.w - 1f), false)
                2 -> Line(0f, -1f, -(s.h - 1f), false)
                else -> Line(1f, 0f, 0f, false)
            }
            picked
        }
    }

    /** Share of the way from [a] to [b] along which there really is an edge, and how strong it is there. */
    private fun support(s: Slopes, l: Line, a: PPoint, b: PPoint, reach: Int): Pair<Float, Float> {
        var hits = 0
        var sum = 0f
        for (k in 1..24) {
            val t = k / 25f
            val rise = s.rise(l, a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, reach).first
            if (rise < EDGE) continue
            hits++
            sum += rise
        }
        return hits / 24f to if (hits == 0) 0f else sum / hits
    }

    /**
     * Sides of a sheet reach their corners and stop there. The edge of a shadow or of the desk runs on.
     * 1 when the side ends well at [a], less when it does not.
     */
    private fun cornerFit(s: Slopes, l: Line, a: PPoint, b: PPoint): Float {
        val length = hypot(b.x - a.x, b.y - a.y)
        val dx = (b.x - a.x) / length
        val dy = (b.y - a.y) / length
        fun there(steps: IntRange): Float {
            val inside = steps.map { a.x + dx * it to a.y + dy * it }.filter { (x, y) -> x > 2 && y > 2 && x < s.w - 3 && y < s.h - 3 }
            return if (inside.size < 5) -1f else inside.count { (x, y) -> s.rise(l, x, y, 1).first >= EDGE } / inside.size.toFloat()
        }
        val beyond = there(-14..-5)
        val before = there(4..13)
        return (if (beyond > 0.7f) 0.8f else 1f) * (if (before in 0f..0.5f) 0.8f else 1f)
    }

    /** Whether the sheet ends along a side: see [Slopes.isEnd]. */
    private fun endsAt(s: Slopes, l: Line, a: PPoint, b: PPoint) =
        (1..24).count { k -> s.isEnd(a.x + (b.x - a.x) * k / 25, a.y + (b.y - a.y) * k / 25, l.nx, l.ny) } >= 17

    /** Whether there is paper right up to a border of the photo, so that the sheet may well go on outside. */
    private fun reachesBorder(map: PaperMap, l: Line, a: PPoint, b: PPoint) = (1..24).count { k ->
        val x = a.x + (b.x - a.x) * k / 25 + l.nx * 3
        val y = a.y + (b.y - a.y) * k / 25 + l.ny * 3
        map.isPaper[(y.toInt() / map.cell).coerceIn(0, map.gh - 1) * map.gw + (x.toInt() / map.cell).coerceIn(0, map.gw - 1)]
    } >= 15

    /** The points on the straight line that most of them share: others belong to a shadow or to the desk. */
    private fun aligned(points: List<PPoint>): List<PPoint> {
        var best = points
        var least = Float.MAX_VALUE
        for (i in points.indices) for (j in i + 10 until points.size) {
            val a = points[i]
            val b = points[j]
            val length = hypot(b.x - a.x, b.y - a.y)
            if (length < 1f) continue
            fun off(p: PPoint) = abs((b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)) / length
            var sum = 0f
            for (p in points) sum += min(off(p), 1.5f)
            if (sum < least) {
                least = sum
                best = points.filter { off(it) < 1.5f }
            }
        }
        return best
    }

    /** Lays the line through the steepest points nearby. */
    private fun refine(s: Slopes, l: Line, a: PPoint, b: PPoint): Line {
        val points = ArrayList<PPoint>()
        for (k in 2..38) {
            val x = a.x + (b.x - a.x) * k / 40
            val y = a.y + (b.y - a.y) * k / 40
            val (rise, at) = s.rise(l, x, y, 4)
            if (rise >= EDGE) points += PPoint(x + l.nx * at, y + l.ny * at)
        }
        var line = l
        repeat(3) { round ->
            val near = if (round == 0) aligned(points) else points.filter { abs(it.x * line.nx + it.y * line.ny - line.d) < 1.5f }
            if (near.size < 10) return line
            val mx = near.sumOf { it.x.toDouble() } / near.size
            val my = near.sumOf { it.y.toDouble() } / near.size
            val sxx = near.sumOf { (it.x - mx) * (it.x - mx) }
            val syy = near.sumOf { (it.y - my) * (it.y - my) }
            val sxy = near.sumOf { (it.x - mx) * (it.y - my) }
            val angle = 0.5 * atan2(2 * sxy, sxx - syy) + PI / 2
            var nx = cos(angle).toFloat()
            var ny = sin(angle).toFloat()
            if (nx * l.nx + ny * l.ny < 0) {
                nx = -nx
                ny = -ny
            }
            if (nx * l.nx + ny * l.ny < 0.98f) return line
            line = Line(nx, ny, (mx * nx + my * ny).toFloat())
        }
        return line
    }

    private fun area(q: List<PPoint>) = q.indices.sumOf { i -> (q[i].x * q[(i + 1) % 4].y - q[(i + 1) % 4].x * q[i].y).toDouble() }.toFloat() / 2

    private fun paperShare(m: PaperMap, q: List<PPoint>, w: Int, h: Int): Float {
        var all = 0
        var paper = 0
        for (gy in 0 until m.gh) for (gx in 0 until m.gw) {
            if (distanceInside(q, min((gx + 0.5f) * m.cell, w - 1f), min((gy + 0.5f) * m.cell, h - 1f)) < 0) continue
            all++
            if (m.isPaper[gy * m.gw + gx]) paper++
        }
        return if (all == 0) 0f else paper / all.toFloat()
    }

    private fun isSheetShaped(q: List<PPoint>, minSide: Float): Boolean = q.indices.all { i ->
        val a = q[(i + 3) % 4]
        val b = q[i]
        val c = q[(i + 1) % 4]
        val ux = a.x - b.x
        val uy = a.y - b.y
        val vx = c.x - b.x
        val vy = c.y - b.y
        val lu = hypot(ux, uy)
        val lv = hypot(vx, vy)
        if (lu < minSide || lv < minSide) return@all false
        val angle = Math.toDegrees(acos(((ux * vx + uy * vy) / (lu * lv)).coerceIn(-1f, 1f)).toDouble())
        angle in 55.0..125.0
    }

    /** Whether [q] can be straightened at all: no corner may be dragged past its neighbours. */
    fun isUsable(q: List<PPoint>) = q.indices.all { i ->
        val a = q[(i + 3) % 4]
        val b = q[i]
        val c = q[(i + 1) % 4]
        (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x) > 0.002f
    }

    /** Distance to the nearest side; negative outside. The corners run clockwise on the screen. */
    private fun distanceInside(q: List<PPoint>, x: Float, y: Float): Float {
        var d = Float.MAX_VALUE
        for (k in 0..3) {
            val a = q[k]
            val b = q[(k + 1) % 4]
            d = min(d, ((b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)) / hypot(b.x - a.x, b.y - a.y))
        }
        return d
    }

    // ---- Proportions --------------------------------------------------------------------------

    /**
     * Width divided by height of the real sheet whose corners [q] (px) were photographed from an
     * angle, assuming that the middle of the photo is where the camera pointed.
     * After Zhang and He, "Whiteboard scanning and image enhancement".
     */
    fun aspect(q: List<PPoint>, width: Int, height: Int): Float {
        fun side(a: Int, b: Int) = hypot(q[a].x - q[b].x, q[a].y - q[b].y)
        val plain = (side(0, 1) + side(3, 2)) / (side(0, 3) + side(1, 2))
        fun v(i: Int) = doubleArrayOf(q[i].x - width / 2.0, q[i].y - height / 2.0, 1.0)
        fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        val m1 = v(0)
        val m2 = v(1)
        val m3 = v(3)
        val m4 = v(2)
        val k2 = dot(cross(m1, m4), m3) / dot(cross(m2, m4), m3)
        val k3 = dot(cross(m1, m4), m2) / dot(cross(m3, m4), m2)
        val n2 = DoubleArray(3) { k2 * m2[it] - m1[it] }
        val n3 = DoubleArray(3) { k3 * m3[it] - m1[it] }
        val f2 = -(n2[0] * n3[0] + n2[1] * n3[1]) / (n2[2] * n3[2])
        val f = sqrt(f2) / max(width, height)
        // Looked at from straight above there is nothing to correct, and the focal length is unknown.
        if (f.isNaN() || f !in 0.4..4.0) return plain
        val r = sqrt(((n2[0] * n2[0] + n2[1] * n2[1]) / f2 + n2[2] * n2[2]) / ((n3[0] * n3[0] + n3[1] * n3[1]) / f2 + n3[2] * n3[2])).toFloat()
        return if (r.isNaN() || r / plain !in 0.6f..1.7f) plain else r
    }

    // ---- Cleaning up --------------------------------------------------------------------------

    /** How bright the paper is all over the picture: on a coarse grid, read with linear interpolation. */
    /**
     * Photographs and drawings on a scanned page, as fractions of it: areas that are neither paper nor text.
     * A narrow strip is the shadow at the edge of the sheet and none of them.
     */
    fun photos(page: Pixels): List<PRect> {
        val map = PaperMap.of(page)
        val done = BooleanArray(map.isPaper.size)
        val found = ArrayList<PRect>()
        for (start in done.indices) {
            if (done[start] || map.isPaper[start]) continue
            val area = ArrayDeque(listOf(start))
            done[start] = true
            var x0 = map.gw
            var y0 = map.gh
            var x1 = 0
            var y1 = 0
            var cells = 0
            while (area.isNotEmpty()) {
                val at = area.removeFirst()
                val x = at % map.gw
                val y = at / map.gw
                cells++
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    val next = ny * map.gw + nx
                    if (nx in 0 until map.gw && ny in 0 until map.gh && !done[next] && !map.isPaper[next]) {
                        done[next] = true
                        area += next
                    }
                }
            }
            val w = x1 - x0 + 1
            val h = y1 - y0 + 1
            if (min(w, h) < 4 || w * h < done.size * 0.012f || cells < w * h * 0.45f || w * h > done.size * 0.9f) continue
            found += PRect(x0 * map.cell / page.w.toFloat(), y0 * map.cell / page.h.toFloat(), min(1f, (x1 + 1) * map.cell / page.w.toFloat()), min(1f, (y1 + 1) * map.cell / page.h.toFloat()))
        }
        return found
    }

    class PaperMap private constructor(
        val cell: Int, val gw: Int, val gh: Int,
        /** Cells that show plain or printed paper and not, say, a photograph. */
        val isPaper: BooleanArray,
        private val light: FloatArray, val cast: FloatArray,
        /** Share of the paper cells that have ink on them. */
        val written: Float,
    ) {
        private val weight = FloatArray(isPaper.size) { if (isPaper[it]) 1f else 0f }
        val share get() = isPaper.count { it } / isPaper.size.toFloat()

        /** Whether there is nothing but paper along all four edges, so that the picture is a part of a page. */
        val reachesAllEdges get() = listOf(
            (0 until gw).map { it }, (0 until gw).map { (gh - 1) * gw + it }, (0 until gh).map { it * gw }, (0 until gh).map { it * gw + gw - 1 },
        ).all { edge -> edge.count { isPaper[it] } >= edge.size * 0.9f }

        private fun read(v: FloatArray, x: Int, y: Int): Float {
            val gx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, gw - 1f)
            val gy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, gh - 1f)
            val x0 = gx.toInt()
            val y0 = gy.toInt()
            val x1 = min(x0 + 1, gw - 1)
            val y1 = min(y0 + 1, gh - 1)
            val fx = gx - x0
            val fy = gy - y0
            return (v[y0 * gw + x0] * (1 - fx) + v[y0 * gw + x1] * fx) * (1 - fy) + (v[y1 * gw + x0] * (1 - fx) + v[y1 * gw + x1] * fx) * fy
        }

        companion object {
            fun of(p: Pixels): PaperMap {
                val cell = (max(p.w, p.h) / 56).coerceAtLeast(4)
                val gw = (p.w + cell - 1) / cell
                val gh = (p.h + cell - 1) / cell
                val n = gw * gh
                val bright = FloatArray(n)
                val flat = BooleanArray(n)
                val ink = BooleanArray(n)
                val rgb = Array(3) { FloatArray(n) }
                val hist = IntArray(256)
                val step = if (cell >= 12) 2 else 1
                for (gy in 0 until gh) for (gx in 0 until gw) {
                    val g = gy * gw + gx
                    hist.fill(0)
                    var count = 0
                    val xs = gx * cell until min((gx + 1) * cell, p.w) step step
                    val ys = gy * cell until min((gy + 1) * cell, p.h) step step
                    for (y in ys) for (x in xs) {
                        hist[luma(p.data[y * p.w + x])]++
                        count++
                    }
                    fun percentile(share: Float): Int {
                        var left = (count * share).toInt()
                        var v = 255
                        while (v > 0 && left >= hist[v]) left -= hist[v--]
                        return v
                    }
                    val top = percentile(0.15f)
                    bright[g] = top.toFloat()
                    // Most of a cell of text is still paper; in a photograph brightness is spread out.
                    flat[g] = percentile(0.55f) >= top * 0.78f
                    ink[g] = percentile(0.97f) < top * 0.68f
                    val sums = LongArray(3)
                    var used = 0
                    for (y in ys) for (x in xs) {
                        val c = p.data[y * p.w + x]
                        if (luma(c) < top * 0.92f) continue
                        sums[0] += (c shr 16 and 0xFF).toLong()
                        sums[1] += (c shr 8 and 0xFF).toLong()
                        sums[2] += (c and 0xFF).toLong()
                        used++
                    }
                    for (k in 0..2) rgb[k][g] = if (used == 0) 1f else sums[k] / used.toFloat() / max(1f, bright[g])
                }
                // The colour of the light: what most of the bright, flat cells have in common.
                val ranked = (0 until n).filter { flat[it] }.sortedByDescending { bright[it] }
                val typical = ranked.take(max(1, ranked.size * 6 / 10))
                fun median(k: Int) = typical.map { rgb[k][it] }.sorted().let { if (it.isEmpty()) 1f else it[it.size / 2] }
                val cast = floatArrayOf(median(0), median(1), median(2))
                val vivid = cast.max() - cast.min() > 0.5f

                fun candidate(i: Int) = flat[i] && !vivid && bright[i] >= 45f && (0..2).all { k -> abs(rgb[k][i] - cast[k]) < 0.16f }

                // Light fades gradually, but the edge of a picture is sudden: paper grows from its brightest cell.
                val paper = BooleanArray(n)
                val queue = IntArray(n)
                /** Marks everything that [seed] leads to and returns how many cells of [queue] that is. */
                fun grow(seed: Int, marks: BooleanArray): Int {
                    marks[seed] = true
                    queue[0] = seed
                    var from = 0
                    var to = 1
                    while (from < to) {
                        val i = queue[from++]
                        val x = i % gw
                        val y = i / gw
                        // One cell further, too, so that lines and thick letters do not cut the page apart.
                        for (reach in 1..2) for (dy in -1..1) for (dx in -1..1) {
                            val xx = x + dx * reach
                            val yy = y + dy * reach
                            if (xx !in 0 until gw || yy !in 0 until gh) continue
                            val j = yy * gw + xx
                            if (marks[j] || !candidate(j) || bright[j] < bright[i] * (if (reach == 1) 0.84f else 0.76f)) continue
                            marks[j] = true
                            queue[to++] = j
                        }
                    }
                    return to
                }
                for (seed in ranked.take(ranked.size / 20 + 1)) if (!paper[seed] && candidate(seed)) grow(seed, paper)
                // A hard shadow, such as that of the phone, cuts the page in two. The dark part is large and
                // reaches the edge of the photo, unlike a grey picture on the page.
                val tried = paper.copyOf()
                for (seed in ranked) {
                    if (tried[seed] || !candidate(seed)) continue
                    val size = grow(seed, tried)
                    val part = queue.copyOf(size)
                    val atEdge = part.any { it % gw == 0 || it % gw == gw - 1 || it < gw || it >= n - gw }
                    val touches = part.count { i ->
                        val x = i % gw
                        val y = i / gw
                        // Even a dark shadow leaves nearly half of the light.
                        fun lit(j: Int) = paper[j] && bright[i] >= bright[j] * 0.42f
                        (-2..2).any { d -> x + d in 0 until gw && lit(y * gw + x + d) || y + d in 0 until gh && lit((y + d) * gw + x) }
                    }
                    if (size >= n * (if (atEdge) 0.03f else 0.1f) && touches >= max(4, size / 20)) part.forEach { paper[it] = true }
                }
                val light = spread(bright, paper, gw, gh)
                val written = paper.indices.count { paper[it] && ink[it] } / max(1, paper.count { it }).toFloat()
                return PaperMap(cell, gw, gh, paper, light, cast, written)
            }

            /** Smooths the light on the paper and carries it on across everything else. */
            private fun spread(bright: FloatArray, paper: BooleanArray, gw: Int, gh: Int): FloatArray {
                val known = bright.indices.filter { paper[it] }
                if (known.isEmpty()) return FloatArray(bright.size) { 255f }
                val mean = known.sumOf { bright[it].toDouble() }.toFloat() / known.size
                var v = FloatArray(bright.size) { if (paper[it]) bright[it] else mean }
                repeat(160) { round ->
                    val next = v.copyOf()
                    for (y in 0 until gh) for (x in 0 until gw) {
                        val i = y * gw + x
                        if (paper[i] && round < 158) continue
                        var sum = 0f
                        var n = 0
                        if (x > 0) { sum += v[i - 1]; n++ }
                        if (x < gw - 1) { sum += v[i + 1]; n++ }
                        if (y > 0) { sum += v[i - gw]; n++ }
                        if (y < gh - 1) { sum += v[i + gw]; n++ }
                        if (n > 0) next[i] = if (paper[i]) (v[i] * 2 + sum / n) / 3 else sum / n
                    }
                    v = next
                }
                return v
            }
        }
    }

    /**
     * Whether most of the picture is paper with something written on it, so that cleaning helps instead
     * of spoiling a photograph. A white wall has no writing. Wants about 1000 px to see it.
     */
    fun looksLikeDocument(p: Pixels): Boolean {
        val map = PaperMap.of(p)
        return map.share >= 0.5f && map.written >= 0.12f
    }
}
