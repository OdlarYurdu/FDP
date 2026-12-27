package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.Chart.Gaps
import az.odlaryurdu.fdp.table.Chart.Group
import az.odlaryurdu.fdp.table.Chart.Kind
import az.odlaryurdu.fdp.table.Chart.Ruler
import az.odlaryurdu.fdp.table.Chart.Series
import az.odlaryurdu.fdp.table.Chart.Stacking
import az.odlaryurdu.fdp.table.Chart.Tag
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** How colours are changed for a dark ground. */
interface Tones {
    val isDark: Boolean get() = false
    fun ground(c: Int): Int = c
    /** For letters and thin lines that lie on [on]. */
    fun ink(c: Int, on: Int): Int = c

    companion object {
        val PLAIN = object : Tones {}
    }
}

/**
 * Draws a chart with the size [w] × [h], in pixels of which 96 make an inch.
 * @property now a point that is shown stronger than the others
 */
class ChartDrawer(private val pen: Pen, private val chart: Chart, private val w: Float, private val h: Float, private val formats: NumberFormats, private val tones: Tones = Tones.PLAIN, private val now: Mark? = null) {
    /** A point of a chart that can be touched: the bar, the slice, or the place of a marker. */
    class Mark(val series: Int, val point: Int, val x: Float, val y: Float, val box: FloatArray?) {
        fun isSame(o: Mark?) = o != null && series == o.series && point == o.point
    }

    val marks = ArrayList<Mark>()
    private val all = chart.groups.flatMap { it.series }
    private val base = chart.letters
    private var paper = chart.ground?.let { tones.ground(it.colour) } ?: tones.ground(Styles.WHITE)

    private class Rect(var l: Float, var t: Float, var r: Float, var b: Float) {
        val width get() = r - l
        val height get() = b - t
        val cx get() = (l + r) / 2
        val cy get() = (t + b) / 2
        fun copy() = Rect(l, t, r, b)
    }

    // ---- Small helpers ------------------------------------------------------------------------

    private fun tone(g: Ground?) = g?.let { Ground(it.stops.map { (at, c) -> at to tones.ground(c) }, it.angle) }
    private fun draw(route: Route, fill: Ground?, line: Stroke?, isPlain: Boolean = true) = pen.draw(route, if (isPlain) tone(fill) else fill, line?.takeIf { it.width > 0 })
    private fun thin(s: Stroke?) = s?.let { Stroke(tones.ink(it.colour, paper), it.width, it.dash) }
    private fun straight(x1: Float, y1: Float, x2: Float, y2: Float, s: Stroke?) { if (s != null) pen.draw(Route().move(x1, y1).line(x2, y2), null, thin(s)) }
    /** Letters without a colour of their own are white on what is deep. */
    private fun ink(l: Letters, on: Int = paper) = l.copy(colour = if ((l.colour == null || l.colour == base.colour) && on != paper && isDeep(on)) Styles.WHITE else tones.ink(l.colour ?: Styles.BLACK, on))
    private fun isDeep(c: Int) = (c ushr 16 and 0xFF) * 0.3 + (c ushr 8 and 0xFF) * 0.59 + (c and 0xFF) * 0.11 < 115
    private fun shown(v: Any?, format: String) = formats.show(v, format).text.trim()

    /** Lines no wider than [room], broken between words, and with a hint where something is left out. */
    private fun wrap(text: String, l: Letters, room: Float, most: Int = 3): List<String> {
        val out = ArrayList<String>()
        for (part in text.split('\n')) {
            var line = ""
            for (word in part.split(' ')) {
                val longer = if (line.isEmpty()) word else "$line $word"
                if (line.isEmpty() || pen.width(longer, l) <= room) line = longer else { out += line; line = word }
            }
            out += line
        }
        val cut = out.size > most
        return out.take(most).mapIndexed { i, s -> cut(if (cut && i == most - 1) "$s…" else s, l, room) }
    }

    private fun cut(text: String, l: Letters, room: Float): String {
        if (pen.width(text, l) <= room) return text
        var low = 0
        var high = text.length
        while (low < high) { val mid = (low + high + 1) / 2; if (pen.width(text.take(mid) + "…", l) <= room) low = mid else high = mid - 1 }
        return if (low == 0) "" else text.take(low).trimEnd() + "…"
    }

    /** Lines one below the other around [cx], from [top] on. */
    private fun centred(lines: List<String>, cx: Float, top: Float, l: Letters) {
        var y = top + pen.rise(l) + (pen.line(l) - pen.rise(l) - pen.depth(l)) / 2
        for (s in lines) { pen.write(s, cx - pen.width(s, l) / 2, y, l); y += pen.line(l) }
    }

    /** Turned around the middle of the end ([atEnd]) or the beginning of the words. */
    private fun turned(text: String, x: Float, y: Float, l: Letters, turn: Float, atEnd: Boolean) {
        val a = turn * PI.toFloat() / 180
        val n = if (atEnd) pen.width(text, l) else 0f
        val up = (pen.rise(l) - pen.depth(l)) / 2
        pen.write(text, x - n * cos(a) + up * sin(a), y + n * sin(a) + up * cos(a), l, turn)
    }

    // ---- The whole ----------------------------------------------------------------------------

    fun draw() {
        val edge = (chart.edge?.width ?: 0f) / 2
        if (chart.ground != null || chart.edge != null) draw(Route().rounded(edge, edge, w - edge, h - edge, if (chart.round) 11f else 0f), chart.ground, thin(chart.edge))
        if (w < 24 || h < 24) return
        pen.within(0f, 0f, w, h) {
            val room = Rect(8f, 8f, w - 8, h - 8)
            title(room)
            if (chart.unknown != null) {
                val l = ink(base.copy(size = 10f))
                val lines = wrap(chart.unknown, l, room.width)
                centred(lines, room.cx, room.cy - lines.size * pen.line(l) / 2, l)
                return@within
            }
            legend(room)
            val kinds = chart.groups.map { it.kind }
            when {
                kinds.any { it == Kind.PIE || it == Kind.RING } -> round(plot(room))
                kinds.any { it == Kind.RADAR } -> radar(plot(room))
                kinds.any { it == Kind.TREE } -> tree(plot(room))
                kinds.any { it == Kind.SURFACE } -> surface(plot(room))
                kinds.isNotEmpty() -> grid(room)
            }
            over.forEach { it() }
        }
    }

    private fun plot(room: Rect): Rect {
        val p = chart.plotPlace
        val r = if (p != null) Rect(p[0] * w, p[1] * h, (p[0] + p[2]) * w, (p[1] + p[3]) * h) else room.copy()
        if (chart.plotGround != null || chart.plotEdge != null) draw(Route().rect(r.l, r.t, r.r, r.b), chart.plotGround, thin(chart.plotEdge))
        return r
    }

    /** What lies over the plot when it is moved there. */
    private val over = ArrayList<() -> Unit>()

    private fun title(room: Rect) {
        val t = chart.title ?: return
        // On a small chart a large title would leave nothing for the rest.
        val most = h * 0.3f
        val lines = ArrayList<Pair<String, Letters>>()
        for (line in t.words.lines) {
            val l = line.pieces.maxBy { it.second.size }.second.let { it.copy(size = min(it.size, max(9f, h * 0.09f))) }
            wrap(line.pieces.joinToString("") { it.first }, l, w * 0.86f).mapTo(lines) { it to l }
        }
        while (lines.size > 1 && lines.sumOf { pen.line(it.second).toDouble() } > most) lines.removeAt(lines.lastIndex)
        val high = lines.sumOf { pen.line(it.second).toDouble() }.toFloat()
        val wide = lines.maxOf { pen.width(it.first, it.second) }
        val x = t.place?.let { min(it[0] * w, w - wide - 6).coerceAtLeast(0f) } ?: ((w - wide) / 2)
        var y = t.place?.let { it[1] * h } ?: room.t
        val top = y
        over += {
            if (t.ground != null || t.edge != null) draw(Route().rect(x - 4, top - 2, x + wide + 4, top + high + 2), t.ground, thin(t.edge))
            var at = top
            for ((s, l) in lines) { centred(listOf(s), x + wide / 2, at, ink(l)); at += pen.line(l) }
        }
        y += high
        if (!t.overlay && (t.place == null || t.place[1] < 0.25f)) room.t = max(room.t, y + 6)
    }

    private class Entry(val text: String, val group: Group, val series: Series, val point: Int?, val trend: Chart.Trend? = null, val colour: Int? = null)

    private val bands: List<Entry> by lazy {
        val g = chart.groups.first { it.kind == Kind.SURFACE }
        val s = surfaceScale(g)
        s.marks.dropLast(1).mapIndexed { i, m -> Entry(shown(m, format(null, g)) + "–" + shown(m + s.step, format(null, g)), g, g.series[0], null, colour = g.series.getOrNull(i)?.look?.fill?.colour ?: ChartReader.automatic(Styles.USUAL_THEME, 2, i, s.marks.size)) }.reversed()
    }

    private fun entries(): List<Entry> {
        val hidden = chart.legend?.hidden.orEmpty()
        val first = chart.groups.firstOrNull() ?: return emptyList()
        if (first.kind == Kind.SURFACE) return if (first.series.isEmpty()) emptyList() else bands
        if (first.varied && first.series.isNotEmpty()) {
            val s = first.series[0]
            return (0 until count(first.series)).filter { it !in hidden }.map { Entry(place(s, it).ifEmpty { (it + 1).toString() }, first, s, it) }
        }
        val list = ArrayList<Entry>()
        for (g in chart.groups) {
            val own = g.series.map { s -> Entry(s.shownName, g, s, null) }
            list += if (g.stacking != Stacking.NONE && g.kind != Kind.BAR && chart.legend?.side in setOf('r', 'l', 'c')) own.reversed() else own
        }
        for (g in chart.groups) for (s in g.series) for (t in s.trends) list += Entry(t.name ?: when (t.kind) { "linear" -> "Linear"; "exp" -> "Expon."; "log" -> "Log."; "movingAvg" -> "${t.period} per. Mov. Avg."; "poly" -> "Poly."; else -> "Power" } + " (${s.shownName})", g, s, null, t)
        val order = chart.groups.flatMap { g -> g.series.map { it.number } }.sorted()
        return list.filter { e -> (if (e.trend == null) order.indexOf(e.series.number) else order.size + list.filter { it.trend != null }.indexOf(e)) !in hidden }
    }

