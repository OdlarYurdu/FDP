package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.XmlScanner.Node
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * A shape as DrawingML describes it: some values that one can adjust, formulas that make places of them and of the size, and
 * the lines between those places.
 * @property rect where the words are: left, top, right and bottom
 */
internal class Geometry(private val values: Map<String, String>, private val guides: List<Pair<String, List<String>>>, private val rect: List<String>?, private val ways: List<Way>) {
    /** @property steps letters for what is done, each followed by its places: M to go, L for a line, C and Q for curves, A for a part of an ellipse and Z for the way back */
    class Way(val width: Float, val height: Float, val fill: String, val drawn: Boolean, val steps: List<String>)

    /** @property light how much lighter than the rest it is, or darker when less than 0 */
    class Shape(val route: Route, val filled: Boolean, val drawn: Boolean, val light: Float = 0f)

    /** @param own values that are adjusted, 1 for a whole
     *  @return what is drawn in [w] × [h], and where the words are */
    fun at(w: Float, h: Float, own: Map<String, Float>): Pair<List<Shape>, FloatArray> {
        val known = HashMap<String, Double>()
        // In the units of the file, as some shapes have measures of their own.
        val wide = max(w, 0f).toDouble() * Inks.EMU
        val high = max(h, 0f).toDouble() * Inks.EMU
        fun number(s: String): Double = known[s] ?: s.real() ?: ANGLES[s] ?: size(s, wide, high) ?: 0.0
        for ((name, v) in values) known[name] = (own[name] ?: own[if (name == "adj") "adj1" else if (name == "adj1") "adj" else name])?.times(100_000.0) ?: number(v)
        for ((name, f) in guides) known[name] = result(f) { number(f.getOrElse(it) { "0" }) }.let { if (it.isFinite()) it else 0.0 }
        val shapes = ways.map { way -> Shape(route(way, wide, high, ::number), way.fill != "none", way.drawn, LIGHT[way.fill] ?: 0f) }
        val box = rect?.map { (number(it) / Inks.EMU).toFloat() }?.toFloatArray()?.takeIf { it[2] > it[0] && it[3] > it[1] }
        return shapes to (box ?: floatArrayOf(0f, 0f, w, h))
    }

    private fun size(s: String, w: Double, h: Double): Double? = when (s) {
        "l", "t" -> 0.0
        "r", "w" -> w
        "b", "h" -> h
        "hc" -> w / 2
        "vc" -> h / 2
        "ss" -> min(w, h)
        "ls" -> max(w, h)
        else -> when {
            s.startsWith("ssd") -> s.drop(3).toIntOrNull()?.let { min(w, h) / it }
            s.startsWith("wd") -> s.drop(2).toIntOrNull()?.let { w / it }
            s.startsWith("hd") -> s.drop(2).toIntOrNull()?.let { h / it }
            else -> null
        }
    }

    private inline fun result(f: List<String>, at: (Int) -> Double): Double = when (f[0]) {
        "val" -> at(1)
        "*/" -> at(3).let { if (it == 0.0) 0.0 else at(1) * at(2) / it }
        "+-" -> at(1) + at(2) - at(3)
        "+/" -> at(3).let { if (it == 0.0) 0.0 else (at(1) + at(2)) / it }
        "?:" -> if (at(1) > 0) at(2) else at(3)
        "abs" -> abs(at(1))
        "at2" -> atan2(at(2), at(1)) / UNIT
        "cat2" -> at(1) * cos(atan2(at(3), at(2)))
        "sat2" -> at(1) * sin(atan2(at(3), at(2)))
        "cos" -> at(1) * cos(at(2) * UNIT)
        "sin" -> at(1) * sin(at(2) * UNIT)
        "tan" -> at(1) * tan(at(2) * UNIT)
        "max" -> max(at(1), at(2))
        "min" -> min(at(1), at(2))
        "mod" -> sqrt(at(1) * at(1) + at(2) * at(2) + at(3) * at(3))
        "pin" -> max(at(1), min(at(2), at(3)))
        "sqrt" -> sqrt(max(at(1), 0.0))
        else -> 0.0
    }

