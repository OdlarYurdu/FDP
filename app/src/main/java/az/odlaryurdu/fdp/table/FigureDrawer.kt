package az.odlaryurdu.fdp.table

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Draws boxes, arrows and lines with their words, with the size [w] × [h]. */
class FigureDrawer(private val pen: Pen, private val f: Figure, private val w: Float, private val h: Float, private val tones: Tones = Tones.PLAIN) {
    private class Shape(val route: Route, val filled: Boolean = true, val drawn: Boolean = true)

    /** @param flipX whether the shape, but not its words, is seen in a mirror */
    fun draw(flipX: Boolean = false, flipY: Boolean = false) {
        val line = f.line?.let { Stroke(tones.ink(it.colour, tones.ground(Styles.WHITE)), it.width, it.dash) }
        val fill = f.fill?.let { g -> Ground(g.stops.map { (at, c) -> at to tones.ground(c) }, g.angle) }
        for (s in shapes()) pen.draw(if (flipX || flipY) mirror(s.route, flipX, flipY) else s.route, fill.takeIf { s.filled }, line.takeIf { s.drawn }, floatArrayOf(0f, 0f, w, h))
        if (f.line != null && (f.line.startArrow || f.line.endArrow)) arrows(line!!, flipX, flipY)
        words()
    }

    private fun mirror(r: Route, x: Boolean, y: Boolean): Route {
        val out = Route()
        fun mx(v: Float) = if (x) w - v else v
        fun my(v: Float) = if (y) h - v else v
        r.each { k, p, i -> when (k) {
            'M' -> out.move(mx(p[i]), my(p[i + 1]))
            'L' -> out.line(mx(p[i]), my(p[i + 1]))
            'C' -> out.curve(mx(p[i]), my(p[i + 1]), mx(p[i + 2]), my(p[i + 3]), mx(p[i + 4]), my(p[i + 5]))
            else -> out.close()
        } }
        return out
    }

    private fun arrows(line: Stroke, flipX: Boolean, flipY: Boolean) {
        val r = mirror(shapes().firstOrNull()?.route ?: return, flipX, flipY)
        if (r.size < 4) return
        val p = r.points
        fun head(x: Float, y: Float, fromX: Float, fromY: Float) {
            val a = atan2(y - fromY, x - fromX)
            val s = max(6f, line.width * 3.5f)
            pen.draw(Route().move(x, y).line(x - s * cos(a - 0.4f), y - s * sin(a - 0.4f)).line(x - s * cos(a + 0.4f), y - s * sin(a + 0.4f)).close(), Ground(line.colour), null)
        }
        if (f.line!!.startArrow) head(p[0], p[1], p[2], p[3])
        if (f.line.endArrow) head(p[r.size - 2], p[r.size - 1], p[r.size - 4], p[r.size - 3])
    }

    private fun adjust(name: String, usual: Float) = (f.adjust[name] ?: f.adjust["adj"].takeIf { name == "adj1" } ?: usual)

    private fun corners(vararg p: Float) = Route().also { r -> for (i in p.indices step 2) r.line(p[i] * w, p[i + 1] * h) }.close()

    /** Around a middle, [n] corners, with others between them when [inner] is not 1. */
    private fun around(n: Int, inner: Float = 1f): Route {
        val r = Route()
        val all = if (inner == 1f) n else n * 2
        for (i in 0 until all) {
            val a = -PI.toFloat() / 2 + 2 * PI.toFloat() * i / all
            val q = if (inner != 1f && i % 2 == 1) inner else 1f
            r.line(w / 2 + cos(a) * w / 2 * q, h / 2 + sin(a) * h / 2 * q)
        }
        return r.close()
    }

