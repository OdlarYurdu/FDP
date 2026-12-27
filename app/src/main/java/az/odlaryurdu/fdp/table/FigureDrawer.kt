package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.Geometry.Shape
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Draws boxes, arrows and lines with their words, with the size [w] × [h]. */
class FigureDrawer(private val pen: Pen, private val f: Figure, private val w: Float, private val h: Float, private val tones: Tones = Tones.PLAIN) {
    private val made = if (f.outline.isNotEmpty()) f.outline.map(::own) to floatArrayOf(0f, 0f, w, h) else (f.form ?: Geometry.of(f.shape)).at(w, h, f.adjust)

    /** @param flipX whether the shape, but not its words, is seen in a mirror */
    fun draw(flipX: Boolean = false, flipY: Boolean = false) {
        shadow(flipX, flipY)
        fill(flipX, flipY)
        lines(flipX, flipY)
        words()
    }

    private fun shapes(flipX: Boolean, flipY: Boolean) = if (flipX || flipY) made.first.map { Shape(mirror(it.route, flipX, flipY), it.filled, it.drawn, it.light) } else made.first

    /** A shadow has no edge, so it is made of many thin ones that lie over each other. */
    fun shadow(flipX: Boolean, flipY: Boolean, always: Boolean = false) {
        val s = f.shadow ?: return
        if (f.fill == null && !always || tones.isDark) return
        val route = shapes(flipX, flipY).firstOrNull { it.filled }?.route ?: return
        val n = if (s.blur < 1) 1 else 7
        val alpha = 1 - (1 - (s.colour ushr 24) / 255.0).pow(1.0 / n)
        val colour = s.colour and 0xFFFFFF or ((alpha * 255).roundToInt().coerceAtLeast(1) shl 24)
        pen.at(s.x, s.y, w, h) { for (i in 0 until n) pen.draw(route, Ground(colour), if (i == 0) null else Stroke(colour, s.blur * i / (n - 1))) }
    }

    fun fill(flipX: Boolean, flipY: Boolean) {
        val fill = f.fill?.let { g -> Ground(g.stops.map { (at, c) -> at to tones.ground(c) }, g.angle) } ?: return
        for (s in shapes(flipX, flipY)) if (s.filled) pen.draw(s.route, if (s.light == 0f) fill else Ground(fill.stops.map { (at, c) -> at to lighter(c, s.light) }, fill.angle), null, floatArrayOf(0f, 0f, w, h))
    }

    private fun lighter(c: Int, by: Float) = Styles.mix(if (by > 0) Styles.WHITE else Styles.BLACK, c, abs(by)) and 0xFFFFFF or (c and Styles.BLACK)

    fun lines(flipX: Boolean, flipY: Boolean) {
        val line = f.line?.let { Stroke(tones.ink(it.colour, tones.ground(Styles.WHITE)), it.width, it.dash) } ?: return
        for (s in shapes(flipX, flipY)) if (s.drawn) pen.draw(s.route, null, line)
        if (f.line.startArrow || f.line.endArrow) arrows(line, flipX, flipY)
    }

    /** Draws [what] where the shape is, and nothing beyond it. */
    fun inside(flipX: Boolean, flipY: Boolean, what: () -> Unit) {
        val route = if (f.shape == "rect" && f.form == null) null else shapes(flipX, flipY).firstOrNull { it.filled }?.route
        if (route == null) pen.within(0f, 0f, w, h, what) else pen.through(route, what)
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
        val r = shapes(flipX, flipY).firstOrNull()?.route ?: return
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

    private fun own(o: Outline): Shape {
        val r = Route()
        val sx = w / o.width
        val sy = h / o.height
        for (s in o.steps) when (s.kind) {
            'M' -> r.move(s.at[0] * sx, s.at[1] * sy)
            'L' -> r.line(s.at[0] * sx, s.at[1] * sy)
            'C' -> r.curve(s.at[0] * sx, s.at[1] * sy, s.at[2] * sx, s.at[3] * sy, s.at[4] * sx, s.at[5] * sy)
            else -> r.close()
        }
        return Shape(r, o.filled, o.drawn)
    }

    private class Written(val pieces: List<Pair<String, Letters>>, val side: Side, val wide: Float, val high: Float, val rise: Float)

    private fun words() {
        val words = f.words ?: return
        val box = made.second
        val left = box[0] + f.pads[0]
        val right = box[2] - f.pads[2]
        val top = box[1] + f.pads[1]
        val bottom = box[3] - f.pads[3]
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
