package az.odlaryurdu.fdp.table

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** From values to places between 0 and 1. */
internal class Scale(val least: Double, val most: Double, val step: Double, val small: Double, val log: Double?, private val reversed: Boolean) {
    fun at(v: Double): Float {
        val part = if (log != null) (ln(v.coerceAtLeast(Double.MIN_VALUE)) - ln(least)) / (ln(most) - ln(least)) else (v - least) / (most - least)
        return (if (reversed) 1 - part else part).toFloat()
    }

    /** Where bars begin. */
    val zero get() = if (log != null) least else 0.0.coerceIn(least, most)

    val marks: List<Double> by lazy { marks(step) }
    val smallMarks: List<Double> by lazy { marks(small) }

    private fun marks(step: Double): List<Double> {
        val all = ArrayList<Double>()
        if (log != null) {
            var v = least
            while (v <= most * 1.0000001 && all.size < 100) { all += v; v *= log }
            return all
        }
        val n = ((most - least) / step + 1e-6).toInt().coerceIn(0, 1000)
        // Counted, not added up, or the last ones would be a little off.
        for (i in 0..n) all += (least + i * step).let { if (abs(it) < step * 1e-9) 0.0 else it }
        return all
    }

    companion object {
        /**
         * Limits and steps as Excel finds them.
         * @param room how many steps there is place for
         */
        fun of(r: Chart.Ruler?, low: Double, high: Double, room: Int, percent: Boolean = false, bars: Boolean = false): Scale {
            var min = low
            var max = high
            if (min > max) { min = 0.0; max = 1.0 }
            val reversed = r?.reversed == true
            if (r?.log != null) {
                val positive = min.takeIf { it > 0 } ?: 1.0
                val a = r.least?.takeIf { it > 0 } ?: r.log.pow(floor(ln(positive) / ln(r.log) + 1e-9)).coerceAtMost(1.0)
                val b = r.most?.takeIf { it > a } ?: r.log.pow(ceil(ln(max.coerceAtLeast(positive)) / ln(r.log) - 1e-9)).coerceAtLeast(a * r.log)
                return Scale(a, b, 1.0, 1.0, r.log, reversed)
            }
            if (percent) {
                val by = r?.step?.takeIf { it > 0 } ?: unit(max.coerceIn(0.0, 1.0) - min.coerceIn(-1.0, 0.0), room)
                val a = r?.least ?: if (min < -1e-9) (floor(min / by + 1e-9) * by).coerceAtLeast(-1.0) else 0.0
                val b = r?.most ?: if (max > 1e-9) (ceil(max / by - 1e-9) * by).coerceAtMost(1.0) else 0.0
                return Scale(a, if (b > a) b else a + 1, r?.step?.takeIf { fits(it, b - a) } ?: unit((b - a), room), r?.smallStep?.takeIf { fits(it, b - a) } ?: (unit(b - a, room) / 5), null, reversed)
            }
            if (min == max) if (min == 0.0) max = 1.0 else if (min > 0) min = 0.0 else max = 0.0
            // Values that lie near each other are shown from near them on, unless bars would tell a lie then.
            val near = { a: Double, b: Double -> abs(b) > 0 && (abs(b) - abs(a)) / abs(b) <= 1 / 6.0 }
            val from = r?.least ?: if (min >= 0) { if (near(min, max) && !bars) min - (max - min) / 2 else 0.0 } else min - (max.coerceAtLeast(0.0) - min) * 0.05
            val to = r?.most ?: if (max <= 0) { if (near(max, min) && !bars) max + (max - min) / 2 else 0.0 } else max + (max - from.coerceAtMost(max)) * 0.05
            val length = (to - from).let { if (it > 0 && it.isFinite()) it else 1.0 }
            val step = r?.step?.takeIf { fits(it, length) } ?: unit(length, room)
            val a = r?.least ?: (floor(from / step + 1e-9) * step)
            var b = r?.most ?: (ceil(to / step - 1e-9) * step)
            if (r?.least != null && r.most == null) b = a + ceil((to - a) / step - 1e-9).coerceAtLeast(1.0) * step
            if (b <= a) b = a + step
            return Scale(a, b, step, r?.smallStep?.takeIf { fits(it, b - a) } ?: (step / 5), null, reversed)
        }

        private fun fits(step: Double, length: Double) = step > 0 && length / step <= 500

        /** 1, 2 or 5 with zeros. */
        fun unit(length: Double, room: Int): Double {
            val rough = length / room.coerceIn(1, 20)
            val ten = 10.0.pow(floor(ln(rough) / ln(10.0) + 1e-12))
            val n = rough / ten
            return (if (n <= 1.0000001) 1.0 else if (n <= 2.0000001) 2.0 else if (n <= 5.0000001) 5.0 else 10.0) * ten
        }
    }
}