    private fun route(way: Way, w: Double, h: Double, number: (String) -> Double): Route {
        val r = Route()
        val sx = (if (way.width > 0) w / way.width else 1.0) / Inks.EMU
        val sy = (if (way.height > 0) h / way.height else 1.0) / Inks.EMU
        var x = 0f
        var y = 0f
        var i = 0
        while (i < way.steps.size) {
            val kind = way.steps[i++]
            val count = COUNTS[kind] ?: continue
            if (i + count > way.steps.size) break
            fun x(k: Int) = (number(way.steps[i + k]) * sx).toFloat().coerceIn(-FAR, FAR)
            fun y(k: Int) = (number(way.steps[i + k]) * sy).toFloat().coerceIn(-FAR, FAR)
            when (kind) {
                "M" -> { x = x(0); y = y(1); r.move(x, y) }
                "L" -> { x = x(0); y = y(1); r.line(x, y) }
                "C" -> { r.curve(x(0), y(1), x(2), y(3), x(4), y(5)); x = x(4); y = y(5) }
                "Q" -> {
                    val (a, b) = x(0) to y(1)
                    val (toX, toY) = x(2) to y(3)
                    r.curve(x + (a - x) * 2 / 3, y + (b - y) * 2 / 3, toX + (a - toX) * 2 / 3, toY + (b - toY) * 2 / 3, toX, toY)
                    x = toX
                    y = toY
                }
                "A" -> {
                    val rx = abs(x(0))
                    val ry = abs(y(1))
                    val from = number(way.steps[i + 2]) * UNIT
                    val sweep = (number(way.steps[i + 3]) * UNIT).coerceIn(-2 * PI, 2 * PI)
                    // An angle is where one looks to from the middle, which is not the same on an ellipse.
                    fun on(a: Double) = if (rx == 0f || ry == 0f || rx == ry) a else atan2(sin(a) * rx, cos(a) * ry).let { it + Math.rint((a - it) / (2 * PI)) * 2 * PI }
                    val a = on(from)
                    val b = if (abs(sweep) >= 2 * PI - 1e-6) a + sweep else on(from + sweep)
                    val cx = x - rx * cos(a).toFloat()
                    val cy = y - ry * sin(a).toFloat()
                    r.arc(cx, cy, rx, ry, (a * 180 / PI).toFloat(), ((b - a) * 180 / PI).toFloat())
                    x = cx + rx * cos(b).toFloat()
                    y = cy + ry * sin(b).toFloat()
                }
                "Z" -> r.close()
            }
            i += count
        }
        return r
    }

    companion object {
        /** An angle of the file, of which 60000 make a degree. */
        private const val UNIT = PI / 180 / 60_000
        private const val FAR = 100_000f
        private const val MOST = 5000
        private val ANGLES = mapOf("cd2" to 10_800_000.0, "cd4" to 5_400_000.0, "cd8" to 2_700_000.0, "3cd4" to 16_200_000.0, "3cd8" to 8_100_000.0, "5cd8" to 13_500_000.0, "7cd8" to 18_900_000.0)
        private val COUNTS = mapOf("M" to 2, "L" to 2, "C" to 6, "Q" to 4, "A" to 4, "Z" to 0)
        private val LIGHT = mapOf("lighten" to 0.4f, "lightenLess" to 0.2f, "darken" to -0.4f, "darkenLess" to -0.2f)

        /** One line for each shape that has a name: the name, its values, its formulas, where its words are, and its outlines. */
        private val lines: Map<String, String> by lazy {
            Geometry::class.java.classLoader!!.getResourceAsStream("shapes.txt")!!.bufferedReader().useLines { all -> all.associateBy { it.substringBefore(';') } }
        }
        private val known = java.util.concurrent.ConcurrentHashMap<String, Geometry>()

        fun of(name: String): Geometry = known.getOrPut(name) { (lines[name] ?: lines.getValue("rect")).let(::read) }

        private fun guides(s: String) = s.split('|').filter { it.isNotEmpty() }.map { it.substringBefore('=') to it.substringAfter('=').split(' ') }

        private fun read(line: String): Geometry {
            val (_, values, guides, rect, ways) = line.split(';')
            return Geometry(guides(values).associate { (n, v) -> n to v[0] }, guides(guides), rect.split(' '), ways.split('|').map { w ->
                val all = w.split(' ')
                Way(all[0].toFloat(), all[1].toFloat(), all[2], all[3] == "1", all.drop(4))
            })
        }

        /** The shape that a "custGeom" describes. */
        fun of(n: Node): Geometry {
            fun guides(of: Node?) = of?.all("gd").orEmpty().take(MOST).mapNotNull { g -> g["fmla"]?.trim()?.split(SPACES)?.let { g["name"].orEmpty() to it } }
            return Geometry(
                guides(n.child("avLst")).associate { (name, f) -> name to f.last() }, guides(n.child("gdLst")), n.child("rect")?.let { r -> listOf("l", "t", "r", "b").map { r[it] ?: it } },
                n.child("pathLst")?.all("path").orEmpty().take(500).map { p ->
                    Way(p.float("w") ?: 0f, p.float("h") ?: 0f, p["fill"] ?: "norm", p.flag("stroke") != false, p.children.flatMap { s ->
                        val points = s.all("pt").flatMap { listOf(it["x"] ?: "0", it["y"] ?: "0") }
                        when (s.name) {
                            "moveTo" -> listOf("M") + points.take(2)
                            "lnTo" -> listOf("L") + points.take(2)
                            "cubicBezTo" -> if (points.size < 6) emptyList() else listOf("C") + points.take(6)
                            "quadBezTo" -> if (points.size < 4) emptyList() else listOf("Q") + points.take(4)
                            "arcTo" -> listOf("A") + listOf("wR", "hR", "stAng", "swAng").map { s[it] ?: "0" }
                            "close" -> listOf("Z")
                            else -> emptyList()
                        }
                    })
                },
            )
        }

        private val SPACES = Regex("\\s+")
    }
}