    private fun legend(room: Rect) {
        val lg = chart.legend ?: return
        val l = lg.letters.let { it.copy(size = min(it.size, max(7f, h * 0.06f))) }
        val list = entries().take(200)
        if (list.isEmpty()) return
        val line = pen.line(l) * 1.12f
        val lines = list.any { it.trend != null || it.group.kind.let { k -> k == Kind.LINE || k == Kind.SCATTER || k == Kind.RADAR && !it.group.filled } }
        val key = if (lines) l.size * Pen.PX * 2.1f else l.size * Pen.PX * 0.75f
        val gap = l.size * Pen.PX * 0.4f
        val beside = lg.side in "rlc"
        val spot = lg.place?.takeIf { it[2] > 0.02f && it[3] > 0.02f }?.let { Rect(it[0] * w, it[1] * h, (it[0] + it[2]) * w, (it[1] + it[3]) * h) }
        val most = spot?.width ?: if (beside) w * 0.4f else room.width
        // Letters can be a little wider here than where the place was chosen.
        val single = if (spot != null && spot.height > spot.width) (most * 1.4f).coerceAtMost(w - spot.l) else if (beside && spot == null) most else most / 1.5f
        val texts = list.map { wrap(it.text, l, (single - key - gap - 8).coerceAtLeast(20f), 2) }
        val widths = texts.map { t -> key + gap + t.maxOf { pen.width(it, l) } + l.size }
        // Rows of entries: one below the other beside the chart, otherwise as many as fit into a line.
        val rows = ArrayList<ArrayList<Int>>()
        if (beside && (spot == null || spot.width < widths.max() * 1.9f)) list.indices.forEach { rows += arrayListOf(it) } else {
            val column = widths.max()
            val across = (most / column).toInt().coerceIn(1, list.size)
            var used = 0f
            val even = widths.sum() > most
            for (i in list.indices) {
                val need = if (even) column else widths[i]
                if (rows.isEmpty() || (if (even) rows.last().size >= across else used + need > most)) { rows += ArrayList<Int>(); used = 0f }
                rows.last() += i
                used += need
            }
        }
        fun high(row: List<Int>) = row.maxOf { texts[it].size } * line
        val limit = spot?.height ?: if (beside) room.height else h * 0.35f
        while (rows.size > 1 && rows.sumOf { high(it).toDouble() } > limit + 1) rows.removeAt(rows.lastIndex)
        val height = rows.sumOf { high(it).toDouble() }.toFloat()
        val even = rows.size > 1
        val column = widths.max()
        val width = if (beside && spot == null) column else rows.maxOf { r -> if (even) r.size * column else r.sumOf { widths[it].toDouble() }.toFloat() }
        val left = when { spot != null -> spot.l + max(0f, (spot.width - width) / 2); lg.side == 'l' -> room.l; beside -> room.r - width; else -> (w - width) / 2 }
        var y = when { spot != null -> spot.t + max(0f, (spot.height - height) / 2); lg.side == 't' || lg.side == 'c' -> room.t; lg.side == 'b' -> room.b - height; else -> room.cy - height / 2 }
        val top = y
        y += height
        over += { write(lg, list, rows, texts, widths, Rect(left, top, left + width, top + height), spot, l, line, key, gap) }
        if (lg.overlay || lg.place != null && chart.plotPlace != null) return
        when {
            lg.side == 'l' -> room.l = max(room.l, left + width + 8)
            beside -> room.r = min(room.r, left - 10)
            lg.side == 't' -> room.t = max(room.t, y + 6)
            else -> room.b = min(room.b, y - height - 6)
        }
    }

    private fun write(lg: Chart.Legend, list: List<Entry>, rows: List<List<Int>>, texts: List<List<String>>, widths: List<Float>, r: Rect, spot: Rect?, l: Letters, line: Float, key: Float, gap: Float) {
        val even = rows.size > 1
        var y = r.t
        if (lg.ground != null || lg.edge != null) (spot ?: Rect(r.l - 5, r.t - 3, r.r + 2, r.b + 3)).let { draw(Route().rect(it.l, it.t, it.r, it.b), lg.ground, thin(lg.edge)) }
        val inked = ink(l, lg.ground?.let { tones.ground(it.colour) } ?: paper)
        for (row in rows) {
            var x = r.l
            for (i in row) {
                key(list[i], x, y + line / 2, key, l.size * Pen.PX * 0.62f)
                var ty = y + (line - pen.line(l)) / 2 + pen.rise(l) + (pen.line(l) - pen.rise(l) - pen.depth(l)) / 2
                for (s in texts[i]) { pen.write(s, x + key + gap, ty, inked); ty += line }
                x += if (even) widths.max() else widths[i]
            }
            y += row.maxOf { texts[it].size } * line
        }
    }

    private fun key(e: Entry, x: Float, y: Float, wide: Float, high: Float) {
        val s = e.series
        if (e.trend != null) return straight(x, y, x + wide, y, e.trend.line)
        val part = e.point?.let { s.points[it] } ?: s.look
        val byLine = e.group.kind.let { it == Kind.LINE || it == Kind.SCATTER || it == Kind.RADAR && !e.group.filled }
        if (byLine) {
            straight(x, y, x + wide, y, part.line)
            (if (e.point != null && e.point in s.markers) s.markers[e.point] else s.marker)?.let { sign(it, x + wide / 2, y, min(it.size, high * 1.4f)) }
            return
        }
        val side = min(high, wide)
        draw(Route().rect(x + (wide - side) / 2, y - side / 2, x + (wide + side) / 2, y + side / 2), e.colour?.let(::Ground) ?: part.fill, thin(part.line?.let { Stroke(it.colour, min(it.width, 1.5f)) }), false)
    }

    private fun sign(m: Chart.Marker, x: Float, y: Float, size: Float = m.size) {
        val s = size / 2
        val r = Route()
        val thin = m.line ?: m.fill?.let { Stroke(it.colour) }
        when (m.sign) {
            "square" -> r.rect(x - s, y - s, x + s, y + s)
            "diamond" -> r.move(x, y - s).line(x + s, y).line(x, y + s).line(x - s, y).close()
            "triangle" -> r.move(x, y - s).line(x + s, y + s).line(x - s, y + s).close()
            "x" -> return pen.draw(r.move(x - s, y - s).line(x + s, y + s).move(x + s, y - s).line(x - s, y + s), null, thin)
            "star" -> return pen.draw(r.move(x - s, y - s).line(x + s, y + s).move(x + s, y - s).line(x - s, y + s).move(x, y - s).line(x, y + s), null, thin)
            "plus" -> return pen.draw(r.move(x, y - s).line(x, y + s).move(x - s, y).line(x + s, y), null, thin)
            "dash" -> r.rect(x - s, y - s / 4, x + s, y + s / 4)
            "dot" -> r.rect(x, y - s / 4, x + s, y + s / 4)
            else -> r.ellipse(x - s, y - s, x + s, y + s)
        }
        pen.draw(r, m.fill, m.line)
    }

    // ---- Values -------------------------------------------------------------------------------

    private fun count(series: List<Series>) = series.maxOfOrNull { max(it.values.size, it.places.firstOrNull()?.size ?: 0) } ?: 0
    private fun place(s: Series, i: Int): String = s.places.firstOrNull()?.getOrNull(i)?.let { shown(it, s.placeFormat) }.orEmpty()
    private fun ruler(id: Int) = chart.axes.firstOrNull { it.id == id }
    private fun format(r: Ruler?, g: Group?): String = r?.format ?: if (g?.stacking == Stacking.PERCENT) "0%" else g?.series?.firstOrNull { it.format != NumberFormats.GENERAL }?.format ?: NumberFormats.GENERAL

    private fun label(r: Ruler?, v: Double, format: String): String {
        val value = if (r?.unit != null) v / r.unit else v
        return shown(value, format)
    }

    /** From where to where each value goes, when they stand on each other. */
    private fun stacks(g: Group, n: Int): List<List<Pair<Double, Double>?>> {
        if (g.stacking == Stacking.NONE) return g.series.map { s -> List(n) { i -> s.values.getOrNull(i)?.let { 0.0 to it } } }
        val up = DoubleArray(n)
        val down = DoubleArray(n)
        val whole = DoubleArray(n) { i -> if (g.stacking == Stacking.PERCENT) g.series.sumOf { abs(it.values.getOrNull(i) ?: 0.0) }.let { if (it == 0.0) 1.0 else it } else 1.0 }
        // Areas and lines always go on from the last one, also below zero.
        val one = g.kind == Kind.LINE || g.kind == Kind.AREA
        return g.series.map { s ->
            List(n) { i ->
                val v = (s.values.getOrNull(i) ?: if (one) 0.0 else return@List null) / whole[i]
                val pile = if (v >= 0 || one) up else down
                val from = pile[i]
                pile[i] += v
                from to pile[i]
            }
        }
    }

    // ---- Charts with two axes -----------------------------------------------------------------

    /** One direction: places one after the other, dates, or values. */
    private inner class Line(val r: Ruler?, val upright: Boolean, val groups: List<Group>) {
        var scale: Scale? = null
        var n = 0
        var days: DoubleArray? = null
        var between = true
        var labels: List<String> = emptyList()
        var turn = 0
        var every = 1
        var size = 0f
        var wrapped: List<List<String>> = emptyList()
        val letters = r?.letters ?: base
        val format get() = format(r, groups.firstOrNull())
        val byValue get() = scale != null

        /** The place of the point [i], or of the value of a scatter chart. */
        fun at(i: Double): Float {
            val d = days
            val part = if (d != null) { val room = if (between) unitDays else 0.0; ((i - d[0] + room / 2) / (d[1] - d[0] + room).coerceAtLeast(1.0)).toFloat() }
            else if (between) ((i + 0.5) / n.coerceAtLeast(1)).toFloat() else (i / (n - 1).coerceAtLeast(1)).toFloat()
            return if (r?.reversed == true) 1 - part else part
        }

        /** How much of the whole one place takes. */
        val slot: Float get() = days?.let { d -> (unitDays / (d[1] - d[0] + if (between) unitDays else 0.0).coerceAtLeast(1.0)).toFloat() } ?: (1f / (if (between) n else n - 1).coerceAtLeast(1))
        val unitDays get() = when (r?.days) { "months" -> 30.0; "years" -> 365.0; else -> 1.0 }
    }

    private fun day(s: Series?, i: Int): Double? = s?.places?.firstOrNull()?.getOrNull(i) as? Double