    private fun shapes(): List<Shape> {
        if (f.outline.isNotEmpty()) return f.outline.map { o ->
            val r = Route()
            val sx = w / o.width
            val sy = h / o.height
            for (s in o.steps) when (s.kind) {
                'M' -> r.move(s.at[0] * sx, s.at[1] * sy)
                'L' -> r.line(s.at[0] * sx, s.at[1] * sy)
                'C' -> r.curve(s.at[0] * sx, s.at[1] * sy, s.at[2] * sx, s.at[3] * sy, s.at[4] * sx, s.at[5] * sy)
                else -> r.close()
            }
            Shape(r, o.filled, o.drawn)
        }
        val small = min(w, h)
        val r = Route()
        val name = f.shape
        return when {
            name == "line" || name == "straightConnector1" -> listOf(Shape(r.move(0f, 0f).line(w, h), false))
            name.startsWith("bentConnector") -> adjust("adj1", 0.5f).let { a -> listOf(Shape(if (name.endsWith("2")) r.move(0f, 0f).line(w, 0f).line(w, h) else r.move(0f, 0f).line(w * a, 0f).line(w * a, h).line(w, h), false)) }
            name.startsWith("curvedConnector") -> listOf(Shape(r.move(0f, 0f).curve(w / 2, 0f, w / 2, h, w, h), false))
            name in setOf("ellipse", "flowChartConnector", "oval") -> listOf(Shape(r.ellipse(0f, 0f, w, h)))
            name in setOf("roundRect", "flowChartAlternateProcess", "wedgeRoundRectCallout") -> listOf(Shape(r.rounded(0f, 0f, w, h, small * (if (name == "roundRect") adjust("adj", 0.16667f) else 0.16667f))))
            name == "flowChartTerminator" -> listOf(Shape(r.rounded(0f, 0f, w, h, small / 2)))
            name in setOf("triangle", "isosTriangle", "flowChartExtract") -> adjust("adj", 0.5f).let { listOf(Shape(corners(it, 0f, 1f, 1f, 0f, 1f))) }
            name == "rtTriangle" -> listOf(Shape(corners(0f, 0f, 1f, 1f, 0f, 1f)))
            name in setOf("diamond", "flowChartDecision") -> listOf(Shape(corners(0.5f, 0f, 1f, 0.5f, 0.5f, 1f, 0f, 0.5f)))
            name in setOf("parallelogram", "flowChartInputOutput") -> (adjust("adj", 0.25f) * small / w).coerceIn(0f, 1f).let { listOf(Shape(corners(it, 0f, 1f, 0f, 1 - it, 1f, 0f, 1f))) }
            name == "trapezoid" -> (adjust("adj", 0.25f) * small / w).coerceIn(0f, 0.5f).let { listOf(Shape(corners(it, 0f, 1 - it, 0f, 1f, 1f, 0f, 1f))) }
            name in setOf("hexagon", "flowChartPreparation") -> (adjust("adj", 0.25f) * small / w).coerceIn(0f, 0.5f).let { listOf(Shape(corners(it, 0f, 1 - it, 0f, 1f, 0.5f, 1 - it, 1f, it, 1f, 0f, 0.5f))) }
            name == "octagon" -> (0.29289f * small).let { q -> listOf(Shape(corners(q / w, 0f, 1 - q / w, 0f, 1f, q / h, 1f, 1 - q / h, 1 - q / w, 1f, q / w, 1f, 0f, 1 - q / h, 0f, q / h))) }
            name == "pentagon" -> listOf(Shape(around(5)))
            name == "homePlate" -> (1 - adjust("adj", 0.5f) * small / w).coerceIn(0f, 1f).let { listOf(Shape(corners(0f, 0f, it, 0f, 1f, 0.5f, it, 1f, 0f, 1f))) }
            name == "chevron" -> (adjust("adj", 0.5f) * small / w).coerceIn(0f, 1f).let { listOf(Shape(corners(0f, 0f, 1 - it, 0f, 1f, 0.5f, 1 - it, 1f, 0f, 1f, it, 0.5f))) }
            name.startsWith("star") && name.drop(4).toIntOrNull() != null -> name.drop(4).toInt().coerceIn(4, 32).let { n -> listOf(Shape(around(n, when (n) { 4 -> 0.38f; 5 -> 0.382f; 6 -> 0.577f; else -> 0.75f }))) }
            name == "rightArrow" || name == "leftArrow" || name == "leftRightArrow" -> {
                val t = (1 - adjust("adj1", 0.5f).coerceIn(0f, 1f)) / 2
                val q = (adjust("adj2", 0.5f) * small / w).coerceIn(0f, if (name == "leftRightArrow") 0.5f else 1f)
                listOf(Shape(when (name) {
                    "rightArrow" -> corners(0f, t, 1 - q, t, 1 - q, 0f, 1f, 0.5f, 1 - q, 1f, 1 - q, 1 - t, 0f, 1 - t)
                    "leftArrow" -> corners(1f, t, q, t, q, 0f, 0f, 0.5f, q, 1f, q, 1 - t, 1f, 1 - t)
                    else -> corners(0f, 0.5f, q, 0f, q, t, 1 - q, t, 1 - q, 0f, 1f, 0.5f, 1 - q, 1f, 1 - q, 1 - t, q, 1 - t, q, 1f)
                }))
            }
            name == "upArrow" || name == "downArrow" || name == "upDownArrow" -> {
                val t = (1 - adjust("adj1", 0.5f).coerceIn(0f, 1f)) / 2
                val q = (adjust("adj2", 0.5f) * small / h).coerceIn(0f, if (name == "upDownArrow") 0.5f else 1f)
                listOf(Shape(when (name) {
                    "downArrow" -> corners(t, 0f, t, 1 - q, 0f, 1 - q, 0.5f, 1f, 1f, 1 - q, 1 - t, 1 - q, 1 - t, 0f)
                    "upArrow" -> corners(t, 1f, t, q, 0f, q, 0.5f, 0f, 1f, q, 1 - t, q, 1 - t, 1f)
                    else -> corners(0.5f, 0f, 1f, q, 1 - t, q, 1 - t, 1 - q, 1f, 1 - q, 0.5f, 1f, 0f, 1 - q, t, 1 - q, t, q, 0f, q)
                }))
            }
            name == "plus" || name == "mathPlus" -> (if (name == "plus") adjust("adj", 0.25f) else 0.38f).coerceIn(0f, 0.5f).let { q -> val a = q * small / w; val b = q * small / h; listOf(Shape(corners(a, 0f, 1 - a, 0f, 1 - a, b, 1f, b, 1f, 1 - b, 1 - a, 1 - b, 1 - a, 1f, a, 1f, a, 1 - b, 0f, 1 - b, 0f, b, a, b))) }
            name == "wedgeRectCallout" -> callout(Route())
            name == "wedgeEllipseCallout" -> listOf(Shape(r.ellipse(0f, 0f, w, h)))
            name == "can" || name == "flowChartMagneticDisk" -> (h * 0.12f).let { q -> listOf(Shape(r.move(0f, q).curve(0f, -q / 3, w, -q / 3, w, q).line(w, h - q).curve(w, h + q / 3, 0f, h + q / 3, 0f, h - q).close()), Shape(Route().move(0f, q).curve(0f, q * 7 / 3, w, q * 7 / 3, w, q), false)) }
            name == "flowChartDocument" -> listOf(Shape(r.move(0f, 0f).line(w, 0f).line(w, h * 0.83f).curve(w * 0.6f, h * 0.75f, w * 0.5f, h * 1.1f, 0f, h * 0.93f).close()))
            name == "donut" -> (adjust("adj", 0.25f) * small).let { q -> listOf(Shape(r.ellipse(0f, 0f, w, h).arc(w / 2, h / 2, w / 2 - q, h / 2 - q, 360f, -360f, true).close())) }
            name == "leftBrace" || name == "rightBrace" -> listOf(Shape(brace(name == "leftBrace"), false))
            name == "leftBracket" -> listOf(Shape(r.move(w, 0f).curve(0f, 0f, 0f, 0f, 0f, min(h / 4, w)).line(0f, h - min(h / 4, w)).curve(0f, h, 0f, h, w, h), false))
            name == "rightBracket" -> listOf(Shape(r.move(0f, 0f).curve(w, 0f, w, 0f, w, min(h / 4, w)).line(w, h - min(h / 4, w)).curve(w, h, w, h, 0f, h), false))
            name == "flowChartPredefinedProcess" -> listOf(Shape(r.rect(0f, 0f, w, h)), Shape(Route().move(w / 8, 0f).line(w / 8, h).move(w * 7 / 8, 0f).line(w * 7 / 8, h), false))
            name == "cloud" || name == "cloudCallout" -> listOf(Shape(cloud()))
            name == "heart" -> listOf(Shape(r.move(w / 2, h / 4).curve(w * 0.7f, -h / 3, w * 1.5f, h / 4, w / 2, h).curve(-w / 2, h / 4, w * 0.3f, -h / 3, w / 2, h / 4).close()))
            name == "arc" -> listOf(Shape(r.arc(w / 2, h / 2, w / 2, h / 2, -90f, 90f, true), false))
            else -> listOf(Shape(r.rect(0f, 0f, w, h)))
        }
    }

