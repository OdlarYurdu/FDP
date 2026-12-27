package az.odlaryurdu.fdp.table.old

import az.odlaryurdu.fdp.engine.word.old.Bytes
import az.odlaryurdu.fdp.engine.word.old.Drawings
import az.odlaryurdu.fdp.table.Chart
import az.odlaryurdu.fdp.table.Chart.Group
import az.odlaryurdu.fdp.table.Chart.Kind
import az.odlaryurdu.fdp.table.Chart.Marker
import az.odlaryurdu.fdp.table.Chart.Part
import az.odlaryurdu.fdp.table.Chart.Ruler
import az.odlaryurdu.fdp.table.Chart.Series
import az.odlaryurdu.fdp.table.Chart.Stacking
import az.odlaryurdu.fdp.table.Chart.Tag
import az.odlaryurdu.fdp.table.Chart.Tags
import az.odlaryurdu.fdp.table.Chart.Title
import az.odlaryurdu.fdp.table.Ground
import az.odlaryurdu.fdp.table.Letters
import az.odlaryurdu.fdp.table.Lines
import az.odlaryurdu.fdp.table.Look
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.table.References
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Stroke
import az.odlaryurdu.fdp.table.Styles
import kotlin.math.abs
import kotlin.math.sqrt

/** Reads a chart of an old workbook, which is a list of records between which others say what belongs together. */
internal class OldChart(private val all: OldGlobals, private val references: References) {
    private class Node(val id: Int, val b: Bytes, val children: MutableList<Node> = ArrayList()) {
        fun child(id: Int) = children.firstOrNull { it.id == id }
        fun all(id: Int) = children.filter { it.id == id }
        /** Everything with this number, however deep. */
        fun every(id: Int): List<Node> = children.flatMap { c -> (if (c.id == id) listOf(c) else emptyList()) + c.every(id) }
    }

    /** Values that were kept with the chart: of what kind, for which series, at which place. */
    private val kept = HashMap<Triple<Int, Int, Int>, Any?>()
    private var usual = Letters(10f, colour = Styles.BLACK)

    /** Reads up to the end of the chart, behind whose first record [records] stands. */
    fun read(records: Records): Chart {
        val chart = tree(records).child(CHART) ?: return Chart(emptyList(), unknown = "")
        // The letters for everything that has none of its own.
        chart.children.zipWithNext().filter { it.first.id == DEFAULT_TEXT && it.second.id == TEXT }.let { l -> (l.lastOrNull { it.first.b.u16(0) >= 2 } ?: l.lastOrNull())?.second }?.let { usual = letters(it, usual) }
        val series = chart.all(SERIES)
        val parents = chart.all(AXIS_PARENT)
        val formats = parents.flatMapIndexed { i, p -> p.all(CHART_FORMAT).map { it to i } }.sortedBy { it.first.b.u16(18) }
        val labels = chart.all(TEXT).filter { it.child(LINK)?.b?.u16(0) == 4 }
        val main = series.withIndex().filter { it.value.child(PARENT) == null }
        val total = main.size
        val groups = formats.mapNotNull { (f, axes) ->
            val own = main.filter { (it.value.child(TO_FORMAT)?.b?.u16(0) ?: 0) == f.b.u16(18) }
            group(f, axes, own, series, labels, total)
        }
        val frame = chart.child(FRAME)
        val plot = parents.firstOrNull()?.let { p -> p.children.indexOfFirst { it.id == PLOT }.let { i -> p.children.getOrNull(i + 1)?.takeIf { i >= 0 && it.id == FRAME } } }
        val sheet = chart.child(SHEET)?.b
        val manual = sheet != null && sheet.u16(0) and 8 != 0
        // The file has two places: one with the words around the plot and one without. A circle needs the latter, as its words can be anywhere.
        fun place(b: Bytes, at: Int) = FloatArray(4) { b.i32(at + it * 4) / 4000f }.takeIf { it[2] > 0.02f && it[3] > 0.02f && it[0] in 0f..1f && it[1] in 0f..1f }
        val inner = if (manual && groups.any { it.kind == Kind.PIE || it.kind == Kind.RING }) parents.firstOrNull()?.b?.takeIf { it.size >= 18 }?.let { place(it, 2) } else null
        val place = inner ?: if (manual) parents.firstOrNull()?.child(PLACE)?.b?.let { place(it, 4) } else null
        val round = inner != null
        val title = chart.all(TEXT).firstOrNull { it.child(LINK)?.b?.u16(0) == 1 }?.let { t -> title(t, main.singleOrNull()?.value?.let(::name)) }
        return Chart(
            groups, parents.flatMapIndexed { i, p -> rulers(p, i, groups.any { it.kind == Kind.BAR }, groups) }, title, parents.firstNotNullOfOrNull { p -> p.every(LEGEND).firstOrNull() }?.let { legend(it, series) },
            if (frame == null) Ground(Styles.WHITE) else fill(frame, Styles.WHITE), if (frame == null) Stroke(Styles.BLACK) else line(frame, Styles.BLACK),
            plot?.let { fill(it, Styles.WHITE) }, plot?.let { line(it, 0xFF808080.toInt()) },
            place, round, usual,
            when (sheet?.takeIf { it.size > 2 }?.u8(2)) { 1 -> Chart.Gaps.ZERO; 2 -> Chart.Gaps.SPAN; else -> Chart.Gaps.GAP }, unknown = if (groups.isEmpty()) "" else null,
            table = parents.firstNotNullOfOrNull { it.child(0x1063) ?: it.every(0x1063).firstOrNull() }?.b?.u16(0)?.let { f -> Chart.Table(f and 8 != 0, usual, Stroke(Styles.BLACK), f and 1 != 0, f and 2 != 0, f and 4 != 0) },
        )
    }