    private fun grid(room: Rect) {
        // The first axes, and others for those series that have their own.
        val pairs = chart.groups.groupBy { it.x to it.y }.entries.toList()
        val lines = HashMap<Int, Line>()
        class Pair2(val x: Line, val y: Line, val groups: List<Group>, val lying: Boolean, val free: Boolean)
        val systems = pairs.map { (ids, groups) ->
            val free = groups.all { it.kind == Kind.SCATTER || it.kind == Kind.BUBBLE }
            val lying = groups.any { it.kind == Kind.BAR }
            Pair2(lines.getOrPut(ids.first) { Line(ruler(ids.first), lying, groups) }, lines.getOrPut(ids.second) { Line(ruler(ids.second), !lying, groups) }, groups, lying, free)
        }
        for (s in systems) {
            if (s.free) continue
            val x = s.x
            x.n = max(x.n, count(s.groups.flatMap { it.series }))
            val with = systems.first { it.x === x }
            x.between = with.y.r?.between ?: s.groups.none { it.kind == Kind.AREA }
            if (s.groups.any { it.kind == Kind.COLUMN || it.kind == Kind.BAR }) x.between = true
            val named = s.groups.flatMap { it.series }.firstOrNull { it.places.isNotEmpty() }
            if (x.labels.isEmpty()) x.labels = List(x.n) { i -> if (named == null) (i + 1).toString() else named.places[0].getOrNull(i)?.let { shown(it, x.r?.format ?: named.placeFormat) }.orEmpty() }
            if (x.r?.kind == Ruler.Kind.DATES && named != null) {
                val d = named.places[0].filterIsInstance<Double>()
                if (d.isNotEmpty()) x.days = doubleArrayOf(x.r.least ?: d.min(), x.r.most ?: d.max())
            }
        }
        val whole = chart.plotPlace?.let { p -> Rect(p[0] * w, p[1] * h, (p[0] + p[2]) * w, (p[1] + p[3]) * h) } ?: room
        val plot = whole.copy()
        val fixed = chart.plotPlace != null && chart.plotInner
        // Words that belong to the place do not touch the edge of the chart.
        if (!fixed) { whole.l = max(whole.l, 3f); whole.t = max(whole.t, 3f); whole.r = min(whole.r, w - 3); whole.b = min(whole.b, h - 3); plot.l = whole.l; plot.t = whole.t; plot.r = whole.r; plot.b = whole.b }
        val table = chart.table?.takeIf { systems.none { it.lying || it.free } }?.let(::rows)

        fun limits(line: Line, x: Boolean, length: Float) {
            val gs = systems.filter { (if (x) it.x else it.y) === line }.flatMap { it.groups }
            var low = Double.MAX_VALUE
            var high = -Double.MAX_VALUE
            fun see(v: Double?) { if (v != null && (line.r?.log == null || v > 0)) { low = min(low, v); high = max(high, v) } }
            for (g in gs) if (x) g.series.forEach { s -> if (s.isNumbered) s.places[0].forEach { see(it as? Double) } else { see(1.0); see(s.values.size.toDouble()) } }
            else if (g.stacking == Stacking.NONE) g.series.forEach { s -> s.values.forEach(::see); for (e in s.errors) if (e.upright) s.values.forEachIndexed { i, v -> if (v != null) { e.plus.getOrNull(i)?.let { see(v + it) }; e.minus.getOrNull(i)?.let { see(v - it) } } } }
            else stacks(g, count(g.series)).forEach { s -> s.forEach { see(it?.first); see(it?.second) } }
            if (gs.any { it.kind == Kind.BUBBLE } && high > low) { val by = (high - low) * 0.12; if (low < 0 || low - by > 0) low -= by; high += by }
            val percent = gs.isNotEmpty() && !x && gs.all { it.stacking == Stacking.PERCENT }
            val upright = line.upright
            val lineHigh = pen.line(line.letters)
            var steps = (length / (lineHigh * if (upright) 1.75f else 3.4f)).toInt().coerceIn(1, 10)
            val bars = gs.any { it.kind == Kind.COLUMN || it.kind == Kind.BAR || it.kind == Kind.AREA }
            repeat(4) {
                line.scale = Scale.of(line.r, low, high, steps, percent, bars)
                if (upright || line.r?.step != null) return
                val wide = line.scale!!.marks.maxOfOrNull { pen.width(label(line.r, it, line.format), line.letters) } ?: 0f
                if (wide * 1.35f * line.scale!!.marks.size <= length) return
                steps = (steps * 2 / 3).coerceAtLeast(1)
            }
        }

        /** Room for the words beside an axis, turned if they must be. */
        fun measure(line: Line, x: Boolean, along: Float, across: Float) {
            val l = line.letters
            val upright = line.upright
            line.size = 0f
            if (x && table != null) { line.size = table.high * (table.names.size + 1); return }
            if (line.r?.hidden == true || line.r?.words == "none") return
            val scale = line.scale
            val gap = 5f
            if (scale != null) {
                val texts = scale.marks.map { label(line.r, it, line.format) }
                line.turn = line.r?.turn ?: 0
                line.size = gap + if (upright) texts.maxOfOrNull { pen.width(it, l) } ?: 0f else if (line.turn != 0) high(texts, l, line.turn) else pen.line(l)
                return
            }
            if (line.n == 0) return
            if (line.days != null) { line.size = gap + if (upright) line.labels.maxOf { pen.width(it, l) } else (line.r?.turn?.takeIf { it != 0 } ?: crowded(line, along))?.let { line.turn = it; high(line.labels, l, it) } ?: pen.line(l); return }
            val slot = along / line.n
            val most = across * 0.4f
            line.turn = line.r?.turn ?: 0
            if (upright) {
                line.every = line.r?.everyWord ?: ceil(pen.line(l) * 0.95f / slot).toInt().coerceAtLeast(1)
                line.wrapped = line.labels.map { wrap(it, l, most, (slot * line.every / pen.line(l)).toInt().coerceIn(1, 3)) }
                line.size = gap + line.wrapped.maxOf { w -> w.maxOf { pen.width(it, l) } }
            } else {
                val own = line.r?.turn
                val longest = line.labels.maxOf { t -> t.split(' ', '\n').maxOf { pen.width(it, l) } }
                val numeric = line.labels.maxOf { pen.width(it, l) }
                val skip = line.r?.everyWord
                if (own == null || own == 0) {
                    val every = skip ?: 1
                    val fits = longest <= slot * every * 0.96f
                    if (fits || own == 0) {
                        line.every = skip ?: if (fits) 1 else ceil(numeric * 1.1f / slot).toInt()
                        line.wrapped = line.labels.map { wrap(it, l, slot * line.every * 0.96f) }
                        line.size = gap + line.wrapped.maxOf { it.size } * pen.line(l)
                    } else if (skip == null && longest == numeric && numeric * 1.15f / slot <= line.n / 4f && line.labels.all { t -> t.all { it.isDigit() } }) {
                        // Numbers in a row can be read with some of them missing.
                        line.every = ceil(numeric * 1.15f / slot).toInt()
                        line.wrapped = line.labels.map { listOf(it) }
                        line.size = gap + pen.line(l)
                    } else line.turn = if (slot * every > pen.line(l) * 1.3f) 45 else 90
                }
                if (line.turn != 0) {
                    line.every = skip ?: ceil(pen.line(l) * (if (abs(line.turn) == 90) 0.95f else 0.75f) / slot).toInt().coerceAtLeast(1)
                    val room = most / max(0.3f, sin(abs(line.turn) * PI.toFloat() / 180))
                    line.wrapped = line.labels.map { listOf(cut(it.replace('\n', ' '), l, room)) }
                    line.size = gap + high(line.wrapped.map { it[0] }, l, line.turn)
                }
                // Names of groups of names go below.
                val levels = levels(line)
                line.size += levels.size * pen.line(l)
            }
        }

        // Where each axis stands, which depends on the other one.
        fun side(line: Line, x: Boolean): Char {
            val sys = systems.first { (if (x) it.x else it.y) === line }
            val other = if (x) sys.y else sys.x
            val high = (line.r?.meets == "max" || other.scale != null && line.r?.meetsAt.let { it != null && it >= other.scale!!.most }) != (other.r?.reversed == true)
            val upright = line.upright
            val words = when (line.r?.words) { "high" -> other.r?.reversed != true; "low" -> other.r?.reversed == true; else -> high }
            return if (upright) (if (words) 'r' else 'l') else if (words) 't' else 'b'
        }

        val axes = systems.flatMap { listOf(it.x to true, it.y to false) }.distinctBy { it.first }
        repeat(2) {
            for (s in systems) {
                if (s.free) limits(s.x, true, plot.width)
                limits(s.y, false, if (s.lying) plot.width else plot.height)
            }
            if (!fixed) { plot.l = whole.l; plot.t = whole.t; plot.r = whole.r; plot.b = whole.b }
            for ((line, x) in axes) {
                val upright = line.upright
                measure(line, x, if (upright) plot.height else plot.width, if (upright) whole.width else whole.height)
                if (fixed) {
                    // The letters here can be a little wider than those the place was chosen for. They stay inside of the chart.
                    val other = systems.first { (if (x) it.x else it.y) === line }.let { if (x) it.y else it.x }
                    val inside = line.r?.words.let { it != "low" && it != "high" } && other.scale.let { it != null && it.least < 0 }
                    if (line.size > 0 && !inside) when (side(line, x)) {
                        'l' -> plot.l = max(plot.l, min(line.size + 3, w * 0.4f))
                        'r' -> plot.r = min(plot.r, max(w - line.size - 3, w * 0.6f))
                        't' -> plot.t = max(plot.t, min(line.size + 3, h * 0.4f))
                        else -> plot.b = min(plot.b, max(h - line.size - 3, h * 0.6f))
                    }
                    continue
                }
                val titled = line.r?.title?.takeIf { line.r.hidden.not() }?.let { t -> axisTitle(t, upright, if (upright) whole.height else whole.width).let { a -> a.wide(upright) + 6 } } ?: 0f
                val unit = if (line.r?.unitName != null && !line.r.hidden) pen.line(line.letters) + 2 else 0f
                val need = line.size + titled + unit
                when (side(line, x)) { 'l' -> plot.l += need; 'r' -> plot.r -= need; 't' -> plot.t += need; else -> plot.b -= need }
            }
            // Turned words begin far to the left of what they belong to.
            if (!fixed) for ((line, _) in axes) if (!line.upright && line.turn in 1..89 && line.n > 0) plot.l = max(plot.l, whole.l + (line.wrapped.firstOrNull()?.firstOrNull() ?: line.labels[0]).let { pen.width(it, line.letters) } * cos(line.turn * PI.toFloat() / 180) - plot.width * line.slot / 2)
            if (table != null) plot.l = max(plot.l, whole.l + table.left)
            if (!fixed) {
                // The first and last words may stick out.
                if (plot.t == whole.t) plot.t += pen.line(base) / 2
                for ((line, _) in axes) if (!line.upright && line.scale != null && line.size > 0 && line.turn == 0) plot.r = min(plot.r, whole.r + 4 - pen.width(label(line.r, line.scale!!.marks.last(), line.format), line.letters) / 2)
                if (plot.r == whole.r) plot.r -= 6
                if (plot.r - plot.l < whole.width * 0.2f) { plot.l = whole.l + whole.width * 0.4f; plot.r = max(plot.r, plot.l + whole.width * 0.3f) }
                if (plot.b - plot.t < whole.height * 0.2f) plot.b = min(whole.b, plot.t + whole.height * 0.4f)
            }
        }

        fun px(line: Line, part: Float) = if (line.upright) plot.b - part * plot.height else plot.l + part * plot.width

        if (chart.plotGround != null) draw(Route().rect(plot.l, plot.t, plot.r, plot.b), chart.plotGround, null)
        // Lines behind everything.
        for ((line, x) in axes) {
            val r = line.r ?: continue
            fun mark(part: Float, s: Stroke) { if (part in -0.001f..1.001f) px(line, part).let { p -> if (line.upright) straight(plot.l, p, plot.r, p, s) else straight(p, plot.t, p, plot.b, s) } }
            val sc = line.scale
            r.smallGrid?.let { s -> if (sc != null) sc.smallMarks.take(300).forEach { mark(sc.at(it), s) } }
            r.grid?.let { s -> if (sc != null) sc.marks.forEach { mark(sc.at(it), s) } else places(line).forEach { mark(it, s) } }
        }
        if (chart.plotEdge != null) draw(Route().rect(plot.l, plot.t, plot.r, plot.b), null, thin(chart.plotEdge))

        val tags = ArrayList<() -> Unit>()
        fun drawAxis(line: Line, x: Boolean) {
            val r = line.r ?: return
            if (r.hidden) return
            val sys = systems.first { (if (x) it.x else it.y) === line }
            val other = if (x) sys.y else sys.x
            val osc = other.scale
            val upright = line.upright
            val part = if (osc != null) osc.at(when (r.meets) { "max" -> osc.most; "min" -> osc.least; else -> (r.meetsAt ?: if (osc.log != null) osc.least else 0.0).coerceIn(osc.least, osc.most) })
            else {
                val at = when (r.meets) { "max" -> 1f; "min" -> 0f; else -> r.meetsAt?.let { v -> if (other.days != null) null else ((v - 1) / (if (other.between) other.n else other.n - 1).coerceAtLeast(1)).toFloat().coerceIn(0f, 1f) } ?: 0f }
                if (other.r?.reversed == true) 1 - at else at
            }
            val at = px(other, part)
            if (upright) straight(at, plot.t, at, plot.b, r.line) else straight(plot.l, at, plot.r, at, r.line)
            // On which side of the line the marks and words are.
            val side = side(line, x)
            val out = when (side) { 'l', 't' -> -1f; else -> 1f }
            val nextTo = r.words == "nextTo"
            fun tick(p: Float, kind: String, length: Float) {
                if (kind == "none" || r.line == null || p !in -0.001f..1.001f) return
                val from = if (kind == "out") 0f else -length * out
                val to = if (kind == "in") 0f else length * out
                val q = px(line, p)
                if (upright) straight(at + from, q, at + to, q, r.line) else straight(q, at + from, q, at + to, r.line)
            }
            val sc = line.scale
            if (sc != null) { if (r.smallTicks != "none") sc.smallMarks.take(300).forEach { tick(sc.at(it), r.smallTicks, 3f) }; sc.marks.forEach { tick(sc.at(it), r.ticks, 5f) } }
            else places(line).forEachIndexed { i, p -> if (i % (r.everyMark ?: line.every).coerceAtLeast(1) == 0) tick(p, r.ticks, 5f) }

            val l = ink(line.letters)
            val from = (if (nextTo) at else when (side) { 'l' -> plot.l; 'r' -> plot.r; 't' -> plot.t; else -> plot.b }) + 5 * out
            fun word(p: Float, lines: List<String>) {
                if (p !in -0.001f..1.001f || lines.isEmpty()) return
                val q = px(line, p)
                if (upright) {
                    var y = q - lines.size * pen.line(l) / 2 + pen.rise(l) + (pen.line(l) - pen.rise(l) - pen.depth(l)) / 2
                    for (s in lines) { pen.write(s, if (out < 0) from - 1 - pen.width(s, l) else from + 1, y, l); y += pen.line(l) }
                } else if (line.turn == 0) centred(lines, q, if (out > 0) from else from - lines.size * pen.line(l), l)
                else if (line.turn == Look.STACKED) lines[0].take(20).forEachIndexed { i, c -> centred(listOf(c.toString()), q, from + i * pen.line(l), l) }
                else turned(lines[0], q, from + (if (abs(line.turn) == 90) 0f else 4f) * out, l, line.turn.toFloat(), (line.turn > 0) == (out > 0))
            }
            if (r.words != "none" && (!x || table == null)) {
                if (sc != null) for (m in sc.marks) word(sc.at(m), listOf(label(r, m, line.format)))
                else if (line.days != null) dates(line, plot.width.takeIf { !upright } ?: plot.height, upright) { p, s -> word(p, listOf(s)) }
                else for (i in 0 until line.n step line.every.coerceAtLeast(1)) word(line.at(i.toDouble()), line.wrapped.getOrNull(i).orEmpty())
                if (!upright && sc == null) levels(line, from + (line.size - 5 - levels(line).size * pen.line(l)), l) { px(line, it) }
            }
            r.title?.let { t ->
                val a = axisTitle(t, upright, if (upright) whole.height else whole.width)
                val high = a.lines.size * pen.line(a.letters)
                val tl = ink(a.letters)
                if (t.place != null) { if (upright && a.turn != 0) a.lines.forEachIndexed { i, s -> pen.write(s, t.place[0] * w + pen.rise(tl) + i * pen.line(tl), t.place[1] * h + pen.width(s, tl), tl, a.turn.toFloat()) } else centred(a.lines, t.place[0] * w + a.lines.maxOf { pen.width(it, tl) } / 2, t.place[1] * h, tl) }
                else if (upright) {
                    val edge = if (out < 0) plot.l - line.size - 4 - high else plot.r + line.size + 4
                    if (a.turn != 0) a.lines.forEachIndexed { i, s -> if (a.turn > 0) pen.write(s, edge + pen.rise(tl) + i * pen.line(tl), plot.cy + pen.width(s, tl) / 2, tl, 90f) else pen.write(s, edge + high - pen.rise(tl) - i * pen.line(tl), plot.cy - pen.width(s, tl) / 2, tl, -90f) }
                    else (a.wide(true) / 2).let { half -> centred(a.lines, if (out < 0) plot.l - line.size - 4 - half else edge + half, plot.cy - high / 2, tl) }
                } else centred(a.lines, plot.cx, if (out > 0) plot.b + line.size + 3 else plot.t - line.size - 3 - high, tl)
            }
            r.unitName?.let { u ->
                val ul = l.copy(bold = true)
                if (upright) pen.write(u, if (out < 0) plot.l - line.size - pen.depth(ul) - 2 else plot.r + line.size + pen.line(ul), plot.t + pen.width(u, ul), ul, 90f)
                else pen.write(u, plot.r - pen.width(u, ul), plot.b + line.size + pen.rise(ul), ul)
            }
        }

        // Signs at the very edge are not cut in two.
        val edge = ArrayList<() -> Unit>()
        val order = listOf(Kind.AREA, Kind.COLUMN, Kind.BAR, Kind.LINE, Kind.SCATTER, Kind.BUBBLE)
        pen.within(plot.l - 1, plot.t - 1, plot.r + 1, plot.b + 1) {
            for (s in systems) for (g in s.groups.sortedBy { order.indexOf(it.kind) }) {
                val xs = s.x
                val ys = s.y.scale!!
                fun y(v: Double) = if (s.lying) plot.l + ys.at(v) * plot.width else plot.b - ys.at(v) * plot.height
                fun x(series: Series, i: Int): Float? = when {
                    xs.scale != null -> (if (series.isNumbered) series.places.getOrNull(0)?.getOrNull(i) as? Double else i + 1.0)?.let { v -> plot.l + xs.scale!!.at(v) * plot.width }
                    xs.days != null -> (day(series, i) ?: day(s.groups.flatMap { it.series }.firstOrNull { it.places.isNotEmpty() }, i))?.let { px(xs, xs.at(it)) }
                    else -> px(xs, xs.at(i.toDouble()))
                }
                when (g.kind) {
                    Kind.COLUMN, Kind.BAR -> bars(g, s.groups, xs, plot, s.lying, ::x, ::y, ys, tags)
                    Kind.AREA -> areas(g, xs.n, ::x, ::y, ys, tags)
                    Kind.LINE, Kind.SCATTER -> lines(g, if (s.free) 0 else xs.n, plot, ::x, ::y, ys, tags, edge)
                    Kind.BUBBLE -> bubbles(g, plot, ::x, ::y, tags)
                    else -> Unit
                }
                for (series in g.series) { errors(series, ::x, ::y, xs, plot, s.lying, g); trends(series, xs, plot, ::x, ::y, s.lying, tags) }
            }
        }
        for ((line, x) in axes.reversed()) drawAxis(line, x)
        edge.forEach { it() }
        table?.let { draw(it, plot, systems.first().x.labels) }
        tags.forEach { it() }
    }

