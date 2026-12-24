package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScanMath
import kotlin.math.hypot

/** Finds the sheet of paper in a photo, also a bent one or white on white. */
class PaperFinder(private val models: Models) {
    /** @property sure from 0 to 1 */
    class Sheet(val corners: List<PPoint>, val sure: Float)

    private class Corner(val at: PPoint?, val sure: Float)

    /**
     * Corners as fractions of the picture, from the top left clockwise; null without a clear sheet.
     * @param picture any size, about 1000 px is enough
     */
    fun find(picture: Pixels): List<PPoint>? {
        val byLines = ScanMath.findPaper(picture.shrunk(320))
        val sheet = quick(picture) ?: beyond(picture) ?: return byLines
        // Straight edges tell the place more exactly. But only the model knows which edges are the right ones.
        val same = byLines != null && byLines.zip(sheet.corners).all { (a, b) -> hypot(a.x - b.x, a.y - b.y) < 0.03f }
        return if (same) byLines else sheet.corners
    }

    /** Fast enough for the picture of a running camera, and nearly as exact. */
    fun quick(picture: Pixels): Sheet? {
        val found = corners(picture)
        val sure = found.minOf { it.sure }
        val q = found.map { it.at ?: return null }
        return Sheet(q, sure).takeIf { sure >= SURE && isSheet(q) }
    }

    /** One corner may lie outside the photo or under a hand. The other three tell where it is. */
    private fun beyond(picture: Pixels): Sheet? {
        val found = corners(picture)
        val missing = found.indices.filter { found[it].sure < SURE }.singleOrNull() ?: return null
        if (found.indices.any { it != missing && (found[it].sure < SURER || found[it].at == null) }) return null
        fun p(i: Int) = checkNotNull(found[(missing + i) % 4].at)
        val guess = PPoint(p(1).x + p(3).x - p(2).x, p(1).y + p(3).y - p(2).y)
        // Seen with more around it, the model often finds the corner after all.
        val wide = Pixels(picture.w * 5 / 4, picture.h * 5 / 4, IntArray((picture.w * 5 / 4) * (picture.h * 5 / 4)) { 0xff3c3c3c.toInt() })
        val dx = (wide.w - picture.w) / 2
        val dy = (wide.h - picture.h) / 2
        for (y in 0 until picture.h) System.arraycopy(picture.data, y * picture.w, wide.data, (y + dy) * wide.w + dx, picture.w)
        val again = corners(wide)[missing]
        val seen = again.at?.takeIf { again.sure > 0.3f }?.let { PPoint((it.x * wide.w - dx) / picture.w, (it.y * wide.h - dy) / picture.h) }
        val corner = if (seen != null && hypot(seen.x - guess.x, seen.y - guess.y) < 0.2f) seen else guess
        if (corner.x !in -0.15f..1.15f || corner.y !in -0.15f..1.15f) return null
        val q = found.indices.map { if (it == missing) PPoint(corner.x.coerceIn(0f, 1f), corner.y.coerceIn(0f, 1f)) else checkNotNull(found[it].at) }
        return Sheet(q, 0.5f).takeIf { isSheet(q) }
    }

    private fun corners(picture: Pixels): List<Corner> {
        val map = models.run("corners", picture.resized(SIDE, SIDE).planes(), 1, 3, SIDE, SIDE)
        val n = map.shape[3]
        return List(4) { peak(map.data, it * n * n, n) }
    }

    /** The middle of the largest spot of a heat map. */
    private fun peak(map: FloatArray, from: Int, n: Int): Corner {
        var best = 0f
        for (i in from until from + n * n) best = maxOf(best, map[i])
        if (best < SPOT) return Corner(null, best)
        val done = BooleanArray(n * n)
        val stack = IntArray(n * n)
        var largest = 0
        var at: PPoint? = null
        for (start in 0 until n * n) {
            if (done[start] || map[from + start] <= SPOT) continue
            var top = 0
            var size = 0
            var sum = 0f
            var x = 0f
            var y = 0f
            stack[top++] = start
            done[start] = true
            while (top > 0) {
                val i = stack[--top]
                val v = map[from + i]
                size++
                sum += v
                x += v * (i % n)
                y += v * (i / n)
                for (dy in -1..1) for (dx in -1..1) {
                    val xx = i % n + dx
                    val yy = i / n + dy
                    if (xx !in 0 until n || yy !in 0 until n) continue
                    val j = yy * n + xx
                    if (!done[j] && map[from + j] > SPOT) {
                        done[j] = true
                        stack[top++] = j
                    }
                }
            }
            if (size > largest) {
                largest = size
                at = PPoint(x / sum / (n - 1), y / sum / (n - 1))
            }
        }
        return Corner(at, best)
    }

    private fun isSheet(q: List<PPoint>): Boolean {
        val area = q.indices.sumOf { i -> (q[i].x * q[(i + 1) % 4].y - q[(i + 1) % 4].x * q[i].y).toDouble() } / 2
        return area > 0.08 && ScanMath.isUsable(q)
    }

    private companion object {
        const val SIDE = 256
        const val SPOT = 0.25f
        /** Pages that fill the whole picture get at most 0.7 for some corner, sheets on a desk at least 0.85. */
        const val SURE = 0.78f
        const val SURER = 0.85f
    }
}