    private fun tree(records: Records): Node {
        val top = Node(0, Bytes(ByteArray(0)))
        val open = arrayListOf(top)
        var kind = 0
        var count = 0
        while (true) {
            val r = records.next() ?: break
            if (r.id == Records.EOF) break
            if (++count > 500_000) break
            when (r.id) {
                BEGIN -> open += open.last().children.lastOrNull() ?: Node(0, r.body).also { open.last().children += it }
                END -> if (open.size > 1) open.removeAt(open.lastIndex)
                0x1065 -> kind = r.body.u16(0)
                0x203 -> kept[Triple(kind, r.body.u16(2), r.body.u16(0))] = r.body.f64(6)
                0x204 -> kept[Triple(kind, r.body.u16(2), r.body.u16(0))] = all.words.read(r.body, 6, true).first
                // A chart in a chart, which nobody has.
                Records.BOF -> { var depth = 1; while (depth > 0) when ((records.next() ?: break).id) { Records.BOF -> depth++; Records.EOF -> depth-- } }
                else -> if (open.size < 50) open.last().children += Node(r.id, r.body)
            }
        }
        return top
    }

    // ---- Looks --------------------------------------------------------------------------------

    private fun colour(number: Int, rgb: Int) = if (number in 8..63) all.colour(number)!! else Styles.BLACK or (rgb and 0xFF shl 16) or (rgb and 0xFF00) or (rgb shr 16 and 0xFF)

    private fun stroke(b: Bytes?, usual: Stroke?): Stroke? {
        if (b == null || b.u16(8) and 1 != 0) return usual
        if (b.u16(4) == 5) return null
        return Stroke(if (b.size >= 12) colour(b.u16(10), b.i32(0)) else colour(0, b.i32(0)), when (b.s16(6)) { 0 -> 1.33f; 1 -> 2.67f; 2 -> 4f; else -> 0.67f }, Stroke.dash(listOf(null, "dash", "sysDot", "dashDot", "lgDashDotDot").getOrNull(b.u16(4))))
    }

    private fun line(of: Node, usual: Int): Stroke? = stroke(of.child(LINE_FORMAT)?.b, Stroke(usual))

