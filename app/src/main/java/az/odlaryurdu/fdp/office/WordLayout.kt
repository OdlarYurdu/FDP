package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.Level
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Stroke
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.draw
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Puts a Word document on pages the way Word does. Nothing is drawn yet.
 * @param pen says how wide words are
 * @param goOn is called again and again and may throw something to end it
 */
internal class WordLayout(file: File, private val pen: Pen, private val goOn: () -> Unit = {}) {
    private val reader = WordReader(file, pen::width, ::written)
    private val setter = Setter(pen, reader.tabs, NumberFormats(Locale.getDefault()))
    val leaves = ArrayList<Leaf>()

    init { Body().all() }

    /** The text of a shape, which is as large as the shape itself. */
    private fun written(text: List<Block>, pads: FloatArray, level: Level) = Drawing.Inlay { pen, w, h ->
        val flow = Flow(pads[0], max(w - pads[0] - pads[2], 8f))
        flow.blocks(text)
        val free = h - pads[1] - pads[3] - flow.y
        val top = pads[1] + when (level) { Level.TOP -> 0f; Level.MIDDLE -> free / 2; Level.BOTTOM -> free }
        for (p in flow.strips) p.draw(pen, 0f, top)
    }

    /** A place on the page where no text may stand. */
    private class Zone(val left: Float, val top: Float, val right: Float, val bottom: Float, val whole: Boolean)