    private class Rows(val table: Chart.Table, val names: List<Entry>, val left: Float, val high: Float, val key: Float)

    private fun rows(t: Chart.Table): Rows {
        val names = chart.groups.flatMap { g -> g.series.map { Entry(it.shownName, g, it, null) } }
        val key = if (!t.keys) 0f else t.letters.size * Pen.PX * if (names.any { it.group.kind == Kind.LINE }) 1.8f else 0.75f
        return Rows(t, names, (names.maxOfOrNull { pen.width(it.text, t.letters) } ?: 0f).coerceAtMost(w * 0.3f) + key + 12, pen.line(t.letters) * 1.15f, key)
    }

    private fun draw(rows: Rows, plot: Rect, places: List<String>) {
        val t = rows.table
        val l = ink(t.letters)
        val n = places.size.coerceAtLeast(1)
        val slot = plot.width / n
        val left = plot.l - rows.left
        val bottom = plot.b + rows.high * (rows.names.size + 1)
        for (i in places.indices) centred(listOf(cut(places[i].replace('\n', ' '), l, slot - 3)), plot.l + slot * (i + 0.5f), plot.b + rows.high * 0.07f, l)
        rows.names.forEachIndexed { k, e ->
            val y = plot.b + rows.high * (k + 1)
            if (rows.key > 0) key(e, left + 4, y + rows.high / 2, rows.key, t.letters.size * Pen.PX * 0.6f)
            pen.write(cut(e.text, l, rows.left - rows.key - 10), left + rows.key + 8, y + rows.high * 0.07f + pen.rise(l) + (pen.line(l) - pen.rise(l) - pen.depth(l)) / 2, l)
            for (i in places.indices) e.series.values.getOrNull(i)?.let { v -> centred(listOf(cut(shown(v, e.series.format), l, slot - 2)), plot.l + slot * (i + 0.5f), y + rows.high * 0.07f, l) }
            if (t.across) straight(left, y, plot.r, y, t.line)
        }
        if (t.down) for (i in 1 until n) (plot.l + slot * i).let { straight(it, plot.b, it, bottom, t.line) }
        if (t.around) {
            straight(left, plot.b + rows.high, left, bottom, t.line)
            straight(left, bottom, plot.r, bottom, t.line)
            for (x in listOf(plot.l, plot.r)) straight(x, plot.b, x, bottom, t.line)
        }
    }