/** Lines through points, as they are asked for in charts. */
internal class Fit(val at: (Double) -> Double, val text: String, val share: Double) {
    companion object {
        fun of(t: Chart.Trend, x: List<Double>, y: List<Double>): Fit? {
            fun n(v: Double) = NumberFormats(java.util.Locale.ROOT).show(v, if (abs(v) >= 1e5 || v != 0.0 && abs(v) < 1e-4) "0.00E+00" else "0.####").text.trimEnd('.')
            fun sign(v: Double) = if (v < 0) " - ${n(-v)}" else " + ${n(v)}"
            fun share(f: (Double) -> Double, ys: List<Double> = y, xs: List<Double> = x): Double {
                val mean = ys.average()
                val all = ys.sumOf { (it - mean) * (it - mean) }
                return if (all == 0.0) 1.0 else 1 - xs.indices.sumOf { i -> (ys[i] - f(xs[i])).let { it * it } } / all
            }
            if (x.size < 2) return null
            return when (t.kind) {
                "linear" -> line(x, y, t.start)?.let { (a, b) -> { v: Double -> a * v + b }.let { f -> Fit(f, "y = ${n(a)}x" + if (b == 0.0) "" else sign(b), share(f)) } }
                "log" -> if (x.any { it <= 0 }) null else line(x.map(::ln), y, null)?.let { (a, b) -> { v: Double -> a * ln(v) + b }.let { f -> Fit(f, "y = ${n(a)}ln(x)" + sign(b), share(f)) } }
                "exp" -> if (y.any { it <= 0 }) null else line(x, y.map(::ln), t.start?.takeIf { it > 0 }?.let(::ln))?.let { (a, b) -> Fit({ kotlin.math.exp(a * it + b) }, "y = ${n(kotlin.math.exp(b))}e^${n(a)}x", share({ a * it + b }, y.map(::ln))) }
                "power" -> if (y.any { it <= 0 } || x.any { it <= 0 }) null else line(x.map(::ln), y.map(::ln), null)?.let { (a, b) -> Fit({ kotlin.math.exp(b) * it.pow(a) }, "y = ${n(kotlin.math.exp(b))}x^${n(a)}", share({ a * it + b }, y.map(::ln), x.map(::ln))) }
                "poly" -> poly(x, y, t.order.coerceAtMost(x.size - 1))?.let { c ->
                    val f = { v: Double -> c.foldRight(0.0) { a, sum -> sum * v + a } }
                    val words = c.indices.reversed().joinToString("") { i -> val sup = if (i > 1) "x" + "⁰¹²³⁴⁵⁶"[i] else if (i == 1) "x" else ""; if (i == c.size - 1) n(c[i]) + sup else sign(c[i]) + sup }
                    Fit(f, "y = $words", share(f))
                }
                else -> null
            }
        }

        private fun line(x: List<Double>, y: List<Double>, start: Double?): Pair<Double, Double>? {
            if (start != null) return x.sumOf { it * it }.let { s -> if (s == 0.0) null else x.indices.sumOf { x[it] * (y[it] - start) } / s to start }
            val mx = x.average()
            val my = y.average()
            val s = x.sumOf { (it - mx) * (it - mx) }
            if (s == 0.0) return null
            val a = x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / s
            return a to my - a * mx
        }

        /** By normal equations of numbers that are brought near zero first. */
        private fun poly(x: List<Double>, y: List<Double>, order: Int): List<Double>? {
            val n = order + 1
            val mid = x.average()
            val wide = x.maxOf { abs(it - mid) }.takeIf { it > 0 } ?: return null
            val u = x.map { (it - mid) / wide }
            val m = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) u.sumOf { it.pow(r + c) } else u.indices.sumOf { u[it].pow(r) * y[it] } } }
            for (i in 0 until n) {
                val p = (i until n).maxBy { abs(m[it][i]) }
                if (abs(m[p][i]) < 1e-12) return null
                m[i] = m[p].also { m[p] = m[i] }
                for (r in 0 until n) if (r != i) (m[r][i] / m[i][i]).let { f -> for (c in i..n) m[r][c] -= f * m[i][c] }
            }
            // Back from the numbers near zero to the real ones.
            val out = DoubleArray(n)
            for (k in 0 until n) {
                val a = m[k][n] / m[k][k] / wide.pow(k)
                var binomial = 1.0
                for (j in 0..k) { out[k - j] += a * binomial * (-mid).pow(j); binomial = binomial * (k - j) / (j + 1) }
            }
            return out.toList()
        }
    }
}

internal fun Float.whole() = roundToInt().toFloat()