    /** One block below the other, as in a cell, where there is no end of the page. */
    private open inner class Flow(var left: Float, var width: Float) {
        val strips = ArrayList<Placed>()
        var y = 0f
        /** Space after the block before, which only counts when something follows. */
        var after = 0f
        /** Whether nothing stands here yet, and whether that is so because a page has just been full. */
        var fresh = true
        var turned = false
        val zones = ArrayList<Zone>()
        open val bottom get() = Float.MAX_VALUE

        open fun next() = Unit
        open fun put(s: Strip, x: Float) { strips += Placed(s, x, y); y += s.height; fresh = false; turned = false }
        open fun fits(until: Float, notes: List<Footnote>) = until <= bottom + 0.5f
        open fun float(s: Strip, x: Float, y: Float, behind: Boolean) { if (behind) strips.add(0, Placed(s, x, y)) else strips += Placed(s, x, y) }

        fun blocks(all: List<Block>) {
            var chain = 0
            for ((i, b) in all.withIndex()) {
                val before = all.getOrNull(i - 1)
                // An empty line at the end is no reason for one more page.
                if (b is Para && i == all.size - 1 && i > 0 && b.pieces.isEmpty() && !fits(y + after + b.mark.size * Pen.PX * b.mark.high, emptyList())) break
                if (i >= chain && !fresh && bottom < Float.MAX_VALUE) {
                    var j = i
                    while (j < all.size && j - i < 30 && (all[j] as? Para)?.look?.keepNext == true && (j == i || (all[j] as Para).look.breakBefore.not())) j++
                    if (j > i && j < all.size) {
                        chain = j
                        val part = Flow(left, width)
                        part.blocks(all.subList(i, j))
                        val high = part.y + part.after + begins(all[j])
                        if (y + after + high > bottom && high < bottom) next()
                    }
                }
                when (b) {
                    is Para -> para(b, before as? Para, all.getOrNull(i + 1) as? Para)
                    is Table -> table(b)
                    is Framed -> frame(b)
                }
            }
        }

        /** How much of the beginning of a block has to stay together. */
        private fun begins(b: Block): Float {
            val part = Flow(left, width)
            if (b is Table) { part.blocks(listOf(Table(b.widths, b.rows.take(1), b.left, b.side, b.isFixed, b.wanted, b.share))); return part.y }
            part.blocks(listOf(b))
            if (b !is Para) return 0f
            val all = part.strips
            return if (all.size < 4 || b.look.keepLines) part.y else all[1].let { it.y + it.strip.height }
        }

        // ---- Paragraphs ---------------------------------------------------------------------------

        private fun para(p: Para, before: Para?, next: Para?) {
            goOn()
            val look = p.look
            if (look.breakBefore && (!fresh || strips.isNotEmpty())) next()
            fun alike(o: Para?) = o != null && look.contextual && o.look.style == look.style
            // Two alike with lines around them stand within the same lines.
            fun boxed(o: Para?) = o != null && look.borders != null && o.look.borders == look.borders && o.look.left == look.left && o.look.right == look.right
            // Space that Word chooses itself is none between the entries of a list.
            val listed = before != null && look.list != 0 && before.look.list != 0
            var gap = if (alike(before) || look.before == WordStyles.AUTO && (listed || fresh)) 0f else look.before
            if (listed && before!!.look.after == WordStyles.AUTO) after = 0f
            if (before != null && before.look.contextual && before.look.style == look.style) after = 0f
            // Like on a web page the larger one of two spaces counts, except in documents from before that was so.
            if (fresh && turned) gap = 0f else if (!fresh) gap = if (reader.addsSpaces) gap + after else max(gap, after)
            after = 0f
            // What begins with the end of a page has nothing on the old one, not even its number.
            val ends = p.ends
            if (ends.isNotEmpty()) {
                for (e in ends) { next(e.kind == 'p'); turned = false }
                if (ends.size == p.pieces.size) return
                gap = 0f
            }
            val lines = look.borders?.takeIf { b -> listOf(b.left, b.top, b.right, b.bottom).any { it != null && it.line.width > 0 } }
            fun Border?.room() = if (this == null || line.width == 0f) 0f else space + line.width
            val head = if (boxed(before)) lines?.across.room() else lines?.top.room()
            val foot = if (boxed(next)) 0f else lines?.bottom.room()
            val all = setter.tokens(p)
            var from = 0
            var first = true
            var tries = 0
            val floats = p.pieces.filterIsInstance<Piece.Floating>()
            while (true) {
                val start = y + gap + if (first) head else 0f
                val marked = zones.size
                if (first) for (f in floats) zone(f.thing, y + gap)?.let { zones += it }
                val set = ArrayList<Setter.Line>()
                val at = ArrayList<Pair<Float, Float>>()
                var fit = 0
                var over = 0
                var now = start
                val notes = ArrayList<Footnote>()
                var i = from
                var full = false
                while (true) {
                    val indent = look.left + if (i == 0) look.first else 0f
                    val (l, top) = free(p, all, i, now, indent)
                    set += l
                    at += top to now
                    now = top + l.height
                    for (k in l.from until l.to) (all[k].piece as? Piece.Note)?.let { notes += it.note }
                    i = l.to
                    val last = l.end == 'e' || i >= all.size
                    if (!full && fits(now + if (last) foot else 0f, notes)) fit++ else { full = true; over++ }
                    if (last || l.end == 'p' || l.end == 'c' || over >= 2) break
                }
                val ended = set.last().let { it.end == 'e' || it.to >= all.size }
                if (over > 0) {
                    if (look.keepLines && first && !fresh) fit = 0
                    if (look.widow && over == 1 && ended && fit > 0) fit--
                    if (look.widow && first && fit == 1 && set.size > 1) fit = 0
                    if (fit == 0 && (fresh || ++tries > 3)) fit = 1
                }
                if (fit == 0) {
                    while (zones.size > marked) zones.removeLastOrNull()
                    if (first && gap > 0 && !fresh) gap = 0f
                    next()
                    if (turned) gap = 0f
                    continue
                }
                if (first) for (f in floats) place(f.thing, y + gap)
                for (k in 0 until fit) {
                    val l = set[k]
                    val done = k == set.size - 1 && ended
                    val own = if (k == 0 && first) p.names.map { Name(0f, it) } + listOfNotNull(look.level?.let { v -> p.pieces.filterIsInstance<Piece.Words>().joinToString("") { it.text }.trim().take(200).takeIf { it.isNotEmpty() }?.let { Name(0f, it, v) } }) else emptyList()
                    var s = setter.strip(p, all, l, own)
                    val top = if (k == 0 && first) head else 0f
                    val low = if (done) foot else 0f
                    y = at[k].first - top
                    if (look.ground != null || lines != null) s = framed(s, look, lines, top, low, k == 0 && first && !boxed(before), done && !boxed(next), k == 0 && first && boxed(before))
                    put(s, left)
                }
                from = set[fit - 1].to
                val end = set[fit - 1].end
                first = false
                gap = 0f
                tries = 0
                if (from >= all.size) { if (end == 'p' || end == 'c') next(end == 'p'); break }
                next(end == 'p')
                if (end == 'p' || end == 'c') turned = false
            }
            after = look.after
        }

        /** To the next column or, when the [page] is over, to the next page. */
        open fun next(page: Boolean) = Unit

        /** The line that begins with [i] where there is room for it at [y] or further down. */
        private fun free(p: Para, all: ArrayList<Token>, i: Int, y: Float, indent: Float): Pair<Setter.Line, Float> {
            val right = max(width - p.look.right, indent + 8f)
            if (zones.isEmpty()) return setter.line(p, all, i, indent, right) to y
            var top = y
            var high = p.mark.size * Pen.PX * p.mark.high
            var last: Pair<Setter.Line, Float>? = null
            repeat(100) {
                val near = zones.filter { it.top < top + high - 0.5f && it.bottom > top + 0.5f && it.right > left + indent && it.left < left + right }
                val low = near.filter { it.whole }.maxOfOrNull { it.bottom }
                if (low != null) { top = low; return@repeat }
                var a = left + indent
                var best = a to a
                for (z in near.sortedBy { it.left }) { if (z.left - a > best.second - best.first) best = a to z.left; a = max(a, z.right) }
                if (left + right - a > best.second - best.first) best = a to left + right
                if (near.isNotEmpty() && best.second - best.first < 60) { top = near.minOf { it.bottom }; return@repeat }
                val l = setter.line(p, all, i, best.first - left, best.second - left)
                last = l to top
                // A line that is higher than thought may reach something else.
                if (l.height <= high + 0.5f) return l to top
                high = l.height
            }
            return last ?: (setter.line(p, all, i, indent, right) to top)
        }

        private fun framed(s: Strip, look: ParaLook, b: Borders?, top: Float, low: Float, opens: Boolean, closes: Boolean, between: Boolean): Strip {
            val high = top + s.height + low
            val l = look.left + min(look.first, 0f) - (b?.left?.space ?: 0f)
            val r = width - look.right + (b?.right?.space ?: 0f)
            val marks = ArrayList<Mark>()
            look.ground?.let { marks += Setter.block(l, 0f, r, high, it) }
            fun edge(e: Border?, x1: Float, y1: Float, x2: Float, y2: Float) { if (e != null && e.line.width > 0) marks += Setter.edge(e, x1, y1, x2, y2) }
            edge(b?.left, l, 0f, l, high)
            edge(b?.right, r, 0f, r, high)
            if (opens) edge(b?.top, l, 0f, r, 0f)
            if (between) edge(b?.across, l, 0f, r, 0f)
            if (closes) edge(b?.bottom, l, high, r, high)
            marks += Mark { pen, x, y -> for (m in s.marks) m.draw(pen, x, y + top) }
            return Strip(high, marks, s.notes, s.ways.map { Way(it.left, it.top + top, it.right, it.bottom + top, it.to) }, s.names)
        }

        // ---- Things with a place of their own -----------------------------------------------------

        /** From where to where the place reaches that [name] stands for. */
        protected open fun across(name: String): Pair<Float, Float> = left to left + width
        protected open fun down(name: String, para: Float): Pair<Float, Float> = if (name == "paragraph" || name == "line") para to para else 0f to 0f
        protected open val paperHeight get() = Float.MAX_VALUE

        private fun corner(a: Afloat, para: Float): Pair<Float, Float> {
            val (l, r) = across(a.fromX)
            val x = when (a.sideX) { "left", "inside" -> l; "center" -> (l + r - a.width) / 2; "right", "outside" -> r - a.width; else -> l + a.x }
            val (t, b) = down(a.fromY, para)
            val y = when (a.sideY) { "top", "inside" -> t; "center" -> (t + b - a.height) / 2; "bottom", "outside" -> b - a.height; else -> t + a.y }
            return x to if (a.height < paperHeight) min(y, paperHeight - a.height) else y
        }

        private fun zone(a: Afloat, para: Float): Zone? {
            if (a.wrap == Afloat.Wrap.NONE) return null
            val (x, y) = corner(a, para)
            return Zone(x - a.space[0], y - a.space[1], x + a.width + a.space[2], y + a.height + a.space[3], a.wrap == Afloat.Wrap.ABOVE)
        }

        private fun place(a: Afloat, para: Float) {
            val (x, y) = corner(a, para)
            float(Strip(a.height, listOf(Mark { pen, dx, dy -> pen.at(dx, dy, a.width, a.height) { a.parts.draw(pen, a.width, a.height, setter.formats) } })), x, y, a.behind)
        }

        private fun frame(f: Framed) {
            val table = f.blocks.singleOrNull() as? Table
            val wide = f.width ?: if (table != null) widths(table).sum() else f.blocks.maxOf { wants(it).second }.coerceIn(8f, width) + 1
            val inner = Flow(0f, wide)
            // Where it stands is said by the frame.
            inner.blocks(if (table != null) listOf(Table(table.widths, table.rows, 0f, Side.LEFT, table.isFixed, table.wanted ?: wide, null)) else f.blocks)
            val high = if (f.exact) f.height ?: inner.y else max(inner.y, f.height ?: 0f)
            val para = y + if (fresh) 0f else after
            // A long table goes on over the pages like any other.
            if (table != null && para + high > bottom && bottom < Float.MAX_VALUE) return table(table)
            val thing = Afloat(emptyList(), wide, high, f.fromX, f.sideX, f.x, f.fromY, f.sideY, f.y, Afloat.Wrap.AROUND, f.space, false, true)
            val (x, top) = corner(thing, para)
            zone(thing, para)?.let { zones += it }
            float(Strip(high, listOf(Mark { pen, dx, dy -> for (p in inner.strips) p.draw(pen, dx, dy) }), ways = inner.strips.flatMap { p -> p.strip.ways.map { Way(p.x + it.left, p.y + it.top, p.x + it.right, p.y + it.bottom, it.to) } }), x, top, false)
        }

        // ---- Tables -------------------------------------------------------------------------------

        private inner class Cell(val cell: Table.Cell, val x: Float, val width: Float, val strips: List<Placed>, val high: Float)
        private inner class Row(val row: Table.Row, val cells: List<Cell>) { var height = 0f }

        private fun table(t: Table) {
            if (!fresh) y += after
            after = 0f
            val widths = widths(t)
            val sum = widths.sum()
            val pad = if (reader.edgesInLine) 0f else t.rows[0].cells.firstOrNull()?.pads?.get(0) ?: 0f
            val x0 = left + when (t.side) { Side.CENTRE -> (width - sum) / 2; Side.RIGHT -> width - sum; else -> t.left - pad }
            val rows = t.rows.map { r ->
                var column = r.skip
                Row(r, r.cells.map { c ->
                    val from = min(column, widths.size)
                    column += c.span
                    val x = (0 until from).sumOf { widths[it].toDouble() }.toFloat()
                    val w = (from until min(column, widths.size)).sumOf { widths[it].toDouble() }.toFloat()
                    val flow = Flow(c.pads[0], max(w - c.pads[0] - c.pads[2], 4f))
                    flow.blocks(c.blocks)
                    Cell(c, x, w, flow.strips, flow.y + flow.after)
                })
            }
            for (r in rows) {
                val line = r.cells.maxOfOrNull { it.cell.borders.top?.line?.width ?: 0f } ?: 0f
                val need = r.cells.filter { !it.cell.opens }.maxOfOrNull { it.high + it.cell.pads[1] + it.cell.pads[3] } ?: 0f
                r.height = if (r.row.isExact && r.row.height > 0) r.row.height else max(max(need + line, r.row.height), 1f)
            }
            // What is in merged cells may need more than the rows have, and goes down through them.
            val spans = HashMap<Cell, Float>()
            val lent = HashMap<Cell, List<Placed>>()
            for ((i, r) in rows.withIndex()) for (c in r.cells) if (c.cell.opens) {
                val below = ArrayList<Pair<Row, Cell>>()
                for (k in i + 1 until rows.size) below += rows[k] to (rows[k].cells.firstOrNull { it.cell.merged && kotlin.math.abs(it.x - c.x) < 1 } ?: break)
                val last = below.lastOrNull()?.first ?: r
                val more = c.high + c.cell.pads[1] + c.cell.pads[3] - r.height - below.sumOf { it.first.height.toDouble() }.toFloat()
                if (more > 0 && !last.row.isExact) last.height += more
                val whole = r.height + below.sumOf { it.first.height.toDouble() }.toFloat()
                spans[c] = whole
                val offset = c.cell.pads[1] + level(c, whole)
                var top = 0f
                for ((row, cell) in listOf(r to c) + below) {
                    val end = top + row.height
                    lent[cell] = c.strips.filter { p -> (p.y + offset).let { (it >= top || row === r) && (it < end || row === last) } }.map { Placed(it.strip, it.x, it.y + offset - top) }
                    top = end
                }
            }
            val heads = rows.takeWhile { it.row.isHead }.let { h -> if (h.size == rows.size || h.sumOf { it.height.toDouble() } > 400) emptyList() else h }
            for ((i, r) in rows.withIndex()) {
                var parts = r.cells.map { c -> lent[c] ?: level(c, r.height).let { d -> c.strips.map { Placed(it.strip, it.x, it.y + c.cell.pads[1] + d) } } }
                var left = r.height
                while (true) {
                    val notes = parts.flatten().flatMap { it.strip.notes }
                    if (fits(y + left, notes)) { put(strip(r, parts, left), x0); break }
                    val room = bottom - y
                    val two = if (room > 20 && i >= heads.size && r.cells.none { lent.containsKey(it) }) divided(r, parts, room) else null
                    if (two != null) {
                        put(strip(r, two.first, room), x0)
                        parts = two.second
                        left = high(r, parts)
                    } else if (fresh) {
                        // Higher than a whole page, and nothing in it can be divided.
                        put(strip(r, parts, left), x0)
                        break
                    }
                    next()
                    if (i >= heads.size) for (h in heads) put(strip(h, h.cells.map { c -> c.strips.map { Placed(it.strip, it.x, it.y + c.cell.pads[1] + level(c, h.height)) } }, h.height), x0)
                    if (heads.isNotEmpty()) fresh = true
                }
            }
        }

        private fun high(r: Row, parts: List<List<Placed>>) = parts.withIndex().maxOf { (k, p) -> (p.maxOfOrNull { it.y + it.strip.height } ?: 0f) + r.cells[k].cell.pads[3] }

        /** What of a row fits into [room], and what goes on after it. Null when some cell would be left empty before. */
        private fun divided(r: Row, parts: List<List<Placed>>, room: Float): Pair<List<List<Placed>>, List<List<Placed>>>? {
            if (r.row.whole || r.row.isExact) return null
            var cut = false
            val two = parts.mapIndexed { k, all ->
                val here = ArrayList<Placed>()
                val rest = ArrayList<Placed>()
                var top = 0f
                for (p in all) {
                    if (rest.isEmpty() && p.y + p.strip.height <= room) { here += p; continue }
                    val own = if (rest.isEmpty()) p.strip.divide?.invoke(room - p.y) else null
                    if (rest.isEmpty()) top = if (own == null) p.y else p.y + p.strip.height - own.second.height
                    if (own != null) here += Placed(own.first, p.x, p.y)
                    rest += Placed(own?.second ?: p.strip, p.x, (if (own != null) 0f else p.y - top) + r.cells[k].cell.pads[1])
                }
                if (here.isEmpty() && all.isNotEmpty()) return null
                if (rest.isNotEmpty()) cut = true
                here to rest
            }
            return if (cut) two.map { it.first } to two.map { it.second } else null
        }

        private fun level(c: Cell, height: Float): Float {
            val free = max(height - c.high - c.cell.pads[1] - c.cell.pads[3], 0f)
            return when (c.cell.level) { 'm' -> free / 2; 'b' -> free; else -> 0f }
        }

        private fun strip(r: Row, parts: List<List<Placed>>, height: Float): Strip {
            val marks = ArrayList<Mark>()
            val lines = ArrayList<Mark>()
            val ways = ArrayList<Way>()
            val names = ArrayList<Name>()
            for ((k, c) in r.cells.withIndex()) {
                val b = c.cell.borders
                val right = c.x + c.width
                c.cell.ground?.let { marks += Setter.block(c.x, 0f, right, height, it) }
                fun edge(e: Border?, x1: Float, y1: Float, x2: Float, y2: Float) { if (e != null && e.line.width > 0) lines += Setter.edge(e, x1, y1, x2, y2) }
                edge(b.left, c.x, 0f, c.x, height)
                edge(b.right, right, 0f, right, height)
                if (!c.cell.merged) edge(b.top, c.x, 0f, right, 0f)
                if (!c.cell.opens) edge(b.bottom, c.x, height, right, height)
                for (p in parts[k]) {
                    ways += p.strip.ways.map { Way(c.x + p.x + it.left, p.y + it.top, c.x + p.x + it.right, p.y + it.bottom, it.to) }
                    names += p.strip.names.map { Name(p.y + it.at, it.text, it.level) }
                }
            }
            val text = Mark { pen, x, y ->
                for ((k, c) in r.cells.withIndex()) {
                    val draw = { for (p in parts[k]) p.draw(pen, x + c.x, y) }
                    if (r.row.isExact) pen.within(x + c.x, y, x + c.x + c.width, y + height, draw) else draw()
                }
            }
            return Strip(height, marks + text + lines, parts.flatten().flatMap { it.strip.notes }, ways, names).also { s ->
                s.divide = { room -> if (room < 10) null else divided(r, parts, room)?.let { (a, b) -> strip(r, a, room) to strip(r, b, high(r, b)) } }
            }
        }

        private fun widths(t: Table): FloatArray {
            val count = max(t.widths.size, t.rows.maxOf { r -> r.skip + r.cells.sumOf { it.span } }).coerceIn(1, 500)
            val w = FloatArray(count) { t.widths.getOrElse(it) { 0f } }
            val own = FloatArray(count)
            for (r in t.rows) {
                var k = r.skip
                for (c in r.cells) { if (c.span == 1 && k < count) own[k] = max(own[k], c.width ?: c.share?.times(width) ?: 0f); k += c.span }
            }
            // Some programs write a grid that has nothing to do with what the cells say.
            if (!t.isFixed || w.any { it == 0f }) for (k in 0 until count) if (own[k] > 0) w[k] = own[k]
            val wanted = t.share?.times(width) ?: t.wanted
            if (!t.isFixed || w.any { it == 0f }) {
                val least = FloatArray(count) { 4f }
                val most = FloatArray(count) { 4f }
                for (r in t.rows.take(500)) {
                    var k = r.skip
                    for (c in r.cells) {
                        if (c.span == 1 && k < count) for (b in c.blocks) {
                            val (a, z) = wants(b)
                            least[k] = max(least[k], a + c.pads[0] + c.pads[2] + 1)
                            most[k] = max(most[k], z + c.pads[0] + c.pads[2] + 1)
                        }
                        k += c.span
                    }
                }
                val room = wanted ?: max(width, w.sum())
                val open = (0 until count).filter { w[it] == 0f }
                if (open.isNotEmpty()) {
                    val rest = max(room - w.sum(), 0f)
                    val a = open.sumOf { least[it].toDouble() }.toFloat()
                    val z = open.sumOf { most[it].toDouble() }.toFloat()
                    for (k in open) w[k] = if (z <= rest && wanted == null) most[k] else if (z > a && rest > a) least[k] + (most[k] - least[k]) * (rest - a) / (z - a) else least[k]
                }
                if (!t.isFixed) {
                    // Each column is at least as wide as its longest word, as long as the others can spare something.
                    val lack = (0 until count).sumOf { max(least[it] - w[it], 0f).toDouble() }.toFloat()
                    if (lack > 0.5f) {
                        val spare = (0 until count).sumOf { max(w[it] - least[it], 0f).toDouble() }.toFloat()
                        val grows = max(room - w.sum(), 0f)
                        val give = if (spare > 0) ((lack - grows) / spare).coerceIn(0f, 1f) else 0f
                        val part = min((spare * give + grows) / lack, 1f)
                        for (k in 0 until count) w[k] = if (w[k] < least[k]) w[k] + (least[k] - w[k]) * part else w[k] - (w[k] - least[k]) * give
                    }
                }
            }
            val sum = w.sum()
            if (t.share != null && sum > 0) for (k in w.indices) w[k] *= t.share * width / sum
            return w
        }

        private fun wants(b: Block): Pair<Float, Float> = when (b) {
            is Para -> setter.wants(b).let { (a, z) -> min(a, 3000f) to min(z, 6000f) }
            is Table -> widths(b).sum().let { it to it }
            is Framed -> (b.width ?: 0f).let { it to it }
        }
    }