    /** Between which parts of an axis with places the marks are. */
    private fun places(line: Line): List<Float> {
        if (line.days != null) return emptyList()
        val n = line.n.coerceAtMost(2000)
        return (if (line.between) (0..n).map { it / n.coerceAtLeast(1).toFloat() } else (0 until n).map { it / (n - 1).coerceAtLeast(1).toFloat() }).let { l -> if (line.r?.reversed == true) l.map { 1 - it } else l }
    }

    private fun high(texts: List<String>, l: Letters, turn: Int): Float {
        if (turn == Look.STACKED) return texts.maxOf { it.length }.coerceAtMost(20) * pen.line(l)
        val a = abs(turn) * PI.toFloat() / 180
        return (texts.maxOfOrNull { pen.width(it, l) } ?: 0f) * sin(a) + pen.line(l) * cos(a)
    }

    private fun levels(line: Line) = line.groups.flatMap { it.series }.firstOrNull { it.places.isNotEmpty() }?.places.orEmpty().drop(1)

    /** Names of groups of places, with a line between two of them. */
    private fun levels(line: Line, from: Float, l: Letters, px: (Float) -> Float) {
        levels(line).forEachIndexed { k, names ->
            val starts = names.indices.filter { names[it] != null }
            starts.forEachIndexed { j, a ->
                val b = starts.getOrNull(j + 1) ?: line.n
                val (x1, x2) = px(a / line.n.toFloat()) to px(b / line.n.toFloat())
                centred(listOf(cut(names[a].toString(), l, abs(x2 - x1) - 4)), (x1 + x2) / 2, from + k * pen.line(l), l)
                for (x in listOf(x1, x2)) straight(x, from - pen.line(l) * 0.6f, x, from + (k + 1) * pen.line(l), line.r?.line)
            }
        }
    }

    /** The turn for dates of which the author wants more than there is room for. */
    private fun crowded(line: Line, along: Float): Int? {
        val step = (line.r?.step ?: return null).takeIf { it > 0 && line.r.turn == null } ?: return null
        val n = (line.days!![1] - line.days!![0]) / line.unitDays / step + 1
        val wide = line.labels.maxOf { pen.width(it, line.letters) }
        return if (n * wide * 1.1 <= along) null else if (n * pen.line(line.letters) * 1.4 <= along) 45 else 90
    }

    /** Words for dates: as many as fit, at whole months or years when they are far apart. */
    private fun dates(line: Line, length: Float, upright: Boolean, word: (Float, String) -> Unit) {
        val (a, b) = line.days!!
        val named = line.groups.flatMap { it.series }.firstOrNull { it.places.isNotEmpty() }
        val f = line.r?.format ?: named?.placeFormat ?: NumberFormats.GENERAL
        val wide = if (upright || line.turn != 0) pen.line(line.letters) * 1.1f else max(pen.width(shown(a, f), line.letters), pen.width(shown(b, f), line.letters)) * 1.25f
        val most = (length / wide).toInt().coerceAtLeast(1)
        val unit = line.unitDays
        val own = line.r?.step
        val steps = if (unit == 1.0) doubleArrayOf(1.0, 2.0, 3.0, 7.0, 14.0, 31.0, 61.0, 92.0, 183.0, 366.0, 731.0, 1827.0, 3653.0) else doubleArrayOf(1.0, 2.0, 3.0, 6.0, 12.0, 24.0, 60.0, 120.0)
        val step = own ?: steps.firstOrNull { ((b - a) / unit + 1) / it <= most } ?: ((b - a) / unit / most)
        if (step <= 0) return
        val by = if (own != null) 0 else if (unit > 1 || step > 20) (if (unit == 365.0) step * 12 else if (unit == 30.0) step else Math.rint(step / 30.4)).toInt() else 0
        var v = a
        var k = 0
        while (v <= b + 1e-6 && k++ < 500) {
            word(line.at(v), shown(v, f))
            v = if (by > 0) NumberFormats.addMonths(a, k * by) else a + k * step * unit
        }
    }

    private inner class AxisTitle(val lines: List<String>, val letters: Letters, val turn: Int) {
        /** How much room it takes beside the axis. */
        fun wide(upright: Boolean) = if (upright && turn == 0) lines.maxOf { pen.width(it, letters) } else lines.size * pen.line(letters)
    }

    private fun axisTitle(t: Chart.Title, upright: Boolean, room: Float): AxisTitle {
        val l = t.words.lines.flatMap { it.pieces }.maxBy { it.second.size }.second
        // Without a word about it, one beside an upright axis is turned.
        val turn = if (!upright) 0 else t.turn?.let { if (it > 0) 90 else if (it < 0) -90 else 0 } ?: 90
        return AxisTitle(wrap(t.words.text, l, if (upright && turn == 0) w * 0.2f else room), l, turn)
    }

    private fun part(s: Series, i: Int) = s.points[i] ?: s.look

    private fun mark(s: Series, i: Int, x: Float, y: Float, box: FloatArray?) {
        marks += Mark(all.indexOf(s), i, x, y, box)
    }

    private fun isNow(s: Series, i: Int) = now != null && now.point == i && all.getOrNull(now.series) === s

    private fun bars(g: Group, together: List<Group>, xs: Line, plot: Rect, lying: Boolean, x: (Series, Int) -> Float?, y: (Double) -> Float, scale: Scale, tags: MutableList<() -> Unit>) {
        val same = together.filter { it.kind == g.kind }
        val k = same.sumOf { if (it.stacking == Stacking.NONE) it.series.size else 1 }.coerceAtLeast(1)
        val before = same.takeWhile { it !== g }.sumOf { if (it.stacking == Stacking.NONE) it.series.size else 1 }
        val over = if (g.stacking == Stacking.NONE) g.overlap / 100f else 0f
        val slot = (if (lying) plot.height else plot.width) * xs.slot
        val wide = (slot / (k - (k - 1) * over + g.gap / 100f)).coerceAtLeast(0.6f)
        val group = wide * (k - (k - 1) * over)
        val backwards = (xs.r?.reversed == true) != lying
        val piles = stacks(g, xs.n)
        g.series.forEachIndexed { j, s ->
            val n = before + if (g.stacking == Stacking.NONE) j else 0
            val from = if (backwards) group / 2 - wide - n * wide * (1 - over) else -group / 2 + n * wide * (1 - over)
            for (i in 0 until xs.n) {
                val (low, high) = piles[j][i] ?: continue
                val c = (x(s, i) ?: continue) + from
                val a = y(if (low == 0.0) scale.zero.coerceIn(min(0.0, scale.zero), max(0.0, scale.zero)) else low)
                val b = y(high)
                val r = if (lying) Rect(min(a, b), c, max(a, b), c + wide) else Rect(c, min(a, b), c + wide, max(a, b))
                val p = part(s, i)
                val fill = if (high < low && s.negative != null) s.negative else p.fill
                pen.draw(Route().rect(r.l, r.t, r.r, r.b), fill, p.line, floatArrayOf(r.l, r.t, r.r, r.b))
                if (isNow(s, i)) pen.draw(Route().rect(r.l, r.t, r.r, r.b), null, Stroke(tones.ink(Styles.BLACK, paper), 2.5f))
                mark(s, i, if (lying) b else r.cx, if (lying) r.cy else b, floatArrayOf(r.l, r.t, r.r, r.b))
                val t = s.tags?.at(i) ?: continue
                val where = t.where ?: if (g.stacking == Stacking.NONE) "outEnd" else "ctr"
                tags += { tag(t, s, i, s.values[i], null) { tw, th ->
                    val up = high >= low != (lying && a > b) || high == low
                    if (lying) {
                        val sign = if (b >= a) 1 else -1
                        val tx = when (where) { "ctr" -> r.cx; "inEnd" -> b - sign * (tw / 2 + 3); "inBase" -> a + sign * (tw / 2 + 3); else -> b + sign * (tw / 2 + 4) }
                        Triple(tx, r.cy - th / 2, if (where == "outEnd") null else fill)
                    } else {
                        val sign = if (b <= a) -1 else 1
                        val ty = when (where) { "ctr" -> r.cy - th / 2; "inEnd" -> if (sign < 0) r.t + 2 else r.b - th - 2; "inBase" -> if (sign < 0) r.b - th - 2 else r.t + 2; else -> if (sign < 0 && up) r.t - th - 1 else r.b + 1 }
                        Triple(r.cx, ty, if (where == "outEnd") null else fill)
                    }
                } }
            }
        }
    }

    private fun areas(g: Group, n: Int, x: (Series, Int) -> Float?, y: (Double) -> Float, scale: Scale, tags: MutableList<() -> Unit>) {
        val piles = stacks(g, n)
        // Of those that stand before each other the first one is the furthest.
        g.series.forEachIndexed { j, s ->
            val top = ArrayList<Pair<Float, Float>>()
            val low = ArrayList<Pair<Float, Float>>()
            for (i in 0 until n) {
                val p = piles[j][i] ?: if (chart.gaps == Gaps.SPAN) continue else 0.0 to 0.0
                val px = x(s, i) ?: continue
                top += px to y(p.second.coerceAtLeast(if (scale.log != null) scale.least else -Double.MAX_VALUE))
                low += px to y(if (p.first == 0.0) scale.zero else p.first)
                if (piles[j][i] != null) mark(s, i, px, top.last().second, null)
                s.tags?.at(i)?.let { t -> val mid = (top.last().second + low.last().second) / 2; tags += { tag(t, s, i, s.values.getOrNull(i), null) { _, th -> Triple(px, mid - th / 2, s.look.fill) } } }
            }
            if (top.isEmpty()) return@forEachIndexed
            val r = Route()
            top.forEach { r.line(it.first, it.second) }
            low.reversed().forEach { r.line(it.first, it.second) }
            pen.draw(r.close(), s.look.fill, s.look.line)
            g.drops?.let { d -> if (j == g.series.lastIndex) top.forEachIndexed { i, (px, py) -> straight(px, py, px, low[i].second, d) } }
            now?.takeIf { all.getOrNull(it.series) === s }?.let { m -> top.getOrNull(m.point)?.let { (px, py) -> ring(px, py, s.look.fill?.colour) } }
        }
    }

    private fun ring(x: Float, y: Float, colour: Int?) = pen.draw(Route().ellipse(x - 6, y - 6, x + 6, y + 6), Ground(colour ?: Styles.BLACK), Stroke(tones.ink(Styles.BLACK, paper), 2.5f))