    private fun ground(of: Node, usual: Ground?): Ground? {
        of.child(GRADIENT)?.let { g -> gradient(g.b)?.let { return it } }
        val b = of.child(AREA_FORMAT)?.b ?: return usual
        if (b.u16(10) and 1 != 0) return usual
        val pattern = b.u16(8)
        if (pattern == 0) return null
        val front = if (b.size >= 16) colour(b.u16(12), b.i32(0)) else colour(0, b.i32(0))
        val back = if (b.size >= 16) colour(b.u16(14), b.i32(4)) else colour(0, b.i32(4))
        return Ground(if (pattern == 1) front else Styles.mix(front, back, when (pattern) { 2, in 5..9 -> 0.5f; 3, 10 -> 0.75f; 17 -> 0.125f; 18 -> 0.06f; else -> 0.25f }))
    }

    private fun fill(of: Node, usual: Int) = ground(of, Ground(usual))

    /** Colours that go into each other are described like those of shapes. */
    private fun gradient(b: Bytes): Ground? {
        val values = HashMap<Int, Int>()
        Drawings.records(b) { type, count, body -> if (type == 0xF00B) for (i in 0 until minOf(count, body.size / 6)) values[body.u16(6 * i) and 0x3FFF] = body.i32(6 * i + 2) }
        if ((values[0x180] ?: 0) !in 4..7) return null
        fun one(id: Int) = values[id]?.let { v -> if (v ushr 24 and 8 != 0) all.colour(v and 0xFF) else colour(0, v) } ?: Styles.WHITE
        return Ground(listOf(0f to one(0x181), 1f to one(0x183)), 90f - (values[0x18B] ?: 0) / 65536f)
    }

    private fun letters(of: Node, usual: Letters): Letters {
        val look = of.child(FONT)?.b?.let { all.font(it.u16(0)) }?.look
        val b = of.b
        val colour = if (of.id == TEXT && b.size >= 28 && b.u16(24) and 1 == 0) colour(b.u16(26), b.i32(4)) else look?.colour ?: usual.colour
        return if (look == null) usual.copy(colour = colour) else Letters(look.size, look.bold, look.italic, colour, look.font, look.underline)
    }

    private fun turn(flags: Int, written: Int?): Int? = when (flags shr 2 and 7) { 1 -> Look.STACKED; 2 -> 90; 3 -> -90; else -> written?.let(Styles::turn)?.takeIf { it != 0 } }

    private fun title(t: Node, auto: String?): Title? {
        val b = t.b
        if (b.size >= 26 && b.u16(24) and 0x40 != 0) return null
        val text = t.child(WORDS)?.b?.let { all.words.read(it, 2, false).first } ?: auto ?: return null
        if (text.isBlank()) return null
        val l = letters(t, usual)
        val runs = t.child(0x1050)?.b?.let { r -> List(minOf(r.u16(0), (r.size - 2) / 4)) { r.u16(2 + it * 4) to r.u16(4 + it * 4) } }.orEmpty()
        val usualLook = Look(l.bold, l.italic, l.underline, size = l.size, font = l.font, colour = l.colour)
        val words = OldShapes.lines(all.rich(text, runs), usualLook, Side.CENTRE)
        val frame = t.child(FRAME)
        return Title(words, null, false, if (b.size >= 32) turn(b.u16(24) shr 6 and 0x1C, b.u16(30)) else null, frame?.let { ground(it, null) }, frame?.let { f -> f.child(LINE_FORMAT)?.b?.let { stroke(it, null) } })
    }

    private fun legend(l: Node, series: List<Node>): Chart.Legend {
        val b = l.b
        val side = when (b.u8(16)) { 0 -> 'b'; 1 -> 'c'; 2 -> 't'; 4 -> 'l'; else -> 'r' }
        val hidden = series.withIndex().filter { (_, s) -> s.child(0x1043)?.b?.let { it.u16(2) and 1 != 0 } == true }.map { it.index }.toSet()
        val place = if (b.u8(16) == 7) floatArrayOf(b.i32(0) / 4000f, b.i32(4) / 4000f, 0f, 0f).takeIf { p -> p[0] in 0f..1f && p[1] in 0f..1f } else null
        val frame = l.child(FRAME)
        return Chart.Legend(side, l.child(TEXT)?.let { letters(it, usual) } ?: usual, hidden, false, place, frame?.let { fill(it, Styles.WHITE) }, frame?.let { line(it, Styles.BLACK) })
    }