    // ---- Pages ------------------------------------------------------------------------------------

    private inner class Body : Flow(0f, 0f) {
        private lateinit var paper: Paper
        private lateinit var leaf: Leaf
        private var column = 0
        private var pageTop = 0f
        private var pageBottom = 0f
        /** Where the columns begin, which is further down when they come after other text. */
        private var columnTop = 0f
        private var deepest = 0f
        private val notes = ArrayList<Placed>()
        private var notesHigh = 0f
        private val seen = HashSet<Footnote>()
        /** The paper of each page, its number, and whether it is the first of its kind. */
        private val sheets = ArrayList<Triple<Paper, Int, Boolean>>()
        private var limit = Float.MAX_VALUE

        override val bottom get() = min(pageBottom - notesHigh, limit)
        override val paperHeight get() = paper.height

        override fun put(s: Strip, x: Float) {
            for (n in s.notes) if (seen.add(n)) note(n)
            leaf.main += Placed(s, x, y)
            y += s.height
            deepest = max(deepest, y)
            fresh = false
            turned = false
        }

        override fun float(s: Strip, x: Float, y: Float, behind: Boolean) { (if (behind) leaf.behind else leaf.front) += Placed(s, x, y) }

        override fun fits(until: Float, notes: List<Footnote>): Boolean {
            val more = notes.filter { it !in seen }
            if (more.isEmpty()) return until <= bottom + 0.5f
            // Long notes are cut rather than sent from page to page.
            val high = more.sumOf { min(set(it).second, (pageBottom - pageTop) / 2).toDouble() }.toFloat() + if (notesHigh == 0f) LINE else 0f
            return until + high <= bottom + 0.5f
        }

        private fun set(n: Footnote): Pair<List<Placed>, Float> = Flow(paper.left, paper.width - paper.left - paper.right).let { it.blocks(n.blocks); it.strips to it.y }

        private fun note(n: Footnote) {
            if (notesHigh == 0f) notesHigh = LINE
            val (all, high) = set(n)
            for (p in all) notes += Placed(p.strip, p.x, p.y + notesHigh)
            notesHigh += high
        }

        /** Notes go to the foot of the page when nothing can be added to it any more. */
        private fun endPage() {
            if (leaves.isEmpty()) return
            if (notesHigh > 0) {
                val top = pageBottom - notesHigh
                leaf.main += Placed(Strip(LINE, listOf(Setter.block(0f, LINE / 2, 192f, LINE / 2 + 0.7f, Styles.BLACK))), paper.left, top)
                for (p in notes) leaf.main += Placed(p.strip, p.x, top + p.y)
            }
            notes.clear()
            notesHigh = 0f
        }

        private fun newPage(first: Boolean) {
            endPage()
            if (leaves.size >= MOST_PAGES) throw NotSimpleException("size")
            val number = if (first && paper.number != null) paper.number!! else (sheets.lastOrNull()?.second ?: 0) + 1
            leaf = Leaf(paper.width, paper.height)
            leaves += leaf
            sheets += Triple(paper, number, first)
            setter.page = number
            setter.format = paper.format
            zones.clear()
            val head = margin(paper.heads, paper.headAt, number, first)
            val foot = margin(paper.feet, paper.footAt, number, first)
            // A margin below zero stays as it is, however high the head may be.
            pageTop = if (paper.top < 0) -paper.top else max(paper.top, head)
            pageBottom = paper.height - if (paper.bottom < 0) -paper.bottom else max(paper.bottom, foot)
            if (pageBottom - pageTop < 48) { pageTop = min(paper.height * 0.1f, 96f); pageBottom = paper.height - pageTop }
            columnTop = pageTop
            deepest = pageTop
            column = 0
            begin()
        }

        private fun margin(of: Map<String, List<Block>>, at: Float, number: Int, first: Boolean): Float {
            val all = pick(of, number, first)
            if (all.isEmpty()) return 0f
            val flow = Margin(paper)
            flow.blocks(all)
            return at + flow.y + flow.after
        }

        private fun pick(of: Map<String, List<Block>>, number: Int, first: Boolean): List<Block> =
            (if (first && paper.ownFirst) of["first"] else if (reader.evenPages && number % 2 == 0) of["even"] else of["default"]).orEmpty()

        private fun begin() {
            val (x, w) = paper.columns[column]
            left = paper.left + x
            width = w
            y = columnTop
            fresh = true
            after = 0f
        }

        override fun next() {
            if (column + 1 < paper.columns.size) { column++; begin() } else newPage(false)
            turned = true
        }

        override fun next(page: Boolean) { if (page) newPage(false) else next() }

        override fun across(name: String) = when (name) {
            "page" -> 0f to paper.width
            "margin" -> paper.left to paper.width - paper.right
            "leftMargin", "insideMargin" -> 0f to paper.left
            "rightMargin", "outsideMargin" -> paper.width - paper.right to paper.width
            else -> left to left + width
        }

        override fun down(name: String, para: Float) = when (name) {
            "page" -> 0f to paper.height
            "margin" -> pageTop to pageBottom
            "topMargin", "insideMargin" -> 0f to pageTop
            "bottomMargin", "outsideMargin" -> pageBottom to paper.height
            else -> para to para
        }

        fun all() {
            val parts = reader.parts
            for ((i, part) in parts.withIndex()) {
                val old = if (i > 0) paper else null
                paper = part.paper
                val goesOn = old != null && paper.starts == "continuous" && old.width == paper.width && old.height == paper.height
                if (goesOn) {
                    val top = deepest + if (paper.columns.size > 1 || old!!.columns.size > 1) after else 0f
                    if (top > bottom - 30) newPage(true) else {
                        val rest = after
                        columnTop = if (paper.columns.size > 1 || old!!.columns.size > 1) top else deepest
                        column = 0
                        val isTop = columnTop <= pageTop
                        begin()
                        fresh = isTop
                        after = if (paper.columns.size > 1 || old!!.columns.size > 1) 0f else rest
                    }
                } else {
                    newPage(true)
                    val odd = sheets.last().second % 2 == 1
                    if (paper.starts == "evenPage" && odd || paper.starts == "oddPage" && !odd) {
                        // An empty page stands before it.
                        leaves.add(leaves.size - 1, Leaf(paper.width, paper.height))
                        sheets += Triple(paper, sheets.last().second + 1, true)
                        setter.page = sheets.last().second
                    }
                }
                val page = leaves.size - 1
                val state = State()
                blocks(part.blocks)
                // Columns that something else follows are all equally long.
                if (paper.columns.size > 1 && leaves.size - 1 == page && parts.getOrNull(i + 1)?.paper?.starts == "continuous" && column < paper.columns.size) {
                    var low = columnTop
                    var high = pageBottom
                    repeat(9) {
                        val middle = (low + high) / 2
                        state.restore()
                        limit = middle
                        blocks(part.blocks)
                        if (leaves.size - 1 == page) high = middle else low = middle
                    }
                    state.restore()
                    limit = high
                    blocks(part.blocks)
                    if (leaves.size - 1 != page) { state.restore(); limit = Float.MAX_VALUE; blocks(part.blocks) }
                    limit = Float.MAX_VALUE
                }
                if (paper.level != 't') for (k in page until leaves.size) {
                    val low = leaves[k].main.maxOfOrNull { it.y + it.strip.height } ?: continue
                    val free = max(pageBottom - low, 0f)
                    for (p in leaves[k].main) p.y += if (paper.level == 'm') free / 2 else free
                }
            }
            if (reader.endnotes.isNotEmpty()) {
                y += 16f
                put(Strip(LINE, listOf(Setter.block(0f, LINE / 2, 192f, LINE / 2 + 0.7f, Styles.BLACK))), left)
                for (n in reader.endnotes) blocks(n.blocks)
            }
            endPage()
            setter.total = leaves.size
            for ((k, l) in leaves.withIndex()) margins(l, sheets[k])
        }

        /** What was there before something was tried. */
        private inner class State {
            private val count = leaves.size
            private val sizes = intArrayOf(leaf.main.size, leaf.behind.size, leaf.front.size, notes.size, zones.size)
            private val own = leaf
            private val at = floatArrayOf(y, deepest, notesHigh, after, columnTop, pageTop, pageBottom)
            private val notesSeen = HashSet(seen)
            private val wasFresh = fresh
            private val page = setter.page

            fun restore() {
                fun <T> cut(l: ArrayList<T>, n: Int) { while (l.size > n) l.removeAt(l.size - 1) }
                cut(leaves, count); cut(sheets, count)
                leaf = own
                cut(leaf.main, sizes[0]); cut(leaf.behind, sizes[1]); cut(leaf.front, sizes[2]); cut(notes, sizes[3])
                if (zones.size > sizes[4]) cut(zones, sizes[4])
                seen.clear(); seen += notesSeen
                columnTop = at[4]; pageTop = at[5]; pageBottom = at[6]
                column = 0
                begin()
                y = at[0]; deepest = at[1]; notesHigh = at[2]; after = at[3]
                fresh = wasFresh
                setter.page = page
            }
        }

        /** Head, foot and frame of a page, now that all pages are counted. */
        private fun margins(l: Leaf, sheet: Triple<Paper, Int, Boolean>) {
            paper = sheet.first
            setter.page = sheet.second
            setter.format = paper.format
            val under = ArrayList<Placed>()
            reader.ground?.let { under += Placed(Strip(l.height, listOf(Setter.block(0f, 0f, l.width, l.height, it))), 0f, 0f) }
            for ((all, isFoot) in listOf(pick(paper.heads, sheet.second, sheet.third) to false, pick(paper.feet, sheet.second, sheet.third) to true)) {
                if (all.isEmpty()) continue
                val flow = Margin(paper)
                flow.blocks(all)
                val dy = if (isFoot) paper.height - paper.footAt - flow.y - flow.after else paper.headAt
                under += flow.floats.map { (p, para) -> Placed(p.strip, p.x, if (para) p.y + dy else p.y) }
                under += flow.strips.map { Placed(it.strip, it.x, it.y + dy) }
            }
            paper.borders?.let { b ->
                fun from(e: Border?, edge: Float) = if (paper.bordersFromPage) e?.space ?: 0f else edge - (e?.space ?: 0f)
                val x1 = from(b.left, paper.left)
                val y1 = from(b.top, max(paper.top, 0f))
                val x2 = l.width - from(b.right, paper.right)
                val y2 = l.height - from(b.bottom, max(paper.bottom, 0f))
                val lines = ArrayList<Mark>()
                fun edge(e: Border?, xa: Float, ya: Float, xb: Float, yb: Float) { if (e != null && e.line.width > 0) lines += Setter.edge(e, xa, ya, xb, yb) }
                edge(b.left, x1, y1, x1, y2); edge(b.top, x1, y1, x2, y1); edge(b.right, x2, y1, x2, y2); edge(b.bottom, x1, y2, x2, y2)
                under += Placed(Strip(l.height, lines), 0f, 0f)
            }
            if (paper.line && paper.columns.size > 1) for (k in 1 until paper.columns.size) {
                val x = paper.left + (paper.columns[k].first + paper.columns[k - 1].let { it.first + it.second }) / 2
                val low = l.main.maxOfOrNull { it.y + it.strip.height } ?: continue
                under += Placed(Strip(l.height, listOf(Setter.edge(Border(Stroke(Styles.BLACK, 0.7f)), x, max(paper.top, 0f), x, low))), 0f, 0f)
            }
            l.behind.addAll(0, under)
        }
    }