    private fun callout(r: Route): List<Shape> {
        val x = w * (0.5f + adjust("adj1", -0.20833f))
        val y = h * (0.5f + adjust("adj2", 0.625f))
        // The tip goes out of the side that it is nearest to.
        r.move(0f, 0f)
        if (y > h && kotlin.math.abs(x - w / 2) * h <= (y - h / 2) * w) {
            val a = if (x < w / 2) w / 6 else w * 7 / 12
            r.line(w, 0f).line(w, h).line(a + w / 4, h).line(x, y).line(a, h).line(0f, h)
        } else if (y < 0 && kotlin.math.abs(x - w / 2) * h <= (h / 2 - y) * w) {
            val a = if (x < w / 2) w / 6 else w * 7 / 12
            r.line(a, 0f).line(x, y).line(a + w / 4, 0f).line(w, 0f).line(w, h).line(0f, h)
        } else {
            val a = if (y < h / 2) h / 6 else h * 7 / 12
            if (x > w / 2) r.line(w, 0f).line(w, a).line(x, y).line(w, a + h / 4).line(w, h).line(0f, h) else r.line(w, 0f).line(w, h).line(0f, h).line(0f, a + h / 4).line(x, y).line(0f, a)
        }
        return listOf(Shape(r.close()))
    }