    // ---- Series -------------------------------------------------------------------------------

    private fun link(s: Node, what: Int) = s.all(BRAI).firstOrNull { it.b.u8(0) == what }?.b
    private fun formula(b: Bytes?) = b?.takeIf { it.u8(1) == 2 && it.u16(6) > 0 }?.let { all.formulas.text(it.from(8), minOf(it.u16(6), it.size - 8)) }

    private fun name(s: Node): String {
        // The words stand right behind the link that names them.
        val i = s.children.indexOfFirst { it.id == BRAI && it.b.u8(0) == 0 }
        return s.children.getOrNull(i + 1)?.takeIf { i >= 0 && it.id == WORDS }?.let { all.words.read(it.b, 2, false).first } ?: formula(link(s, 0))?.let(references::values)?.joinToString(" ") { it.first?.toString().orEmpty() }?.trim().orEmpty()
    }

    private class Values(val all: List<Any?>, val format: String)

    private fun values(s: Node, number: Int, what: Int): Values {
        val b = link(s, what)
        val count = (if (what == 1) s.b.u16(6) else if (what == 2) s.b.u16(4) else if (s.b.size >= 12) s.b.u16(10) else 0).coerceAtMost(32_000)
        val from = formula(b)?.let(references::values)?.take(32_000)
        val format = if (b != null && b.u16(2) and 1 != 0) all.format(b.u16(4)) else from?.firstOrNull { it.first != null }?.second ?: NumberFormats.GENERAL
        // The cells are right where both are there, as what was kept can be older.
        if (from != null && from.any { it.first != null }) return Values(from.map { it.first }, format)
        return Values(List(count) { kept[Triple(what, number, it)] }.takeIf { l -> l.any { it != null } }.orEmpty(), format)
    }

    private fun automatic(n: Int, line: Boolean): Int = all.colour((if (line) 32 else 24) + n % if (line) 24 else 32) ?: Styles.BLACK

    private fun group(f: Node, axes: Int, own: List<IndexedValue<Node>>, every: List<Node>, labels: List<Node>, total: Int): Group? {
        val type = f.children.firstOrNull { it.id in KINDS } ?: return null
        val b = type.b
        val flags = when (type.id) { 0x1017, 0x1019, 0x101B -> if (b.size >= 6) b.u16(4) else 0; else -> if (b.size >= 2) b.u16(0) else 0 }
        val kind = when (type.id) {
            0x1017 -> if (flags and 1 != 0) Kind.BAR else Kind.COLUMN
            0x1018 -> Kind.LINE
            0x1019 -> if (b.u16(2) > 0) Kind.RING else Kind.PIE
            0x101A -> Kind.AREA
            0x101B -> if (flags and 1 != 0) Kind.BUBBLE else Kind.SCATTER
            0x103E, 0x1040 -> Kind.RADAR
            0x103F -> Kind.SURFACE
            else -> Kind.PIE
        }
        val stacking = when (type.id) {
            0x1017 -> if (flags and 4 != 0) Stacking.PERCENT else if (flags and 2 != 0) Stacking.STACKED else Stacking.NONE
            0x1018, 0x101A -> if (flags and 2 != 0) Stacking.PERCENT else if (flags and 1 != 0) Stacking.STACKED else Stacking.NONE
            else -> Stacking.NONE
        }
        val varied = f.b.u16(16) and 1 != 0 && (total == 1 || kind == Kind.PIE || kind == Kind.RING)
        val lines = f.children.withIndex().filter { it.value.id == 0x101C }.associate { (i, n) -> n.b.u16(0) to stroke(f.children.getOrNull(i + 1)?.takeIf { it.id == LINE_FORMAT }?.b, Stroke(Styles.BLACK)) }
        val bars = f.all(0x103D)
        val usual = f.child(DATA_FORMAT)
        val series = own.map { (i, s) -> series(s, i, kind, usual, every, labels, varied, type) }
        return Group(
            kind, series, stacking, axes * 2 + 1, axes * 2 + 2, if (type.id == 0x1017) b.u16(2).coerceIn(0, 500) else 150, if (type.id == 0x1017) (-b.s16(0)).coerceIn(-100, 100).let { if (stacking != Stacking.NONE) 100 else it } else 0,
            varied, if (kind == Kind.RING) b.u16(2).coerceIn(10, 90) else 50, if (kind == Kind.PIE || kind == Kind.RING) b.u16(0).coerceIn(0, 360) else 0, type.id == 0x1040,
            if (kind == Kind.BUBBLE) b.u16(0).coerceIn(0, 300) else 100, kind == Kind.BUBBLE && b.u16(2) == 2, lines[0], lines[1],
            if (bars.size >= 2) Chart.Steps(Part(fill(bars[0], Styles.WHITE), line(bars[0], Styles.BLACK)), Part(fill(bars[1], Styles.BLACK), line(bars[1], Styles.BLACK)), bars[0].b.u16(0).coerceIn(0, 500)) else null,
            f.child(0x103A) != null,
        )
    }

