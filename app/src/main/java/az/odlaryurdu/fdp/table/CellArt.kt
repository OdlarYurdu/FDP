package az.odlaryurdu.fdp.table

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Signs beside values and charts as small as a cell. */
object CellArt {
    private const val GREEN = 0xFF3FA45B.toInt()
    private const val YELLOW = 0xFFF2B300.toInt()
    private const val RED = 0xFFE0483E.toInt()
    private const val PINK = 0xFFF4A6A0.toInt()
    private const val GREY = 0xFF8C8C8C.toInt()
    private const val DARK = 0xFF404040.toInt()
    private const val PALE = 0xFFD0D0D0.toInt()
    private const val BLUE = 0xFF4A86C8.toInt()
    private val LIGHTS = intArrayOf(RED, YELLOW, GREEN)

    /** Draws a sign into a square with sides of [s]. */
    fun sign(pen: Pen, m: Mark, s: Float) {
        val count = m.set.firstOrNull()?.digitToIntOrNull() ?: return
        val step = m.step.coerceIn(0, count - 1)
        fun fill(r: Route, c: Int, line: Stroke? = null) = pen.draw(r, Ground(c), line)
        fun disc(c: Int, by: Float = 0.42f) = fill(Route().ellipse(s * (0.5f - by), s * (0.5f - by), s * (0.5f + by), s * (0.5f + by)), c)
        fun lines(c: Int, wide: Float, vararg p: Float) = pen.draw(Route().also { r -> for (i in p.indices step 2) r.line(p[i] * s, p[i + 1] * s) }, null, Stroke(c, wide * s))
        val name = m.set.drop(1)
        when {
            name.startsWith("Arrows") -> {
                val turn = when (count) { 3 -> intArrayOf(180, 90, 0); 4 -> intArrayOf(180, 135, 45, 0); else -> intArrayOf(180, 135, 90, 45, 0) }[step] * PI.toFloat() / 180
                val colour = if (name.endsWith("Gray")) GREY else if (step == 0) RED else if (step == count - 1) GREEN else YELLOW
                val r = Route()
                for ((x, y) in listOf(0f to -0.45f, 0.38f to -0.02f, 0.15f to -0.02f, 0.15f to 0.42f, -0.15f to 0.42f, -0.15f to -0.02f, -0.38f to -0.02f)) r.line(s * (0.5f + x * cos(turn) - y * sin(turn)), s * (0.5f + x * sin(turn) + y * cos(turn)))
                fill(r.close(), colour)
            }
            name == "Flags" -> { lines(DARK, 0.08f, 0.2f, 0.06f, 0.2f, 0.95f); fill(Route().move(s * 0.24f, s * 0.08f).line(s * 0.92f, s * 0.33f).line(s * 0.24f, s * 0.58f).close(), LIGHTS[step]) }
            name == "TrafficLights2" -> { fill(Route().rounded(0f, 0f, s, s, s * 0.15f), DARK); disc(LIGHTS[step], 0.36f) }
            name.startsWith("TrafficLights") -> disc(if (count == 4) intArrayOf(DARK, RED, YELLOW, GREEN)[step] else LIGHTS[step])
            name == "RedToBlack" -> disc(intArrayOf(DARK, GREY, PINK, RED)[step])
            name == "Signs" -> when (step) {
                0 -> fill(Route().move(s / 2, s * 0.04f).line(s * 0.96f, s / 2).line(s / 2, s * 0.96f).line(s * 0.04f, s / 2).close(), RED)
                1 -> fill(Route().move(s / 2, s * 0.08f).line(s * 0.96f, s * 0.9f).line(s * 0.04f, s * 0.9f).close(), YELLOW)
                else -> disc(GREEN)
            }
            name.startsWith("Symbols") -> {
                val round = name == "Symbols"
                if (round) disc(LIGHTS[step], 0.46f)
                val c = if (round) Styles.WHITE else LIGHTS[step]
                val w = if (round) 0.1f else 0.15f
                val q = if (round) 0.3f else 0.18f
                when (step) {
                    0 -> { lines(c, w, q, q, 1 - q, 1 - q); lines(c, w, 1 - q, q, q, 1 - q) }
                    1 -> { lines(c, w, 0.5f, q - 0.05f, 0.5f, 0.6f); fill(Route().ellipse(s * (0.5f - w * 0.65f), s * (0.76f - w * 0.65f), s * (0.5f + w * 0.65f), s * (0.76f + w * 0.65f)), c) }
                    else -> lines(c, w, q - 0.02f, 0.54f, 0.43f, 1 - q, 1 - q + 0.02f, q + 0.02f)
                }
            }
            name == "Stars" -> {
                fun star() = Route().also { r -> for (i in 0 until 10) { val a = -PI.toFloat() / 2 + PI.toFloat() * i / 5; val q = if (i % 2 == 0) 0.47f else 0.2f; r.line(s * (0.5f + q * cos(a)), s * (0.53f + q * sin(a))) } }.close()
                fill(star(), PALE)
                if (step > 0) pen.within(0f, 0f, if (step == 1) s / 2 else s, s) { fill(star(), YELLOW) }
            }
            name == "Triangles" -> when (step) {
                0 -> fill(Route().move(s * 0.08f, s * 0.25f).line(s * 0.92f, s * 0.25f).line(s / 2, s * 0.8f).close(), RED)
                1 -> fill(Route().rect(s * 0.1f, s * 0.4f, s * 0.9f, s * 0.6f), YELLOW)
                else -> fill(Route().move(s * 0.08f, s * 0.78f).line(s * 0.92f, s * 0.78f).line(s / 2, s * 0.22f).close(), GREEN)
            }
            name == "Rating" -> for (i in 0 until 4) fill(Route().rect(s * (0.05f + 0.24f * i), s * (0.75f - 0.22f * i), s * (0.23f + 0.24f * i), s * 0.95f), if (i < if (count == 4) step + 1 else step) BLUE else PALE)
            name == "Boxes" -> for (i in 0 until 4) { val x = s * (0.05f + 0.47f * (i % 2)); val y = s * (0.52f - 0.47f * (i / 2)); fill(Route().rect(x, y, x + s * 0.42f, y + s * 0.42f), if (i < step) BLUE else PALE) }
            name == "Quarters" -> {
                fill(Route().ellipse(s * 0.06f, s * 0.06f, s * 0.94f, s * 0.94f), Styles.WHITE, Stroke(DARK, s * 0.07f))
                if (step == 4) disc(DARK, 0.44f) else if (step > 0) fill(Route().move(s / 2, s / 2).arc(s / 2, s / 2, s * 0.44f, s * 0.44f, -90f, 90f * step).close(), DARK)
            }
        }
    }