    private fun brace(left: Boolean): Route {
        val q = min(h / 8, w / 2)
        fun x(v: Float) = if (left) w - v else v
        return Route().move(x(0f), 0f).curve(x(w / 2), 0f, x(w / 2), 0f, x(w / 2), q).line(x(w / 2), h / 2 - q).curve(x(w / 2), h / 2, x(w / 2), h / 2, x(w), h / 2)
            .curve(x(w / 2), h / 2, x(w / 2), h / 2, x(w / 2), h / 2 + q).line(x(w / 2), h - q).curve(x(w / 2), h, x(w / 2), h, x(0f), h)
    }

    private fun cloud(): Route {
        val r = Route()
        val n = 9
        fun at(i: Int): Pair<Float, Float> { val a = 2 * PI.toFloat() * i / n; return w / 2 + cos(a) * w * 0.4f to h / 2 + sin(a) * h * 0.38f }
        at(0).let { r.move(it.first, it.second) }
        for (i in 1..n) {
            val (x1, y1) = at(i - 1)
            val (x2, y2) = at(i % n)
            val a = 2 * PI.toFloat() * (i - 0.5f) / n
            val dx = cos(a) * w * 0.2f
            val dy = sin(a) * h * 0.2f
            r.curve(x1 + dx, y1 + dy, x2 + dx, y2 + dy, x2, y2)
        }
        return r.close()
    }

    private class Written(val pieces: List<Pair<String, Letters>>, val side: Side, val wide: Float, val high: Float, val rise: Float)

    private fun words() {
        val words = f.words ?: return
        // In round shapes the words are in the middle part.
        val round = f.shape in setOf("ellipse", "diamond", "flowChartDecision", "flowChartConnector", "wedgeEllipseCallout", "cloud", "cloudCallout", "heart")
        val inX = if (round) w * 0.146f else 0f
        val inY = if (round) h * 0.146f else 0f
        val left = f.pads[0] + inX
        val right = w - f.pads[2] - inX
        val top = f.pads[1] + inY
        val bottom = h - f.pads[3] - inY
        val on = f.fill?.let { tones.ground(it.colour) } ?: tones.ground(Styles.WHITE)
        val lines = words.lines.flatMap { broken(it, if (f.wrap) max(right - left, 8f) else Float.MAX_VALUE) }
        val high = lines.sumOf { it.high.toDouble() }.toFloat()
        var y = when (f.level) { Level.TOP -> top; Level.MIDDLE -> (top + bottom - high) / 2; Level.BOTTOM -> bottom - high }
        // Words that do not fit begin at the top.
        if (y < top && f.level != Level.BOTTOM) y = min(top, max(y, 0f))
        val all = { for (l in lines) {
            var x = when (l.side) { Side.RIGHT -> right - l.wide; Side.CENTRE -> (left + right - l.wide) / 2; else -> left }
            for ((s, own) in l.pieces) { pen.write(s, x, y + l.rise, own.copy(colour = tones.ink(own.colour ?: Styles.BLACK, on))); x += pen.width(s, own) }
            y += l.high
        } }
        if (f.wrap) pen.within(0f, min(0f, y), w, max(h, 1f), all) else all()
    }

    private fun broken(line: Lines.Line, room: Float): List<Written> {
        val out = ArrayList<Written>()
        var now = ArrayList<Pair<String, Letters>>()
        var used = 0f
        fun end() {
            val l = now.ifEmpty { listOf("" to (line.pieces.firstOrNull()?.second ?: Letters())) }
            out += Written(l, line.side, used, l.maxOf { pen.line(it.second) }, l.maxOf { pen.rise(it.second) + (pen.line(it.second) - pen.rise(it.second) - pen.depth(it.second)) / 2 })
            now = ArrayList()
            used = 0f
        }
        for ((text, letters) in line.pieces) for (word in text.split(Regex("(?<= )"))) {
            if (word.isEmpty()) continue
            val wide = pen.width(word.trimEnd(), letters)
            if (used > 0 && used + wide > room) end()
            // Pieces of one look are written at once, as they were meant.
            val last = now.lastOrNull()
            if (last != null && last.second == letters) now[now.lastIndex] = last.first + word to letters else now += word to letters
            used += pen.width(word, letters)
            if (out.size > 500) return out
        }
        end()
        return out
    }
}