    private fun series(s: Node, i: Int, kind: Kind, group: Node?, every: List<Node>, labels: List<Node>, varied: Boolean, type: Node): Series {
        val formats = s.all(DATA_FORMAT)
        val whole = formats.firstOrNull { it.b.u16(0) == 0xFFFF }
        val number = whole?.b?.u16(4) ?: i
        val byLine = kind == Kind.LINE || kind == Kind.SCATTER || kind == Kind.RADAR && type.id == 0x103E
        val values = values(s, i, 1)
        val places = values(s, i, 2)
        fun part(n: Node?, usual: Part): Part = if (n == null) usual else Part(ground(n, usual.fill), if (n.child(LINE_FORMAT) != null) stroke(n.child(LINE_FORMAT)!!.b, usual.line) else usual.line)
        fun auto(n: Int) = automatic(n, byLine).let { c -> Part(Ground(c), Stroke(if (byLine) c else Styles.BLACK, if (byLine) 1.33f else 0.67f)) }
        val look = part(whole, part(group, auto(number)))
        fun marker(n: Node?, before: Marker?, c: Int, at: Int): Marker? {
            val b = n?.child(0x1009)?.b ?: return before
            val f = b.u16(10)
            val sign = if (f and 1 != 0) SIGNS_AUTO[at % SIGNS_AUTO.size] else SIGNS.getOrNull(b.u16(8)) ?: return null
            val size = if (b.size >= 20) b.i32(16) / 20f else 5f
            return if (f and 1 != 0) Marker(sign, 5f * Pen.PX, Ground(c), Stroke(c)) else Marker(sign, size.coerceIn(2f, 72f) * Pen.PX, if (f and 0x10 != 0) null else Ground(colour(b.u16(14), b.i32(4))), if (f and 0x20 != 0) null else Stroke(colour(b.u16(12), b.i32(0))))
        }
        val c = look.line?.colour ?: automatic(number, true)
        val usualMark = Marker(SIGNS_AUTO[number % SIGNS_AUTO.size], 5f * Pen.PX, Ground(c), Stroke(c)).takeIf { byLine }
        val marker = if (byLine) marker(whole, marker(group, usualMark, c, number), c, number) else null
        val points = HashMap<Int, Part>()
        val markers = HashMap<Int, Marker?>()
        val apart = HashMap<Int, Int>()
        if (varied) for (n in 0 until minOf(values.all.size, 2000)) points[n] = part(whole, auto(n))
        for (d in formats) {
            val n = d.b.u16(0)
            if (n == 0xFFFF) continue
            points[n] = part(d, points[n] ?: look)
            if (byLine && d.child(0x1009) != null) markers[n] = marker(d, marker, c, number)
            d.child(0x100B)?.let { apart[n] = it.b.u16(0).coerceIn(0, 400) }
        }
        val helpers = every.filter { it.child(PARENT)?.b?.u16(0) == i + 1 }
        val numbers = values.all.map { it as? Double }
        val pie = whole?.child(0x100B) ?: group?.child(0x100B)
        val smooth = (whole?.child(0x105D) ?: group?.child(0x105D))?.b?.u16(0)?.and(1) == 1
        return Series(
            i, name(s), if (places.all.isEmpty()) emptyList() else listOf(places.all), places.format, numbers, values.format, look, points, marker, markers,
            if (kind == Kind.BUBBLE) values(s, i, 3).all.map { it as? Double } else emptyList(), smooth, tags(i, whole ?: group, formats, labels, values.format), helpers.mapNotNull { trend(it, c) }, errors(helpers, numbers, every), apart, pie?.b?.u16(0)?.coerceIn(0, 400) ?: 0,
            if ((whole?.child(AREA_FORMAT)?.b?.u16(10) ?: 0) and 3 == 2) Ground(Styles.WHITE) else null,
        )
    }