    private fun lines(g: Group, n: Int, plot: Rect, x: (Series, Int) -> Float?, y: (Double) -> Float, scale: Scale, tags: MutableList<() -> Unit>, edge: ArrayList<() -> Unit>) {
        val piles = stacks(g, max(n, count(g.series)))
        val size = piles.firstOrNull()?.size ?: return
        fun value(j: Int, i: Int): Double? = piles[j][i]?.second?.takeIf { scale.log == null || it > 0 }
        for (i in 0 until size) {
            val known = g.series.indices.mapNotNull { value(it, i) }
            if (known.isEmpty()) continue
            val px = x(g.series[0], i) ?: continue
            g.drops?.let { straight(px, y(known.max()), px, y(scale.zero), it) }
            g.spans?.let { straight(px, y(known.max()), px, y(known.min()), it) }
        }
        g.steps?.let { st ->
            val wide = plot.width / size.coerceAtLeast(1) / (1 + st.gap / 100f)
            for (i in 0 until size) {
                val a = value(0, i) ?: continue
                val b = value(g.series.lastIndex, i) ?: continue
                val px = x(g.series[0], i) ?: continue
                val p = if (b >= a) st.up else st.down
                draw(Route().rect(px - wide / 2, min(y(a), y(b)), px + wide / 2, max(y(a), y(b))), p.fill, thin(p.line))
            }
        }
        g.series.forEachIndexed { j, s ->
            val runs = ArrayList<ArrayList<Pair<Int, Pair<Float, Float>>>>()
            runs += ArrayList<Pair<Int, Pair<Float, Float>>>()
            for (i in 0 until size) {
                if (i >= s.values.size && chart.gaps != Gaps.ZERO) break
                val v = value(j, i) ?: if (chart.gaps == Gaps.ZERO && i < s.values.size && scale.log == null) 0.0 else { if (chart.gaps == Gaps.GAP) runs += ArrayList<Pair<Int, Pair<Float, Float>>>(); continue }
                val px = x(s, i) ?: continue
                runs.last() += i to (px to y(v))
            }
            for (run in runs) {
                if (run.size < 2) continue
                val at = run.map { it.second }
                if (s.points.isEmpty()) s.look.line?.let { l -> val r = Route().move(at[0].first, at[0].second); if (s.smooth) Route.smooth(r, at) else for (k in 1 until at.size) r.line(at[k].first, at[k].second); pen.draw(r, null, l) }
                else for (k in 1 until at.size) part(s, run[k].first).line?.let { l -> pen.draw(Route().move(at[k - 1].first, at[k - 1].second).line(at[k].first, at[k].second), null, l) }
            }
            for (run in runs) for ((i, at) in run) {
                (if (i in s.markers) s.markers[i] else s.marker)?.let { m ->
                    val half = m.size / 2 + 1
                    val inside = at.first in plot.l - 1..plot.r + 1 && at.second in plot.t - 1..plot.b + 1
                    if (inside && (at.first - half < plot.l || at.first + half > plot.r || at.second - half < plot.t || at.second + half > plot.b)) edge += { sign(m, at.first, at.second) } else sign(m, at.first, at.second)
                }
                if (piles[j][i] != null) mark(s, i, at.first, at.second, null)
                if (isNow(s, i)) ring(at.first, at.second, s.look.line?.colour ?: s.marker?.fill?.colour)
                val t = s.tags?.at(i) ?: continue
                tags += { tag(t, s, i, s.values.getOrNull(i), null) { tw, th -> beside(t.where ?: "r", at.first, at.second, tw, th, (s.marker?.size ?: 4f) / 2 + 3) } }
            }
        }
    }

    private fun beside(where: String, x: Float, y: Float, tw: Float, th: Float, gap: Float): Triple<Float, Float, Ground?> = when (where) {
        "t" -> Triple(x, y - gap - th, null)
        "b" -> Triple(x, y + gap, null)
        "l" -> Triple(x - gap - tw / 2, y - th / 2, null)
        "ctr" -> Triple(x, y - th / 2, null)
        else -> Triple(x + gap + tw / 2, y - th / 2, null)
    }

    private fun bubbles(g: Group, plot: Rect, x: (Series, Int) -> Float?, y: (Double) -> Float, tags: MutableList<() -> Unit>) {
        val most = g.series.maxOfOrNull { s -> s.sizes.maxOfOrNull { abs(it ?: 0.0) } ?: 0.0 }?.takeIf { it > 0 } ?: 1.0
        val full = min(plot.width, plot.height) * 0.125f * g.scale / 100
        for (s in g.series) for ((i, v) in s.values.withIndex()) {
            val size = s.sizes.getOrNull(i) ?: if (s.sizes.isEmpty()) 1.0 else continue
            if (v == null || size <= 0) continue
            val px = x(s, i) ?: continue
            val py = y(v)
            val r = full * (size / most).let { if (g.byWidth) it else sqrt(it) }.toFloat()
            val p = part(s, i)
            pen.draw(Route().ellipse(px - r, py - r, px + r, py + r), p.fill, if (isNow(s, i)) Stroke(tones.ink(Styles.BLACK, paper), 2.5f) else p.line)
            mark(s, i, px, py, floatArrayOf(px - r, py - r, px + r, py + r))
            s.tags?.at(i)?.let { t -> tags += { tag(t, s, i, v, null) { tw, th -> beside(t.where ?: "r", px, py, tw, th, if (t.where == "ctr") 0f else r + 2) } } }
        }
    }

    private fun errors(s: Series, x: (Series, Int) -> Float?, y: (Double) -> Float, xs: Line, plot: Rect, lying: Boolean, g: Group) {
        if (g.stacking == Stacking.PERCENT) return
        val piles = if (g.stacking == Stacking.STACKED) stacks(g, max(xs.n, count(g.series)))[g.series.indexOf(s)] else null
        for (e in s.errors) for ((i, own) in s.values.withIndex()) {
            val v = piles?.getOrNull(i)?.second ?: own ?: continue
            val px = x(s, i) ?: continue
            for ((sign, by) in listOf(1 to e.plus.getOrNull(i), -1 to e.minus.getOrNull(i))) {
                if (by == null || by == 0.0) continue
                val caps = if (e.caps) 4f else 0f
                // The bar itself says where its middle is.
                val bar = marks.lastOrNull { it.point == i && all.getOrNull(it.series) === s }?.box
                if (e.upright || xs.scale == null) {
                    val a = y(v)
                    val b = y(v + sign * by)
                    val at = if (bar != null && g.kind != Kind.BUBBLE) (if (lying) (bar[1] + bar[3]) / 2 else (bar[0] + bar[2]) / 2) else px
                    if (lying) { straight(a, at, b, at, e.line); straight(b, at - caps, b, at + caps, e.line) } else { straight(at, a, at, b, e.line); straight(at - caps, b, at + caps, b, e.line) }
                } else {
                    val own = (if (s.isNumbered) s.places[0].getOrNull(i) as? Double else i + 1.0) ?: continue
                    val b = plot.l + xs.scale!!.at(own + sign * by) * plot.width
                    straight(px, y(v), b, y(v), e.line); straight(b, y(v) - caps, b, y(v) + caps, e.line)
                }
            }
        }
    }