    /** The head or foot of a page. Things in it know their place on the paper. */
    private inner class Margin(private val paper: Paper) : Flow(paper.left, paper.width - paper.left - paper.right) {
        /** Each with whether it goes with its paragraph. */
        val floats = ArrayList<Pair<Placed, Boolean>>()
        private var byPara = false

        override fun float(s: Strip, x: Float, y: Float, behind: Boolean) { floats += Placed(s, x, y) to byPara }

        override fun across(name: String) = when (name) {
            "page" -> 0f to paper.width
            "leftMargin", "insideMargin" -> 0f to paper.left
            "rightMargin", "outsideMargin" -> paper.width - paper.right to paper.width
            else -> left to left + width
        }

        override fun down(name: String, para: Float): Pair<Float, Float> {
            byPara = false
            return when (name) {
                "page" -> 0f to paper.height
                "margin" -> max(paper.top, 0f) to paper.height - max(paper.bottom, 0f)
                "topMargin", "insideMargin" -> 0f to max(paper.top, 0f)
                "bottomMargin", "outsideMargin" -> paper.height - max(paper.bottom, 0f) to paper.height
                else -> { byPara = true; para to para }
            }
        }
    }

    private companion object {
        /** The room for the line above the notes. */
        const val LINE = 12f
        const val MOST_PAGES = 5000
    }
}