    private fun tags(i: Int, whole: Node?, points: List<Node>, labels: List<Node>, format: String): Tags? {
        fun attached(b: Bytes?): Tag? {
            val f = b?.u16(0) ?: return null
            return if (f and 0x77 == 0) null else Tag(f and 1 != 0, f and 0x14 != 0, f and 0x40 != 0, f and 6 != 0, f and 0x20 != 0, between = if (f and 4 != 0) "\n" else ", ", format = format.takeIf { it != NumberFormats.GENERAL }, letters = usual)
        }
        fun own(t: Node): Tag? {
            val b = t.b
            if (b.size < 32) return null
            val f = b.u16(24)
            if (f and 0x40 != 0) return null
            val more = t.child(0x86B)?.b?.takeIf { it.size >= 14 }
            val m = more?.u16(12)
            val words = if (f and 0x10 == 0) t.child(WORDS)?.b?.let { all.words.read(it, 2, false).first }?.takeIf { it.isNotBlank() } else null
            val l = letters(t, usual)
            val between = more?.takeIf { it.size > 17 }?.let { runCatching { all.words.read(it, 14, true).first }.getOrNull() }?.ifEmpty { null }
            val frame = t.child(FRAME)
            return Tag(
                if (m != null) m and 4 != 0 else f and 4 != 0, if (m != null) m and 2 != 0 else f and 0x4800 != 0, m != null && m and 1 != 0, if (m != null) m and 8 != 0 else f and 0x1800 != 0, if (m != null) m and 16 != 0 else f and 0x2000 != 0, f and 2 != 0,
                listOf(null, "outEnd", "inEnd", "ctr", "inBase", "t", "b", "l", "r").getOrNull(b.u16(28) and 0xF), between ?: if (f and 0x800 != 0) "\n" else ", ",
                t.child(FORMAT)?.b?.let { all.format(it.u16(0)) } ?: format.takeIf { it != NumberFormats.GENERAL }, l, words?.let { Lines.of(it, l) }, frame?.let { ground(it, null) }, frame?.child(LINE_FORMAT)?.b?.let { stroke(it, null) }, turn(b.u16(24) shr 6 and 0x1C, b.u16(30)) ?: 0,
            )
        }
        val mine = labels.filter { it.child(LINK)!!.b.u16(2) == i }
        val each = HashMap<Int, Tag?>()
        for (p in points) if (p.b.u16(0) != 0xFFFF) p.child(0x100C)?.let { each[p.b.u16(0)] = attached(it.b) }
        var every = attached(whole?.child(0x100C)?.b)
        for (t in mine) { val n = t.child(LINK)!!.b.u16(4); if (n == 0xFFFF) every = own(t) else each[n] = own(t) }
        return if (every == null && each.values.all { it == null }) null else Tags(every, each)
    }

    private fun trend(s: Node, c: Int): Chart.Trend? {
        val b = s.child(0x104B)?.b ?: return null
        val order = b.u8(1)
        val start = b.f64(2).takeIf { it.isFinite() }
        return Chart.Trend(
            when (b.u8(0)) { 0 -> if (order <= 1) "linear" else "poly"; 1 -> "exp"; 2 -> "log"; 3 -> "power"; else -> "movingAvg" }, order.coerceIn(2, 6), order.coerceIn(2, 255),
            b.f64(12).takeIf { it.isFinite() } ?: 0.0, b.f64(20).takeIf { it.isFinite() } ?: 0.0, start, stroke(s.child(DATA_FORMAT)?.child(LINE_FORMAT)?.b, Stroke(Styles.BLACK, 2f)) ?: Stroke(c, 1f), b.u8(10) != 0, b.u8(11) != 0, name(s).ifEmpty { null }, usual,
        )
    }