    private fun trends(s: Series, xs: Line, plot: Rect, x: (Series, Int) -> Float?, y: (Double) -> Float, lying: Boolean, tags: MutableList<() -> Unit>) {
        for (t in s.trends) {
            val known = s.values.indices.mapNotNull { i -> s.values[i]?.let { v -> (if (xs.scale != null && s.isNumbered) s.places[0].getOrNull(i) as? Double else if (xs.days != null) day(s, i) else i + 1.0)?.let { it to v } } }
            if (known.size < 2) continue
            fun px(v: Double): Float = xs.scale?.let { plot.l + it.at(v) * plot.width } ?: xs.at(if (xs.days != null) v else v - 1).let { if (lying) plot.b - it * plot.height else plot.l + it * plot.width }
            val at = ArrayList<Pair<Float, Float>>()
            var fit: Fit? = null
            if (t.kind == "movingAvg") for (i in t.period - 1 until known.size) at += px(known[i].first) to y(known.subList(i - t.period + 1, i + 1).sumOf { it.second } / t.period) else {
                fit = Fit.of(t, known.map { it.first }, known.map { it.second }) ?: continue
                val a = known.minOf { it.first } - t.backward
                val b = known.maxOf { it.first } + t.forward
                for (k in 0..60) { val v = a + (b - a) * k / 60; val f = fit.at(v); if (f.isFinite()) at += px(v) to y(f) }
            }
            if (at.size < 2) continue
            val r = Route()
            at.forEach { (a, b) -> if (lying) r.line(b, a) else r.line(a, b) }
            pen.draw(r, null, thin(t.line))
            val f = fit ?: continue
            if (!t.equation && !t.fit) continue
            val words = listOfNotNull(f.text.takeIf { t.equation }, "R² = ${NumberFormats(java.util.Locale.ROOT).show(f.share, "0.####").text.trimEnd('.')}".takeIf { t.fit })
            tags += {
                val l = ink(t.letters)
                val wide = words.maxOf { pen.width(it, l) }
                val (ex, ey) = at.last().let { (a, b) -> if (lying) b to a else a to b }
                centred(words, (ex - wide / 2).coerceIn(plot.l + wide / 2, max(plot.l + wide / 2, plot.r - wide / 2)), (ey - words.size * pen.line(l) - 6).coerceIn(plot.t, max(plot.t, plot.b - words.size * pen.line(l))), l)
            }
        }
    }

    private fun own(t: Tag) = t.words?.lines?.firstNotNullOfOrNull { it.pieces.firstOrNull() }?.second ?: t.letters

    private fun words(t: Tag, s: Series, i: Int, value: Double?, share: Double?, room: Float = w * 0.3f): List<String>? {
        val format = t.format ?: s.format
        val text = t.words?.text ?: listOfNotNull(
            s.shownName.takeIf { t.series }, (place(s, i).ifEmpty { (i + 1).toString() }).takeIf { t.place }, value?.let { shown(it, format) }?.takeIf { t.value },
            s.sizes.getOrNull(i)?.takeIf { t.size }?.let { shown(it, NumberFormats.GENERAL) }, share?.takeIf { t.percent }?.let { shown(it, if (t.format != null && '%' in t.format) t.format else "0%") },
        ).joinToString(t.between)
        return if (text.isBlank() || value == null) null else text.split('\n').flatMap { wrap(it, own(t), room) }
    }

    private var tagged = 0

    /** What stands beside a point. [where] finds the middle and the upper edge for its size, and what is below it. */
    private fun tag(t: Tag, s: Series, i: Int, value: Double?, share: Double?, room: Float = w * 0.3f, from: Pair<Float, Float>? = null, where: (Float, Float) -> Triple<Float, Float, Ground?>) {
        // So many could not be read anyway.
        if (tagged++ >= MOST_TAGS) return
        val own = own(t)
        val lines = words(t, s, i, value, share, room) ?: return
        val key = if (t.key) own.size else 0f
        val wide = lines.maxOf { pen.width(it, own) } + key * 1.4f
        val high = lines.size * pen.line(own)
        val upright = abs(t.turn) in 60..90
        var (cx, top, below) = where(if (upright) high else wide, if (upright) wide else high)
        t.moved?.let { m -> if (t.placed) { cx = m[0] * w + wide / 2; top = m[1] * h } else { cx += m[0] * w; top += m[1] * h }; below = null }
        cx = cx.coerceIn(min(wide / 2 + 1, w / 2), max(w - wide / 2 - 1, w / 2))
        top = top.coerceIn(0f, max(0f, h - high))
        // One that was moved away is tied to its slice.
        if (t.moved != null && from != null) {
            val x = from.first.coerceIn(cx - wide / 2 - 2, cx + wide / 2 + 2)
            val y = from.second.coerceIn(top, top + high)
            if (hypot(x - from.first, y - from.second) > high / lines.size) straight(from.first, from.second, x, y, Stroke(Inks.GREY))
        }
        if (t.ground != null || t.edge != null) draw(Route().rect(cx - wide / 2 - 4, top - 1, cx + wide / 2 + 4, top + high + 1), t.ground, thin(t.edge))
        val ground = t.ground?.let { tones.ground(it.colour) } ?: below?.colour ?: paper
        val l = ink(own, ground)
        if (upright) return turned(lines.joinToString(" "), cx, if (t.turn > 0) top + wide else top, l, if (t.turn > 0) 90f else -90f, false)
        if (t.key) (s.points[i] ?: s.look).let { p -> val y = top + high / 2; pen.draw(Route().rect(cx - wide / 2, y - key / 2, cx - wide / 2 + key, y + key / 2), p.fill ?: p.line?.let { Ground(it.colour) }, null) }
        centred(lines, cx + key * 0.7f, top, l)
    }

    // ---- Round ones ---------------------------------------------------------------------------

    private fun round(plot: Rect) {
        val g = chart.groups.first { it.kind == Kind.PIE || it.kind == Kind.RING }
        val rings = if (g.kind == Kind.PIE) g.series.take(1) else g.series
        if (rings.isEmpty()) return
        val outside = g.kind == Kind.PIE && rings[0].tags?.let { t -> (listOf(t.all) + t.own.values).any { it != null && it.where in setOf(null, "bestFit", "outEnd") } } == true
        val sums = rings.associateWith { s -> s.values.sumOf { abs(it ?: 0.0) } }
        fun share(s: Series, i: Int) = sums.getValue(s).let { if (it > 0) abs(s.values[i] ?: 0.0) / it else 0.0 }
        // Words beside the slices need room around them.
        val beside = if (!outside) 0f to 0f else rings[0].let { s -> s.values.indices.mapNotNull { i -> s.tags?.at(i)?.let { t -> words(t, s, i, s.values[i], share(s, i))?.let { lines -> lines.maxOf { pen.width(it, t.letters) } to lines.size * pen.line(t.letters) } } }.let { l -> (l.maxOfOrNull { it.first } ?: 0f) to (l.maxOfOrNull { it.second } ?: 0f) } }
        val apart = rings.maxOf { s -> max(s.apartAll, s.apart.values.maxOrNull() ?: 0) } / 100f
        val half = min(plot.width, plot.height) / 2
        // Whoever has given the pie a place wants it as large as that place.
        val most = if (outside && chart.plotPlace == null) min(plot.width / 2 - beside.first - 8, plot.height / 2 - beside.second - 6).coerceIn(half * 0.5f, half * 0.96f) else half * 0.96f
        val radius = most / (1 + apart)
        val inner = if (g.kind == Kind.PIE) 0f else radius * g.hole / 100
        val thick = (radius - inner) / rings.size
        val later = ArrayList<() -> Unit>()
        val spots = if (outside) beside(rings[0], plot, radius, g.turn) else emptyMap()
        rings.forEachIndexed { k, s ->
            val values = s.values.map { abs(it ?: 0.0) }
            val sum = values.sum()
            if (sum <= 0) return@forEachIndexed
            var angle = -90f + g.turn
            val a = inner + k * thick
            val b = a + thick
            for ((i, v) in values.withIndex()) {
                val sweep = (v / sum * 360).toFloat()
                val mid = (angle + sweep / 2) * PI.toFloat() / 180
                // Of rings only the outermost one comes apart.
                val away = if (k < rings.lastIndex) 0f else radius * (s.apart[i] ?: s.apartAll) / 100
                val cx = plot.cx + cos(mid) * away
                val cy = plot.cy + sin(mid) * away
                if (v > 0) {
                    val p = part(s, i)
                    val r = Route()
                    if (sweep >= 359.99f) { r.ellipse(cx - b, cy - b, cx + b, cy + b); if (a > 0) r.arc(cx, cy, a, a, 360f, -360f, true).close() }
                    else if (a > 0) r.arc(cx, cy, b, b, angle, sweep, true).arc(cx, cy, a, a, angle + sweep, -sweep).close()
                    else r.move(cx, cy).arc(cx, cy, b, b, angle, sweep).close()
                    pen.draw(r, p.fill, p.line, floatArrayOf(cx - b, cy - b, cx + b, cy + b))
                    if (isNow(s, i)) later += { pen.draw(r, null, Stroke(tones.ink(Styles.BLACK, paper), 3f)) }
                    marks += Mark(all.indexOf(s), i, cx + cos(mid) * (a + b) / 2, cy + sin(mid) * (a + b) / 2, floatArrayOf(angle, sweep, a, b, cx, cy))
                }
                s.tags?.at(i)?.let { t ->
                    // Of a ring, words may be as wide as the piece they stand in.
                    val own = if (g.kind == Kind.RING) max(24f, max(thick, (a + b) / 2 * sweep * PI.toFloat() / 180 * abs(sin(mid))) * 0.95f).coerceAtMost(w * 0.3f) else w * 0.3f
                    later += { tag(t, s, i, s.values[i], v / sum, own, (cx + cos(mid) * b to cy + sin(mid) * b).takeIf { v > 0 && g.kind == Kind.PIE }) { tw, th ->
                        val room = b * sweep * PI.toFloat() / 180 * 0.7f
                        val where = if (g.kind == Kind.RING) "ctr" else (t.where ?: "bestFit").let { if (it == "bestFit") (if (min(room, b * 0.8f) >= tw && b * 0.35f > th && sweep > 20) "inEnd" else "outEnd") else it }
                        val at = when (where) { "ctr" -> (a + b) / 2; "inEnd" -> b - hypot(tw * cos(mid), th * sin(mid)) / 2 - 5; "inBase" -> b * 0.35f; else -> b + 5 + hypot(tw * cos(mid), th * sin(mid)) / 2 }
                        spots[i]?.takeIf { where == "outEnd" }?.let { (x, y) ->
                            if (t.moved == null && hypot(x - cx - cos(mid) * at, y - cy - sin(mid) * at) > th) straight(cx + cos(mid) * b, cy + sin(mid) * b, x + if (x > cx) -tw / 2 - 1 else tw / 2 + 1, y, Stroke(Inks.GREY))
                            return@tag Triple(x, y - th / 2, null)
                        }
                        Triple(cx + cos(mid) * at, cy + sin(mid) * at - th / 2, if (where == "outEnd") null else part(s, i).fill)
                    } }
                }
                angle += sweep
            }
        }
        later.forEach { it() }
    }

    /** Places for the words around a pie, on each side one below the other, so that none lies on another one. */
    private fun beside(s: Series, plot: Rect, radius: Float, turn: Int): Map<Int, Pair<Float, Float>> {
        class Word(val i: Int, val right: Boolean, val wide: Float, val high: Float, val x: Float, var y: Float)
        val sum = s.values.sumOf { abs(it ?: 0.0) }
        if (sum <= 0) return emptyMap()
        var angle = turn - 90.0
        val all = s.values.mapIndexedNotNull { i, v ->
            val part = abs(v ?: 0.0) / sum
            val mid = Math.toRadians(angle + part * 180)
            angle += part * 360
            val t = s.tags?.at(i) ?: return@mapIndexedNotNull null
            val lines = words(t, s, i, v, part) ?: return@mapIndexedNotNull null
            val wide = lines.maxOf { pen.width(it, own(t)) } + if (t.key) own(t).size * 1.4f else 0f
            val high = lines.size * pen.line(own(t))
            val at = radius + 5 + hypot(wide * cos(mid), high * sin(mid)).toFloat() / 2
            Word(i, cos(mid) >= 0, wide, high, (cos(mid) * at).toFloat(), plot.cy + (sin(mid) * at).toFloat())
        }
        for (side in all.groupBy { it.right }.values) {
            val down = side.sortedBy { it.y }
            // A place that somebody has chosen is only that of the pie.
            var top = if (chart.plotPlace != null) min(plot.t, h * 0.15f) else plot.t
            for (o in down) { o.y = max(o.y, top + o.high / 2); top = o.y + o.high / 2 }
            var bottom = if (chart.plotPlace != null) h - 4 else plot.b
            for (o in down.asReversed()) { o.y = min(o.y, bottom - o.high / 2); bottom = o.y - o.high / 2 }
        }
        return all.associate { o ->
            val dy = max(0f, abs(o.y - plot.cy) - o.high / 2)
            val out = max(sqrt(max(0f, (radius + 5) * (radius + 5) - dy * dy)), abs(o.x) - o.wide / 2) + o.wide / 2
            o.i to (plot.cx + (if (o.right) out else -out) to o.y)
        }
    }

    private fun radar(plot: Rect) {
        val groups = chart.groups.filter { it.kind == Kind.RADAR }
        val series = groups.flatMap { it.series }
        val n = count(series)
        if (n < 1) return
        val value = ruler(groups[0].y)
        val names = ruler(groups[0].x)
        val l = names?.letters ?: base
        val texts = List(n) { i -> wrap(series.firstOrNull { it.places.isNotEmpty() }?.let { place(it, i) } ?: (i + 1).toString(), l, plot.width * 0.22f, 2) }
        val shown = names?.hidden != true && names?.words != "none"
        val radius = max(10f, min(plot.width / 2 - (if (shown) texts.maxOf { t -> t.maxOf { pen.width(it, l) } } + 6 else 4f), plot.height / 2 - if (shown) pen.line(l) * 1.4f else 4f))
        val known = series.flatMap { it.values.filterNotNull() }
        val scale = Scale.of(value, known.minOrNull() ?: 0.0, known.maxOrNull() ?: 1.0, (radius / (pen.line(value?.letters ?: base) * 1.2f)).toInt().coerceIn(2, 10))
        fun spot(i: Int, part: Float): Pair<Float, Float> { val a = -PI.toFloat() / 2 + 2 * PI.toFloat() * i / n; return plot.cx + cos(a) * radius * part to plot.cy + sin(a) * radius * part }
        val grid = value?.grid ?: Stroke(Inks.GREY).takeIf { value == null }
        for (m in scale.marks) if (grid != null) Route().let { r -> for (i in 0 until n) spot(i, scale.at(m)).let { r.line(it.first, it.second) }; pen.draw(r.close(), null, thin(grid)) }
        if (value?.hidden != true && value?.line != null) for (i in 0 until n) spot(i, 1f).let { straight(plot.cx, plot.cy, it.first, it.second, value.line) }
        if (shown) for (i in 0 until n) {
            val (x, y) = spot(i, 1f)
            val wide = texts[i].maxOf { pen.width(it, l) }
            val high = texts[i].size * pen.line(l)
            val dx = (x - plot.cx) / radius
            val dy = (y - plot.cy) / radius
            centred(texts[i], x + dx * (wide / 2 + 6), y + dy * (high / 2 + 4) - high / 2, ink(l))
        }
        for (g in groups) for (s in g.series) {
            val r = Route()
            val at = (0 until n).map { i -> s.values.getOrNull(i)?.let { spot(i, scale.at(it).coerceIn(0f, 1f)) } }
            // Where a value is missing the line has a gap.
            if (!g.filled && chart.gaps == Gaps.GAP && at.any { it == null }) for (i in 0 until n) at[i]?.let { p -> at[(i + 1) % n]?.let { q -> r.move(p.first, p.second).line(q.first, q.second) } }
            else { at.forEach { p -> (p ?: (plot.cx to plot.cy)).let { r.line(it.first, it.second) } }; r.close() }
            pen.draw(r, s.look.fill.takeIf { g.filled }, s.look.line)
            at.forEachIndexed { i, p ->
                if (p == null) return@forEachIndexed
                (if (i in s.markers) s.markers[i] else s.marker)?.let { sign(it, p.first, p.second) }
                mark(s, i, p.first, p.second, null)
                if (isNow(s, i)) ring(p.first, p.second, s.look.line?.colour ?: s.look.fill?.colour)
                s.tags?.at(i)?.let { t -> tag(t, s, i, s.values[i], null) { tw, th -> beside(t.where ?: "outEnd", p.first, p.second, tw, th, 5f) } }
            }
        }
        if (value?.hidden != true && value?.words != "none") for (m in scale.marks) {
            val vl = value?.letters ?: base
            val s = label(value, m, format(value, groups[0]))
            pen.write(s, plot.cx - 4 - pen.width(s, vl), plot.cy - radius * scale.at(m) + (pen.rise(vl) - pen.depth(vl)) / 2, ink(vl))
        }
    }

    /** Boxes as large as their values, those that belong together in one. */
    private fun tree(plot: Rect) {
        val s = chart.groups[0].series.firstOrNull() ?: return
        val top = s.places.lastOrNull()?.takeIf { s.places.size > 1 }
        val groups = ArrayList<ArrayList<Int>>()
        for (i in s.values.indices) { if (groups.isEmpty() || top != null && top.getOrNull(i) != null) groups += ArrayList<Int>(); if ((s.values[i] ?: 0.0) > 0) groups.last() += i }
        fun size(i: Int) = s.values[i] ?: 0.0
        val filled = groups.filter { it.isNotEmpty() }
        val t = s.tags?.all
        val l = (t?.letters ?: base).copy(colour = Styles.WHITE)
        for ((g, r) in boxes(filled, plot) { it.sumOf(::size) }) for ((i, b) in boxes(g, r) { size(it) }) {
            val p = part(s, i)
            pen.draw(Route().rect(b.l, b.t, b.r, b.b), p.fill, p.line)
            if (isNow(s, i)) pen.draw(Route().rect(b.l + 1, b.t + 1, b.r - 1, b.b - 1), null, Stroke(tones.ink(Styles.BLACK, paper), 2.5f))
            mark(s, i, b.cx, b.cy, floatArrayOf(b.l, b.t, b.r, b.b))
            if (t == null || b.width < 18 || b.height < pen.line(l)) continue
            val inked = l.copy(colour = tones.ink(l.colour!!, p.fill?.colour ?: paper))
            pen.within(b.l, b.t, b.r, b.b) { wrap(place(s, i) + if (t.value) t.between + shown(s.values[i], s.format) else "", l, b.width - 8, (b.height / pen.line(l)).toInt().coerceIn(1, 4)).forEachIndexed { k, line -> pen.write(line, b.l + 4, b.t + 2 + pen.rise(l) + k * pen.line(l), inked) } }
        }
    }

    /** Shares a box out in rows of boxes that are as square as can be. */
    private fun <T> boxes(all: List<T>, room: Rect, size: (T) -> Double): List<Pair<T, Rect>> {
        val out = ArrayList<Pair<T, Rect>>()
        val rest = ArrayDeque(all.sortedByDescending(size))
        val r = room.copy()
        var left = rest.sumOf(size)
        while (rest.isNotEmpty() && left > 0 && r.width > 0 && r.height > 0) {
            val short = min(r.width, r.height)
            val unit = r.width.toDouble() * r.height / left
            fun worst(row: List<T>): Double { val sum = row.sumOf(size) * unit; return max(short.toDouble() * short * size(row.first()) * unit / (sum * sum), sum * sum / (short.toDouble() * short * size(row.last()) * unit)) }
            val row = arrayListOf(rest.removeFirst())
            while (rest.isNotEmpty() && worst(row + rest.first()) <= worst(row)) row += rest.removeFirst()
            val sum = row.sumOf(size)
            val thick = (sum * unit / short).toFloat()
            var at = if (r.width > r.height) r.t else r.l
            for (x in row) {
                val long = (size(x) / sum * short).toFloat()
                out += x to if (r.width > r.height) Rect(r.l, at, r.l + thick, at + long) else Rect(at, r.t, at + long, r.t + thick)
                at += long
            }
            if (r.width > r.height) r.l += thick else r.t += thick
            left -= sum
        }
        return out
    }

    private fun surfaceScale(g: Group): Scale {
        val known = g.series.flatMap { it.values.filterNotNull() }
        return Scale.of(chart.axes.firstOrNull { it.kind == Ruler.Kind.VALUES }, known.minOrNull() ?: 0.0, known.maxOrNull() ?: 1.0, 6)
    }

    /** A surface as it is seen from above, with a colour for each height. */
    private fun surface(plot: Rect) {
        val g = chart.groups.first { it.kind == Kind.SURFACE }
        val n = count(g.series)
        val m = g.series.size
        if (n < 2 || m < 2) return
        val l = base
        val scale = surfaceScale(g)
        val names = List(n) { i -> place(g.series[0], i).ifEmpty { (i + 1).toString() } }
        val left = min(g.series.maxOf { pen.width(it.name, l) } + 6, plot.width * 0.3f)
        val r = Rect(plot.l + left, plot.t, plot.r - 4, plot.b - pen.line(l) - 4)
        val fine = (200 / max(n, m)).coerceIn(1, 24)
        val colours = bands.reversed().map { it.colour!! }
        val wide = r.width / ((n - 1) * fine)
        val high = r.height / ((m - 1) * fine)
        fun v(j: Int, i: Int) = g.series[j].values.getOrNull(i) ?: 0.0
        for (a in 0 until (m - 1) * fine) {
            val y = (a + 0.5) / fine
            var from = 0
            var last = -1
            for (b in 0..(n - 1) * fine) {
                val x = (b + 0.5) / fine
                val band = if (b == (n - 1) * fine) -2 else {
                    val (i, j) = x.toInt() to y.toInt()
                    val (p, q) = x - i to y - j
                    val value = (v(j, i) * (1 - p) + v(j, i + 1) * p) * (1 - q) + (v(j + 1, i) * (1 - p) + v(j + 1, i + 1) * p) * q
                    ((value - scale.least) / scale.step).toInt().coerceIn(0, colours.lastIndex)
                }
                if (band != last) {
                    if (last >= 0) pen.draw(Route().rect(r.l + from * wide, r.b - (a + 1) * high - 0.4f, r.l + b * wide + 0.4f, r.b - a * high), Ground(colours[last]), null)
                    from = b
                    last = band
                }
            }
        }
        val every = ceil(names.maxOf { pen.width(it, l) } * 1.2f / (r.width / (n - 1))).toInt().coerceAtLeast(1)
        val inked = ink(l)
        for (i in 0 until n step every) centred(listOf(names[i]), r.l + r.width * i / (n - 1), r.b + 3, inked)
        val skip = ceil(pen.line(l) / (r.height / (m - 1))).toInt().coerceAtLeast(1)
        for (j in 0 until m step skip) cut(g.series[j].name, l, left - 6).let { s -> pen.write(s, r.l - 5 - pen.width(s, l), r.b - r.height * j / (m - 1) + (pen.rise(l) - pen.depth(l)) / 2, inked) }
    }

    /** The colour by which the point that was touched is known. */
    fun colour(m: Mark): Int? = all[m.series].let { s -> val look = s.points[m.point] ?: s.look; look.fill?.colour ?: look.line?.colour ?: s.marker?.fill?.colour }

    /** What the point that was touched says: the series, the place and the value. */
    fun say(m: Mark): Triple<String, String, String> {
        val s = all[m.series]
        val g = chart.groups.first { s in it.series }
        val value = s.values.getOrNull(m.point)?.let { shown(it, s.format) }.orEmpty()
        val share = if (g.kind == Kind.PIE || g.kind == Kind.RING) s.values.sumOf { abs(it ?: 0.0) }.takeIf { it > 0 }?.let { shown(abs(s.values[m.point] ?: 0.0) / it, "0.0%") } else null
        val place = s.places.asReversed().mapNotNull { l -> (m.point downTo 0).firstNotNullOfOrNull { l.getOrNull(it) }.takeIf { l !== s.places[0] } ?: l.getOrNull(m.point) }.joinToString(" · ") { shown(it, s.placeFormat) }
        return Triple(s.name, place.ifEmpty { (m.point + 1).toString() }, value + if (share != null) " ($share)" else "")
    }

    companion object {
        private const val MOST_TAGS = 3000
        /** The point that a touch at a place means, no further away than [reach]. */
        fun touched(marks: List<Mark>, x: Float, y: Float, reach: Float): Mark? {
            marks.lastOrNull { m ->
                val b = m.box
                if (b == null) false else if (b.size == 6) {
                    val far = hypot(x - b[4], y - b[5])
                    val angle = Math.toDegrees(kotlin.math.atan2((y - b[5]).toDouble(), (x - b[4]).toDouble())).toFloat()
                    far in b[2]..b[3] && (angle - b[0]).mod(360f) <= b[1]
                } else x in b[0]..b[2] && y in b[1]..b[3]
            }?.let { return it }
            return marks.minByOrNull { hypot(it.x - x, it.y - y) }?.takeIf { hypot(it.x - x, it.y - y) <= reach }
        }
    }
}
