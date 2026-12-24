package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Pixels
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The picture in another size. Every pixel of it counts, however much smaller it becomes. */
fun Pixels.resized(toW: Int, toH: Int): Pixels {
    if (toW == w && toH == h) return this
    val out = IntArray(toW * toH)
    val row = FloatArray(toW * 3)
    val line = FloatArray(toW * 3)
    val across = Shares(w, toW)
    val down = Shares(h, toH)
    var ready = -1
    fun shrinkRow(y: Int) {
        if (ready == y) return
        ready = y
        val at = y * w
        for (x in 0 until toW) {
            var r = 0f
            var g = 0f
            var b = 0f
            for (k in across.from[x]..across.to[x]) {
                val c = data[at + k]
                val f = across.share(x, k)
                r += (c shr 16 and 0xff) * f
                g += (c shr 8 and 0xff) * f
                b += (c and 0xff) * f
            }
            line[x * 3] = r
            line[x * 3 + 1] = g
            line[x * 3 + 2] = b
        }
    }
    for (y in 0 until toH) {
        row.fill(0f)
        for (k in down.from[y]..down.to[y]) {
            shrinkRow(k)
            val f = down.share(y, k)
            if (f != 0f) for (i in row.indices) row[i] += line[i] * f
        }
        for (x in 0 until toW) out[y * toW + x] = rgb(row[x * 3], row[x * 3 + 1], row[x * 3 + 2])
    }
    return Pixels(toW, toH, out)
}

/** The longer side at most [side] px. */
fun Pixels.shrunk(side: Int): Pixels {
    val k = side.toFloat() / max(w, h)
    return if (k >= 1f) this else resized((w * k).roundToInt().coerceAtLeast(1), (h * k).roundToInt().coerceAtLeast(1))
}

/** How much of every old pixel goes into a new one along one side. */
private class Shares(old: Int, private val new: Int) {
    private val scale = old.toFloat() / new
    private val shrinks = scale > 1f
    val from = IntArray(new) { (if (shrinks) it * scale else centre(it).coerceIn(0f, old - 1f)).toInt().coerceAtMost(old - 1) }
    val to = IntArray(new) { if (shrinks) min(old - 1, ((it + 1) * scale - 0.0001f).toInt()) else min(old - 1, from[it] + 1) }
    private val last = old - 1f
    private fun centre(i: Int) = (i + 0.5f) * scale - 0.5f

    fun share(i: Int, k: Int): Float = if (shrinks) (min(k + 1f, (i + 1) * scale) - max(k.toFloat(), i * scale)).coerceAtLeast(0f) / scale
    else {
        val t = centre(i).coerceIn(0f, last) - from[i]
        if (to[i] == from[i]) 1f else if (k == from[i]) 1f - t else t
    }
}

fun rgb(r: Float, g: Float, b: Float) =
    (0xff shl 24) or ((r + 0.5f).toInt().coerceIn(0, 255) shl 16) or ((g + 0.5f).toInt().coerceIn(0, 255) shl 8) or (b + 0.5f).toInt().coerceIn(0, 255)

/** The colour at a place between pixels; places outside have the colour of the nearest border. */
fun Pixels.at(x: Float, y: Float): Int {
    val px = x.coerceIn(0f, w - 1f)
    val py = y.coerceIn(0f, h - 1f)
    val x0 = px.toInt()
    val y0 = py.toInt()
    val x1 = min(x0 + 1, w - 1)
    val y1 = min(y0 + 1, h - 1)
    val fx = ((px - x0) * 256).toInt()
    val fy = ((py - y0) * 256).toInt()
    val a = data[y0 * w + x0]
    val b = data[y0 * w + x1]
    val c = data[y1 * w + x0]
    val d = data[y1 * w + x1]
    fun mix(s: Int): Int {
        val top = (a shr s and 0xff) * (256 - fx) + (b shr s and 0xff) * fx
        val low = (c shr s and 0xff) * (256 - fx) + (d shr s and 0xff) * fx
        return (top * (256 - fy) + low * fy + 32768) shr 16
    }
    return (0xff shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
}

/** Blue, green, red planes from 0 to 1, as most of the models want it. */
fun Pixels.planes(): FloatArray {
    val n = w * h
    val out = FloatArray(n * 3)
    for (i in 0 until n) {
        val c = data[i]
        out[i] = (c and 0xff) / 255f
        out[n + i] = (c shr 8 and 0xff) / 255f
        out[2 * n + i] = (c shr 16 and 0xff) / 255f
    }
    return out
}

/** Takes flat things to how they look from another side. */
class Perspective private constructor(private val m: DoubleArray) {
    fun x(u: Double, v: Double) = (m[0] * u + m[1] * v + m[2]) / (m[6] * u + m[7] * v + m[8])
    fun y(u: Double, v: Double) = (m[3] * u + m[4] * v + m[5]) / (m[6] * u + m[7] * v + m[8])

    fun inverse(): Perspective {
        val (a, b, c) = m
        val (d, e, f) = m.drop(3)
        val (g, h, i) = m.drop(6)
        return Perspective(doubleArrayOf(e * i - f * h, c * h - b * i, b * f - c * e, f * g - d * i, a * i - c * g, c * d - a * f, d * h - e * g, b * g - a * h, a * e - b * d))
    }

    companion object {
        /** From the corners of a square with sides of one to [corners], both from the top left clockwise. */
        fun toCorners(corners: List<PPoint>) = fit(doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0), DoubleArray(8) { corners[it / 2].run { if (it % 2 == 0) x else y }.toDouble() })

        /** The one that takes [from] as closely as possible [to] (x, y, x, y, …). */
        fun fit(from: DoubleArray, to: DoubleArray): Perspective {
            val a = Array(8) { DoubleArray(9) }
            for (k in from.indices step 2) {
                val (u, v) = from[k] to from[k + 1]
                val (x, y) = to[k] to to[k + 1]
                val rows = arrayOf(doubleArrayOf(u, v, 1.0, 0.0, 0.0, 0.0, -u * x, -v * x, x), doubleArrayOf(0.0, 0.0, 0.0, u, v, 1.0, -u * y, -v * y, y))
                for (r in rows) for (i in 0..7) for (j in 0..8) a[i][j] += r[i] * r[j]
            }
            for (i in 0..7) {
                val p = (i..7).maxBy { abs(a[it][i]) }
                a[i] = a[p].also { a[p] = a[i] }
                for (r in 0..7) if (r != i && a[i][i] != 0.0) {
                    val f = a[r][i] / a[i][i]
                    for (c in i..8) a[r][c] -= f * a[i][c]
                }
            }
            return Perspective(DoubleArray(9) { if (it == 8) 1.0 else if (a[it][it] == 0.0) 0.0 else a[it][8] / a[it][it] })
        }
    }
}