    private fun errors(helpers: List<Node>, values: List<Double?>, every: List<Node>): List<Chart.Errors> {
        val known = values.filterNotNull()
        val mean = if (known.isEmpty()) 0.0 else known.average()
        val spread = if (known.size < 2) 0.0 else sqrt(known.sumOf { (it - mean) * (it - mean) } / (known.size - 1))
        return helpers.mapNotNull { s ->
            val b = s.child(0x105B)?.b ?: return@mapNotNull null
            val v = b.f64(4)
            val size: List<Double?> = when (b.u8(1)) {
                1 -> values.map { it?.let { x -> abs(x) * v / 100 } }
                3 -> values.map { spread * v }
                4 -> values(s, every.indexOf(s), 1).all.map { it as? Double }.let { l -> if (l.size == 1) values.map { l[0] } else l }
                5 -> values.map { if (known.isEmpty()) null else spread / sqrt(known.size.toDouble()) }
                else -> values.map { v }
            }
            val way = b.u8(0)
            Chart.Errors(way >= 3, if (way % 2 == 1) size else emptyList(), if (way % 2 == 0) size else emptyList(), b.u8(2) != 0, stroke(s.child(DATA_FORMAT)?.child(LINE_FORMAT)?.b, Stroke(Styles.BLACK)) ?: return@mapNotNull null)
        }
    }

    // ---- Axes ---------------------------------------------------------------------------------

    private fun rulers(p: Node, i: Int, lying: Boolean, groups: List<Group>): List<Ruler> {
        val x = p.all(AXIS).firstOrNull { it.b.u16(0) == 0 }
        val y = p.all(AXIS).firstOrNull { it.b.u16(0) == 1 }
        if (x == null && y == null && groups.none { it.y == i * 2 + 2 && it.kind != Kind.PIE && it.kind != Kind.RING }) return emptyList()
        fun title(which: Int) = p.all(TEXT).firstOrNull { it.child(LINK)?.b?.u16(0) == which }?.let { title(it, null) }
        val meets = x?.child(0x1020)?.b
        val at = y?.child(0x101F)?.b
        val scatter = groups.any { it.y == i * 2 + 2 && (it.kind == Kind.SCATTER || it.kind == Kind.BUBBLE) }
        val xs = x?.child(0x101F)?.b
        fun cross(v: Bytes?) = if (v == null) null to null else { val f = v.u16(40); if (f and 0x80 != 0) "max" to null else if (f and 0x10 != 0) null to null else null to v.f64(32) }
        val (xMeets, xAt) = cross(at)
        val (yMeets, yAt) = if (xs != null) cross(xs) else if (meets == null) null to null else if (meets.u16(6) and 2 != 0) "max" to null else null to meets.s16(0).toDouble().takeIf { it != 1.0 }
        return listOf(
            ruler(x, i * 2 + 1, i * 2 + 2, if (lying) 'l' else 'b', xs != null || scatter, xMeets, xAt, title(3)),
            ruler(y, i * 2 + 2, i * 2 + 1, if (lying) (if (i == 1) 't' else 'b') else if (i == 1) 'r' else 'l', true, yMeets ?: if (i == 1) "max" else null, yAt, title(2)),
        )
    }