    /** @param ink makes a colour one that can be seen here */
    fun spark(pen: Pen, k: Spark, w: Float, h: Float, ink: (Int) -> Int) {
        val all = k.values
        val known = all.filterNotNull()
        if (known.isEmpty() || w < 6 || h < 4) return
        val gap = min(3f, h / 6)
        val l = gap
        val r = w - gap
        val high = known.max()
        val low = known.min()
        fun special(i: Int): Int? {
            val v = all[i] ?: return null
            return k.high?.takeIf { v == high } ?: k.low?.takeIf { v == low } ?: k.first?.takeIf { i == all.indexOfFirst { it != null } } ?: k.last?.takeIf { i == all.indexOfLast { it != null } } ?: k.negative?.takeIf { v < 0 }
        }
        if (k.kind == Spark.Kind.LINE) {
            val top = k.most ?: high
            val bottom = k.least ?: low
            fun y(v: Double) = if (top <= bottom) h / 2 else (h - gap - (h - 2 * gap) * ((v - bottom) / (top - bottom)).toFloat()).coerceIn(0f, h)
            fun x(i: Int) = if (all.size == 1) w / 2 else l + (r - l) * i / (all.size - 1)
            if (k.axis != null && bottom < 0 && top > 0) pen.draw(Route().move(l, y(0.0)).line(r, y(0.0)), null, Stroke(ink(k.axis), 1f))
            val route = Route()
            var on = false
            for (i in all.indices) { val v = all[i]; if (v == null) on = false else { if (on) route.line(x(i), y(v)) else route.move(x(i), y(v)); on = true } }
            pen.draw(route, null, Stroke(ink(k.colour), max(1f, k.weight * 4 / 3)))
            val q = max(1.6f, min(3f, h / 12) + k.weight / 2)
            for (i in all.indices) (special(i) ?: k.marker)?.let { c -> all[i]?.let { v -> pen.draw(Route().ellipse(x(i) - q, y(v) - q, x(i) + q, y(v) + q), Ground(ink(c)), null) } }
            return
        }
        val win = k.kind == Spark.Kind.WIN
        val top = if (win) 1.0 else max(0.0, k.most ?: high)
        val bottom = if (win) -1.0 else min(0.0, k.least ?: low)
        // Without values below zero the least one would be no column at all.
        val from = if (!win && k.least == null && low > 0) low - (high - low) * 0.15 - 1e-9 * high else bottom
        val room = (r - l) / all.size
        fun y(v: Double) = if (top <= from) gap else (h - gap - (h - 2 * gap) * ((v - from) / (top - from)).toFloat()).coerceIn(0f, h)
        val zero = y(max(from, 0.0).let { if (from > 0) from else 0.0 })
        for (i in all.indices) {
            val v = all[i]?.let { if (win) (if (it > 0) 1.0 else if (it < 0) -1.0 else return@let null) else it } ?: continue
            if (v == 0.0) continue
            val x = l + room * i
            pen.draw(Route().rect(x + room * 0.12f, min(y(v), zero), x + room * 0.88f, max(y(v), zero)), Ground(ink(special(i) ?: k.colour)), null)
        }
        if (k.axis != null && (win || low < 0)) pen.draw(Route().move(l, zero).line(r, zero), null, Stroke(ink(k.axis), 1f))
    }
}