    private fun ruler(a: Node?, id: Int, other: Int, side: Char, numbers: Boolean, meets: String?, meetsAt: Double?, title: Title?): Ruler {
        if (a == null) return Ruler(id, if (numbers) Ruler.Kind.VALUES else Ruler.Kind.PLACES, side, true, other, meets = meets, meetsAt = meetsAt)
        val v = a.child(0x101F)?.b
        val c = a.child(0x1020)?.b
        val dates = a.child(0x1062)?.b?.takeIf { it.size >= 18 && it.u16(16) and 0x10 != 0 }
        val flags = v?.u16(40) ?: 0xF
        val log = flags and 0x20 != 0
        fun number(bit: Int, at: Int) = if (v == null || flags and bit != 0) null else v.f64(at).takeIf { it.isFinite() }?.let { if (log && at < 16) Math.pow(10.0, it) else it }
        // A line for the axis, one for its large and one for its small steps.
        val lines = a.children.withIndex().filter { it.value.id == 0x1021 }.associate { (i, n) -> n.b.u16(0) to stroke(a.children.getOrNull(i + 1)?.takeIf { it.id == LINE_FORMAT }?.b, Stroke(Styles.BLACK, 0.67f)) }
        val t = a.child(0x101E)?.b
        val tf = t?.takeIf { it.size >= 26 }?.u16(24) ?: 1
        var l = letters(a, usual)
        if (t != null && t.size >= 28 && tf and 1 == 0) l = l.copy(colour = colour(t.u16(26), t.i32(4)))
        val ticks = listOf("none", "in", "out", "cross")
        return Ruler(
            id, if (v != null || c == null && numbers) Ruler.Kind.VALUES else if (dates != null) Ruler.Kind.DATES else Ruler.Kind.PLACES, side, false, other,
            number(1, 0) ?: dates?.takeIf { it.u16(16) and 1 == 0 }?.u16(0)?.toDouble(), number(2, 8) ?: dates?.takeIf { it.u16(16) and 2 == 0 }?.u16(2)?.toDouble(), if (log) null else number(4, 16), if (log) null else number(8, 24), if (log) 10.0 else null,
            if (v != null) flags and 0x40 != 0 else (c?.u16(6) ?: 0) and 4 != 0, lines[1], lines[2], if (0 in lines) lines[0] else Stroke(Styles.BLACK, 0.67f), null, l, a.child(FORMAT)?.b?.let { all.format(it.u16(0)) },
            if (tf and 0x20 != 0 || t == null) null else turn(tf, if (t.size >= 30) t.u16(28) else null) ?: 0, ticks.getOrElse(t?.u8(0) ?: 2) { "out" }, ticks.getOrElse(t?.u8(1) ?: 0) { "none" },
            when (t?.u8(2)) { 0 -> "none"; 1 -> "low"; 2 -> "high"; else -> "nextTo" }, meets, meetsAt, c == null || c.u16(6) and 1 != 0, c?.u16(2)?.takeIf { it > 1 }, c?.u16(4)?.takeIf { it > 1 }, title,
            days = dates?.let { when (it.u16(12)) { 1 -> "months"; 2 -> "years"; else -> "days" } },
        )
    }

    private companion object {
        const val CHART = 0x1002
        const val SERIES = 0x1003
        const val DATA_FORMAT = 0x1006
        const val LINE_FORMAT = 0x1007
        const val AREA_FORMAT = 0x100A
        const val WORDS = 0x100D
        const val CHART_FORMAT = 0x1014
        const val LEGEND = 0x1015
        const val AXIS = 0x101D
        const val DEFAULT_TEXT = 0x1024
        const val TEXT = 0x1025
        const val FONT = 0x1026
        const val LINK = 0x1027
        const val FRAME = 0x1032
        const val BEGIN = 0x1033
        const val END = 0x1034
        const val PLOT = 0x1035
        const val AXIS_PARENT = 0x1041
        const val SHEET = 0x1044
        const val TO_FORMAT = 0x1045
        const val PARENT = 0x104A
        const val FORMAT = 0x104E
        const val PLACE = 0x104F
        const val BRAI = 0x1051
        const val GRADIENT = 0x1066
        val KINDS = setOf(0x1017, 0x1018, 0x1019, 0x101A, 0x101B, 0x103E, 0x103F, 0x1040, 0x1061)
        val SIGNS = listOf(null, "square", "diamond", "triangle", "x", "star", "dash", "dash", "circle", "plus")
        val SIGNS_AUTO = listOf("diamond", "square", "triangle", "x", "star", "circle", "plus", "dash", "dash")
    }
}
