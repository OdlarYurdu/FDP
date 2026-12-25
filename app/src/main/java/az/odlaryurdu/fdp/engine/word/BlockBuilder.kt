package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.PRect
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Segments that stand on one line, from left to right. */
internal class Row(val parts: List<Segment>) {
    val size = parts.maxByOrNull { it.visible.size }!!.size
    val base = parts.maxByOrNull { it.visible.size }!!.base
    val x0 = parts.first().x0
    val x1 = parts.last().x1
    val top = base - size * 0.75f
    val bottom = base + size * 0.22f
    val chars = parts.flatMap { it.chars }
    val visible = parts.flatMap { it.visible }
    val firstWord: Float = parts.first().chars.takeWhile { it.c > 32 }.let { w -> if (w.isEmpty()) 0f else w.last().x1 - w.first().x0 }
    val allBold = visible.all { it.look.bold }
    val color = visible.groupingBy { it.look.color }.eachCount().maxBy { it.value }.key
    val leader = parts.any { LEADER.matches(it.text) } || LEADER_IN.containsMatchIn(parts.joinToString("") { it.text })

    companion object {
        val LEADER = Regex("""[.\s·…_]{4,}""")
        val LEADER_IN = Regex("""([.·…]\s?){5,}""")
    }
}

/** Puts the items of a page together to paragraphs, lists and tables. */
internal class BlockBuilder(private val page: PageItems) {

    // ---- Columns ------------------------------------------------------------------------------

    /** Cuts the page into strips, each of one column or of several. [top] is where the free space above begins. */
    fun bands(items: List<Item>, left: Float, right: Float, top: Float = Float.NaN): List<Band> {
        if (items.isEmpty()) return emptyList()
        val cut = columns(items, left, right) ?: return listOf(Band(listOf(ColumnBlocks(left, right, blocks(items, left, right, top)))))
        val before = items.subList(0, cut.from)
        val inside = items.subList(cut.from, cut.to)
        val above = bands(before, left, right, top)
        val y = before.maxOfOrNull { it.box.y1 } ?: top
        val l = inside.filter { it.box.centerX < cut.x }
        val r = inside.filter { it.box.centerX >= cut.x }
        val columns = listOf(l to (left to l.maxOf { it.box.x1 }), r to (r.minOf { it.box.x0 } to right)).flatMap { (part, edges) ->
            // A side can itself have two columns.
            val inner = columns(part, edges.first, edges.second)?.takeIf { it.from == 0 && it.to == part.size && it.even }
            if (inner == null) listOf(part to edges) else {
                val a = part.filter { it.box.centerX < inner.x }
                val b = part.filter { it.box.centerX >= inner.x }
                listOf(a to (edges.first to a.maxOf { it.box.x1 }), b to (b.minOf { it.box.x0 } to edges.second))
            }
        }.map { (p, e) -> ColumnBlocks(e.first, e.second, blocks(p, e.first, e.second, y), p.maxOf { it.box.y1 }) }
        return above + Band(columns) + bands(items.subList(cut.to, items.size), left, right, inside.maxOf { it.box.y1 })
    }

    /** Items [from] until [to] stand left and right of [x]. [even] when both sides are running text. */
    private class Cut(val x: Float, val from: Int, val to: Int, val even: Boolean, val score: Float)

    private fun columns(items: List<Item>, left: Float, right: Float): Cut? {
        titled(items)?.let { return it }
        if (items.size < 6) return null
        val width = right - left
        var best: Cut? = null
        var x = left + width * 0.2f
        while (x < left + width * 0.8f) {
            var from = 0
            for (i in 0..items.size) {
                val crosses = i == items.size || items[i].box.let { it.x0 < x - 1 && it.x1 > x + 1 }
                if (!crosses) continue
                if (i - from >= 6) cut(items, from, i, x)?.let { if (it.score > (best?.score ?: 0f)) best = it }
                from = i + 1
            }
            x += 3f
        }
        return best
    }

    /** A large title at the left with a few lines of text at its right side. */
    private fun titled(items: List<Item>): Cut? {
        val first = items.indexOfFirst { it is TextItem }
        val texts = items.drop(max(first, 0)).takeWhile { it is TextItem }.map { (it as TextItem).segment }
        if (first < 0 || texts.size < 3) return null
        val big = texts.maxOf { it.size }
        val n = texts.indexOfLast { it.size == big } + 1
        val title = texts.filter { it.size == big }
        val text = texts.filter { it.size < big * 0.8f }
        val x0 = text.minOfOrNull { it.x0 } ?: return null
        if (title.size > 3 || text.size < 2 || title.size + text.size != texts.size || n == 0 || text.any { it.x0 - x0 > 2 || it.size != text[0].size } || text.none { it.visible.size > 25 }) return null
        if (x0 - title.maxOf { it.x1 } < big * 0.6f || title.none { t -> t.box.y1 > text.minOf { it.box.y0 } && t.box.y0 < text.maxOf { it.box.y1 } }) return null
        return Cut((x0 + title.maxOf { it.x1 }) / 2, first, first + texts.size, false, 1f)
    }

    private fun cut(items: List<Item>, start: Int, end: Int, x: Float): Cut? {
        var from = start
        var to = end
        fun side(leftSide: Boolean) = items.subList(from, to).filter { (it.box.centerX < x) == leftSide }
        fun lines(i: List<Item>) = i.filterIsInstance<TextItem>().map { it.segment }
        var l = side(true)
        var r = side(false)
        fun fitting(): Boolean = l.isNotEmpty() && r.isNotEmpty() && r.minOf { it.box.x0 } - l.maxOf { it.box.x1 } >= 7f
        if (!fitting()) return null
        val a = isProse(lines(l)) || isProse(lines(r)) && isProse(lines(l), ragged = true)
        val b = isProse(lines(r)) || a && isProse(lines(r), ragged = true)
        if (a && b) return Cut(x.let { (l.maxOf { i -> i.box.x1 } + r.minOf { i -> i.box.x0 }) / 2 }, from, to, true, min(lines(l).size, lines(r).size) * 2f)
        if (!a && !b) return null
        // Running text next to a table or a picture with its caption.
        val other = if (a) r else l
        val size = lines(if (a) l else r).first().size
        val top = other.minOf { it.box.y0 } - size * 1.4f
        val bottom = other.maxOf { it.box.y1 }
        while (from < to && items[from].box.y0 < top && items[from] !in other) from++
        var last = from
        var y = bottom
        for (i in from until to) {
            val box = items[i].box
            if (box.y0 > y + size * 0.7f && box.y0 > bottom) break
            y = max(y, box.y1)
            last = i + 1
        }
        to = last
        l = side(true)
        r = side(false)
        if (!fitting()) return null
        val prose = lines(if (a) l else r)
        val beside = lines(if (a) r else l)
        val solid = (if (a) r else l).any { it is PictureItem || it is GridItem }
        if (prose.size < 5 || beside.size < (if (solid) 1 else 3) || !isProse(prose)) return null
        // Cells of a table stand on the same lines as the text next to them.
        val level = beside.count { s -> prose.any { abs(it.base - s.base) < s.size * 0.12f } }
        if (!solid && level > beside.size * 0.6f) return null
        return Cut((l.maxOf { it.box.x1 } + r.minOf { it.box.x0 }) / 2, from, to, false, min(prose.size, beside.size + if (solid) 3 else 0).toFloat())
    }

    /** Lines of running text have the same length; words in a table do not. [ragged] text only has long lines. */
    private fun isProse(lines: List<Segment>, ragged: Boolean = false): Boolean {
        if (lines.size < 5) return false
        val widths = lines.map { it.x1 - it.x0 }.sorted()
        val usual = widths[widths.size * 4 / 5]
        val full = lines.count { it.x1 - it.x0 > usual * (if (ragged) 0.7f else 0.88f) && it.visible.size > 17 }
        return full >= 4 && full > lines.size * (if (ragged) 0.6f else 0.4f)
    }

    // ---- Slides -------------------------------------------------------------------------------

    /** Text that belongs together, as in one box of a slide. */
    private class Group(val items: List<Item>) {
        val box = items.map { it.box }.reduce(PRect::union)
        val size = items.maxOf { (it as? TextItem)?.segment?.size ?: 0f }
    }

    private fun groups(items: List<Item>): List<Group> {
        // Lines below each other first.
        var groups = ArrayList<List<Segment>>()
        for (s in items.filterIsInstance<TextItem>().map { it.segment }.sortedBy { it.base }) {
            val home = groups.filter { g ->
                g.takeLast(4).any { a ->
                    val large = max(a.size, s.size)
                    if (abs(a.base - s.base) < large * 0.3f) s.x0 - a.x1 < large && a.x0 - s.x1 < large
                    else min(a.x1, s.x1) > max(a.x0, s.x0) && min(a.size, s.size) > large * 0.75f && s.base - a.base < large * 2.3f
                }
            }
            groups = ArrayList(groups - home.toSet())
            groups += (home.flatten() + s).sortedBy { it.base }
        }
        // Then list marks and what stands behind a tab with the text beside it.
        while (true) {
            val pair = groups.firstNotNullOfOrNull { l -> groups.firstOrNull { it !== l && beside(l, it) }?.let { l to it } } ?: break
            groups -= setOf(pair.first, pair.second)
            groups += (pair.first + pair.second).sortedBy { it.base }
        }
        return (groups.map { g -> Group(g.map(::TextItem)) } + items.filter { it !is TextItem }.map { Group(listOf(it)) }).sortedBy { it.box.y0 }
    }

    private fun beside(l: List<Segment>, r: List<Segment>): Boolean {
        val size = r.maxOf { it.size }
        val gap = r.minOf { it.x0 } - l.maxOf { it.x1 }
        if (gap < -size * 0.3f || gap > size * 3f) return false
        fun List<Segment>.follow(o: List<Segment>) = all { s -> o.any { abs(it.base - s.base) < size * 0.3f } }
        return l.follow(r) && (l.all { it.visible.size <= 5 && it.x1 - it.x0 < size * 2.5f } || r.follow(l) && l.all { it.visible.size <= 20 })
    }

    /** The blocks of a slide, so that every text stands where it did. [top] is where the page or the cell begins. */
    fun slide(items: List<Item>, left: Float, right: Float, top: Float): List<Block> = place(groups(items), left, right, top)

    private fun place(groups: List<Group>, left: Float, right: Float, top: Float): List<Block> {
        val result = ArrayList<Block>()
        var y = top
        for (strip in strips(groups, { it.box.y0 }, { it.box.y1 }) { g, end -> g.box.y0 > end - g.size * 0.15f }) {
            val columns = strips(strip, { it.box.x0 }, { it.box.x1 }) { g, end -> g.box.x0 > end + 2 }
            if (columns.size < 2) {
                for (g in strip) y = put(result, g, left, right, y)
                continue
            }
            // Boxes beside each other stand in the cells of a table without lines.
            val bare = Borders(null, null, null, null)
            val from = strip.minOf { it.box.y0 }
            val start = max(top, from - strip.maxOf { it.size } * 0.5f).coerceAtLeast(y)
            val xs = columns.map { c -> c.minOf { it.box.x0 } } + right
            val cells = columns.mapIndexed { i, c -> Cell(0, i, 1, 1, place(c, xs[i], max(xs[i + 1] - 6f, c.maxOf { it.box.x1 }), start), null, bare, false) }
            result += TableBlock(xs[0] - left, xs.zipWithNext { a, b -> max(b - a, 12f) }, listOf(1f), cells, start - y, margin = 0f)
            y = max(y, strip.maxOf { it.box.y1 })
        }
        return result
    }

    /** Puts together what stands on the same strip of the slide; [apart] tells whether a group begins behind the end of the last strip. */
    private fun strips(groups: List<Group>, from: (Group) -> Float, to: (Group) -> Float, apart: (Group, end: Float) -> Boolean): List<List<Group>> {
        val result = ArrayList<ArrayList<Group>>()
        var end = 0f
        for (g in groups.sortedBy(from)) {
            val new = result.isEmpty() || apart(g, end)
            if (new) result += arrayListOf(g) else result.last() += g
            end = if (new) to(g) else max(end, to(g))
        }
        return result.map { r -> r.sortedBy { it.box.y0 } }
    }

    /** Adds one text to [result] and returns its lower edge. */
    private fun put(result: MutableList<Block>, g: Group, left: Float, right: Float, y: Float): Float {
        val lines = rows(g.items.filterIsInstance<TextItem>().map { it.segment })
        // A line in the middle stays there when it gets longer.
        val middle = lines.isNotEmpty() && lines.all { abs((it.x0 + it.x1) / 2 - (left + right) / 2) < 3f } && lines.any { it.x0 - left > it.size }
        val centers = lines.map { (it.x0 + it.x1) / 2 }
        // Lines around one axis need room beside them to be seen as centered.
        val pad = if (!middle && lines.size > 1 && centers.max() - centers.min() < g.size * 0.2f && lines.maxOf { it.x0 } - lines.minOf { it.x0 } > g.size * 0.4f) g.size * 1.3f else 0f
        val x0 = if (middle) left else g.box.x0 - pad
        val x1 = if (middle) right else g.box.x1 + pad
        val own = blocks(g.items, x0, x1, y)
        // Text of several lines is as wide as its box was; a single line may grow.
        val free = if (lines.size < 2 || middle) 0f else max(0f, right - x1 - g.size * 0.35f)
        for (b in own) when (b) {
            is ParagraphBlock -> {
                b.left += x0 - left
                b.left = max(b.left, 0f)
                if (b.lineCount > 1) b.right += free
                b.exact = true
                b.tabs = b.tabs.map { TabStop(it.at + x0 - left, it.align, it.dots) }
            }
            is TableBlock -> b.left += x0 - left
            is ColumnBreak -> Unit
        }
        // Text at the very bottom must not fall onto the next page.
        val over = g.box.y1 + g.size * 0.4f - page.height
        if (over > 0) (own.firstOrNull() as? ParagraphBlock)?.let { it.before = max(0f, it.before - over) }
        result += own
        val last = own.lastOrNull() as? ParagraphBlock ?: return g.box.y1
        val font = last.runs.filterIsInstance<TextRun>().firstOrNull()?.look?.look?.font ?: return g.box.y1
        return g.box.y1 + max(0f, (last.leading ?: 0f) - last.size * FontNames.lineHeight(font))
    }

    // ---- One column ---------------------------------------------------------------------------

    fun blocks(items: List<Item>, left: Float, right: Float, top: Float = Float.NaN): List<Block> {
        val result = ArrayList<Block>()
        /** Lower edge of what has been put out so far. */
        var y = top
        val lines = ArrayList<RuleItem>()
        val texts = ArrayList<Segment>()
        val beside = ArrayList<PictureItem>()
        fun gap(top: Float) = if (y.isNaN()) 0f else max(0f, top - y)
        fun flushText() {
            if (texts.isEmpty() && lines.isEmpty()) return
            y = text(result, rows(texts), lines.toList(), left, right, y, beside)
            texts.clear()
            lines.clear()
            beside.clear()
        }
        val pictures = items.filterIsInstance<PictureItem>()
        val floating = pictures.filter { p ->
            val level = items.filterIsInstance<TextItem>().filter { it.box.centerY in p.box.y0..p.box.y1 && !p.box.contains(it) }
            // Beside a single line only when that ends long before the picture, as a title does.
            p.box.width < (right - left) * 0.75f && (level.size >= 2 || level.size == 1 && level[0].segment.let { it.x1 < p.box.x0 - it.size * 3 })
        }.toSet()
        // Room above the text beside a picture counts from the upper edge of the picture.
        if (y.isNaN() && items.first() in floating) y = items.first().box.y0
        var row = ArrayList<PictureItem>()
        fun flushPictures() {
            if (row.isEmpty()) return
            flushText()
            val top = row.minOf { it.box.y0 }
            val sorted = row.sortedBy { it.box.x0 }
            val from = sorted.first().box.x0
            val to = sorted.last().box.x1
            val room = right - left
            val total = sorted.sumOf { it.box.width.toDouble() }.toFloat()
            val k = min(1f, room / max(total, 1f))
            val spread = sorted.size > 1 && k == 1f
            val runs = sorted.flatMapIndexed { i, p ->
                val run = PictureRun(p.picture, p.box.width * k, p.box.height * k)
                if (i == 0) listOf(run) else if (spread) listOf(TabRun, run) else listOf(TextRun(" ", plain(11f)), run)
            }
            val align = if (spread) Align.LEFT else if (abs((from + to) / 2 - (left + right) / 2) < 6f && from - left > 4f) Align.CENTER else if (right - to < 3f && from - left > room * 0.3f) Align.RIGHT else Align.LEFT
            result += ParagraphBlock(runs, align, left = if (spread) max(0f, from - left) else if (align == Align.LEFT && k == 1f) max(0f, min(from - left, room - total)) else 0f, before = gap(top), size = 11f, tabs = if (spread) sorted.drop(1).map { TabStop(it.box.x0 - left) } else emptyList())
            y = row.maxOf { it.box.y1 }
            row = ArrayList()
        }
        for (item in items) {
            if (item is PictureItem && item !in floating) {
                if (row.isNotEmpty() && item.box.y0 > row.maxOf { it.box.y1 } - 2) flushPictures()
                row += item
                continue
            }
            if (row.isNotEmpty() && item !is PictureItem && item.box.centerY > row.maxOf { it.box.y1 }) flushPictures()
            when (item) {
                is TextItem -> texts += item.segment
                is PictureItem -> beside += item
                is GridItem -> {
                    flushPictures()
                    flushText()
                    result += table(item, left).also { it.before = gap(item.box.y0) }
                    y = item.box.y1
                }
                is FormulaItem -> {
                    flushPictures()
                    flushText()
                    var above = item.box.y0
                    for ((formula, number) in item.lines) {
                        result += equation(formula, number, left, right, if (y.isNaN()) 0f else max(0f, min(formula.box.y0, above) - y - formula.size * 0.2f))
                        y = formula.box.y1
                        above = Float.MAX_VALUE
                    }
                    y = item.box.y1
                }
                is RuleItem -> lines += item
            }
        }
        flushPictures()
        flushText()
        // Pictures without text next to them any more.
        beside.forEach { result += ParagraphBlock(listOf(PictureRun(it.picture, min(it.box.width, right - left), it.box.height * min(1f, (right - left) / it.box.width))), size = 11f) }
        return result
    }

    /** An equation in the middle of the column, or as far from its edge as it was printed. */
    private fun equation(formula: Formula, number: Segment?, left: Float, right: Float, before: Float): Block {
        val box = formula.box
        val centered = abs(box.centerX - (left + right) / 2) < max(formula.size * 2f, (right - left) * 0.07f) || box.width > (right - left) * 0.8f
        val align = if (centered) Align.CENTER else Align.LEFT
        fun line(indent: Float) = ParagraphBlock(listOf(MathRun(formula, alone = true)), align, left = if (centered) 0f else indent, size = formula.size)
        if (number == null) return line(max(0f, box.x0 - left)).also { it.before = before }
        // Word has no place for a number beside an equation, so both stand in cells without borders.
        val room = number.x1 - number.x0 + formula.size * 0.6f
        val first = number.x0 < box.x0
        val other = if (centered) min(room, max(2f, right - left - room - box.width - formula.size)) else 2f
        val columns = (if (first) listOf(room, right - left - room - other, other) else listOf(other, right - left - room - other, room))
        val text = ParagraphBlock(runs(number.chars, number.size), if (first) Align.LEFT else Align.RIGHT, size = number.size)
        val bare = Borders(null, null, null, null)
        fun cell(at: Int, blocks: List<Block>) = Cell(0, at, 1, 1, blocks, null, bare, middle = true)
        val equation = line(max(0f, box.x0 - left - columns[0]))
        return TableBlock(0f, columns, listOf(box.height), if (first) listOf(cell(0, listOf(text)), cell(1, listOf(equation)), cell(2, emptyList())) else listOf(cell(0, emptyList()), cell(1, listOf(equation)), cell(2, listOf(text))), before, margin = 0f)
    }

    private fun PRect.contains(item: Item) = item.box.centerX in x0..x1 && item.box.centerY in y0..y1
    private fun plain(size: Float) = RunLook(Look("Calibri", bold = false, italic = false, color = 0), size)

    fun rows(segments: List<Segment>): List<Row> {
        val rows = ArrayList<ArrayList<Segment>>()
        for (s in segments.sortedBy { it.base }) {
            val row = rows.takeLast(4).firstOrNull { r ->
                r.any { o -> abs(o.base - s.base) < min(o.size, s.size) * 0.35f || min(o.size, s.size) < max(o.size, s.size) * 0.8f && s.base in o.base - o.size * 0.6f..o.base + o.size * 0.25f } &&
                    r.none { o -> s.x0 < o.x1 - 1 && o.x0 < s.x1 - 1 }
            }
            if (row != null) row += s else rows += arrayListOf(s)
        }
        return rows.map { Row(it.sortedBy { s -> s.x0 }) }.sortedBy { it.base }
    }

    // ---- Text ---------------------------------------------------------------------------------

    /** Adds the text to [result] and returns its lower edge. */
    private fun text(result: MutableList<Block>, rows: List<Row>, rules: List<RuleItem>, left: Float, right: Float, above: Float, pictures: List<PictureItem>): Float {
        var y = above
        var i = 0
        var run = ArrayList<Row>()
        val waiting = pictures.toMutableList()
        val lines = ArrayDeque(rules.sortedBy { it.box.y0 })
        fun flush() {
            if (run.isEmpty()) return
            val column = column(run, left, right)
            for (g in paragraphs(run, column)) {
                val own = waiting.filter { it.box.y0 < g.last().bottom }
                waiting -= own.toSet()
                val p = paragraph(g, column, left, right, own)
                // Word puts the space between lines below them.
                val natural = p.size * FontNames.lineHeight(g.first().parts.maxBy { it.visible.size }.visible.first().look.font)
                p.before = if (y.isNaN()) 0f else max(0f, g.first().base - y - (natural - p.size * 0.22f))
                result += p
                y = g.last().bottom + max(0f, (p.leading ?: natural) - natural)
            }
            run = ArrayList()
        }
        fun rulesUntil(bottom: Float) {
            while (lines.isNotEmpty() && lines.first().box.centerY < bottom) {
                flush()
                val r = lines.removeFirst()
                val gap = if (y.isNaN()) 0f else max(0f, r.box.centerY - y)
                val last = result.lastOrNull()
                if (last is ParagraphBlock && !y.isNaN() && gap < 30f && last.ruleBelow == null && last.runs.any { it is TextRun } && last.left < 2f && last.right < 2f && r.box.width > (right - left) * 0.85f) last.ruleBelow = Line(r.color, gap, r.thick)
                else result += ParagraphBlock(emptyList(), left = max(0f, r.box.x0 - left), right = max(0f, right - r.box.x1), size = 1f, before = max(0f, gap - 1.5f)).also { it.ruleBelow = Line(r.color, 0f, r.thick) }
                y = r.box.centerY
            }
        }
        while (i < rows.size) {
            val n = max(looseTable(rows, i), ruledTable(rows, i, lines))
            if (n == 0) {
                rulesUntil(rows[i].base - rows[i].size * 0.4f)
                run += rows[i++]
                continue
            }
            val part = rows.subList(i, i + n)
            rulesUntil(part.first().top - part.first().size)
            flush()
            val own = lines.filter { it.box.centerY < part.last().bottom + part.last().size * 0.9f }
            lines -= own.toSet()
            result += looseTable(part, left, own).also { it.before = if (y.isNaN()) 0f else max(0f, part.first().top - y) }
            y = max(part.last().bottom, own.lastOrNull()?.box?.y1 ?: 0f)
            i += n
        }
        flush()
        rulesUntil(Float.MAX_VALUE)
        if (waiting.isNotEmpty()) result += waiting.map { ParagraphBlock(listOf(PictureRun(it.picture, min(it.box.width, right - left), it.box.height * min(1f, (right - left) / it.box.width))), size = 11f) }
        return y
    }

    /** What the lines of a column have in common. */
    private class Column(val left: Float, val right: Float, val justified: Boolean, val leadings: Map<Int, Float>)

    private fun key(size: Float) = (size * 2 + 0.5f).toInt()

    private fun column(rows: List<Row>, left: Float, right: Float): Column {
        val long = rows.filter { it.x1 - it.x0 > (right - left) * 0.5f && it.parts.size == 1 }
        val edge = long.maxOfOrNull { it.x1 } ?: right
        val justified = long.size >= 4 && long.count { edge - it.x1 < 1.6f } > long.size * 0.55f
        val leadings = rows.zipWithNext().filter { (a, b) -> key(a.size) == key(b.size) && b.base - a.base in a.size * 0.9f..a.size * 2.2f }
            .groupBy({ key(it.first.size) }, { it.second.base - it.first.base })
            .mapValues { (_, d) -> d.groupBy { (it * 2).toInt() }.maxBy { it.value.size }.value.average().toFloat() }
        return Column(left, max(edge, rows.maxOf { it.x1 }.coerceAtMost(right)), justified, leadings)
    }

    private fun paragraphs(rows: List<Row>, column: Column): List<List<Row>> {
        val result = ArrayList<ArrayList<Row>>()
        rows.forEachIndexed { i, row ->
            val last = result.lastOrNull()
            if (last != null && continues(last, row, column, edge(rows, i - 1, column))) last += row else result += arrayListOf(row)
        }
        return result
    }

    /** Where the lines around row [i] end. An abstract or a quotation can be narrower than the column. */
    private fun edge(rows: List<Row>, i: Int, column: Column): Float {
        val row = rows[i]
        val near = rows.subList(max(0, i - 8), min(rows.size, i + 9)).filter { abs(it.x0 - row.x0) < row.size * 1.6f && key(it.size) == key(row.size) && it.parts.size == 1 }
        val end = near.maxOfOrNull { it.x1 } ?: return column.right
        val agree = near.count { it.x1 > end - row.size * 0.35f }
        return if (near.size >= 3 && agree >= 3 && agree >= near.size / 2 && end - row.x0 > (column.right - column.left) * 0.4f) end else column.right
    }

    private fun centered(r: Row, c: Column) = abs((r.x0 + r.x1) / 2 - (c.left + c.right) / 2) < r.size * 0.6f && r.x0 - c.left > r.size

    private fun continues(run: List<Row>, next: Row, column: Column, edge: Float): Boolean {
        val last = run.last()
        val size = last.size
        if (abs(next.size - size) > size * 0.08f) return false
        val step = next.base - last.base
        if (step < size * 0.7f || step > size * 2.3f) return false
        val usual = if (run.size > 1) last.base - run[run.size - 2].base else column.leadings[key(size)]
        if (usual != null && step > usual * 1.18f + 0.3f) return false
        if (last.leader || next.leader) return false
        val first = run.first()
        val listed = marker(first) != null
        val number = marker(next)
        if (number != null) {
            // "... we first (1) measured": a sentence that is not over at the end of a full line goes on, whatever it goes on with.
            // Nor does a dash at the start of a line make a list by itself.
            val dash = next.visible.first().c.let { it == 0x2013 || it == 0x2014 || it == '-'.code }
            val inside = (number.number != null || dash) && if (listed) next.x0 > markerEnd(first) - 1
            else abs(next.x0 - last.x0) < 1.5f && last.x1 + next.firstWord + last.size * 0.3f > edge && last.visible.last().c.let { Character.isLetterOrDigit(it) || it == ','.code || number.prefix == "(" && it == ':'.code }
            if (!inside) return false
        }
        // A few bold words on a line of their own are a heading.
        val short = last.x1 < edge - size * 2
        if (short && last.allBold != next.allBold && run.size <= 3 && run.all { it.allBold == last.allBold }) return false
        if (short && last.color != next.color && run.all { r -> r.visible.all { it.look.color == last.color } } && next.visible.all { it.look.color == next.color }) return false
        if (last.parts.size > 1 && next.parts.size > 1) return false
        val room = last.size * 0.3f
        if (centered(first, column) && centered(next, column) && run.all { centered(it, column) }) {
            // Names under each other are lines of their own; a long title goes on.
            if (abs(first.x0 - next.x0) > 1.5f) return last.x1 - last.x0 > (column.right - column.left) * 0.45f
        }
        val body = if (listed) markerEnd(first) else if (run.size > 1) last.x0 else Float.NaN
        if (!body.isNaN()) {
            if (abs(next.x0 - body) > size * 0.7f) return false
        } else {
            // The second line decides whether the first one is indented or hangs out.
            if (next.x0 - first.x0 > size * 5 || first.x0 - next.x0 > size * 5) return false
            if (next.x0 > first.x0 + size * 0.7f && next.x0 < first.x0 + size * 2.2f && abs(first.x0 - column.left) < 2f && first.x1 >= column.right - size * 2 && column.justified) return false
        }
        // The line had room for the next word: it was ended on purpose.
        if (last.x1 + next.firstWord + room > edge) return true
        // Lines are not equally long in ragged text; a sentence that is not over goes on.
        return last.visible.size > 20 && last.x1 - last.x0 > (edge - last.x0) * 0.6f && Character.isLetter(last.visible.last().c) && Character.isLowerCase(next.visible.first().c)
    }

    // ---- List markers -------------------------------------------------------------------------

    private class Marker(val number: Int?, val format: NumberFormat, val prefix: String, val suffix: String, val length: Int)

    private fun marker(row: Row): Marker? {
        val chars = row.chars
        val first = chars.first()
        val rest = chars.drop(1).firstOrNull { it.c > 32 } ?: return null
        val gap = rest.x0 - first.x1
        // An arrow is more often a sign between two words. In front of a list there is a wider gap behind it.
        if (first.c in BULLETS && gap > first.size * (if (first.c in ARROWS) 0.4f else 0.15f)) return Marker(null, NumberFormat.BULLET, String(Character.toChars(symbol(first.c))), "", 1)
        val head = buildString { for (c in chars.take(9)) appendCodePoint(c.c) }
        val m = NUMBERED.find(head) ?: return null
        val end = m.groupValues[1].length + m.groupValues[2].length + m.groupValues[3].length
        val value = m.groupValues[2]
        val after = chars.drop(end).firstOrNull { it.c > 32 } ?: return null
        if (after.x0 - chars[end - 1].x1 < first.size * 0.15f) return null
        val (number, format) = when {
            value[0].isDigit() -> value.toInt() to NumberFormat.DECIMAL
            value.length > 1 || value == "i" -> (ROMAN.indexOf(value) + 1).takeIf { it > 0 }?.let { it to NumberFormat.LOWER_ROMAN } ?: return null
            value[0].isLowerCase() -> value[0] - 'a' + 1 to NumberFormat.LOWER_LETTER
            else -> value[0] - 'A' + 1 to NumberFormat.UPPER_LETTER
        }
        // "A. Smith" is a name and "I. " hardly ever a list.
        if (format == NumberFormat.UPPER_LETTER && m.groupValues[3] == ".") return null
        return Marker(number, format, m.groupValues[1], m.groupValues[3], end)
    }

    private fun markerEnd(row: Row): Float {
        val m = marker(row) ?: return row.x0
        return row.chars.drop(m.length).first { it.c > 32 }.x0
    }

    // ---- Paragraph ----------------------------------------------------------------------------

    private fun paragraph(rows: List<Row>, column: Column, left: Float, right: Float, pictures: List<PictureItem>): ParagraphBlock {
        val first = rows.first()
        val size = rows.maxByOrNull { it.visible.size }!!.size
        val width = column.right - column.left
        val mark = marker(first)
        val lefts = rows.map { it.x0 }
        val rights = rows.map { it.x1 }
        fun List<Float>.agree(t: Float = size * 0.16f) = isEmpty() || max() - min() <= t
        val centers = rows.map { (it.x0 + it.x1) / 2 }
        val align = when {
            mark != null -> if (column.justified && rows.size > 1) Align.JUSTIFY else Align.LEFT
            rows.size == 1 -> when {
                first.parts.size > 1 -> Align.LEFT
                centered(first, column) && first.x0 - column.left > size * 1.5f -> Align.CENTER
                column.right - first.x1 < 2f && first.x0 - column.left > width * 0.35f -> Align.RIGHT
                else -> Align.LEFT
            }
            lefts.drop(1).agree() && rights.dropLast(1).let { r -> r.count { rights.max() - it < size * 0.25f } >= r.size * 0.75f } && (rows.size > (if (page.slide) 4 else 2) || column.justified && column.right - first.x1 < 1.6f) -> Align.JUSTIFY
            lefts.agree() || rows.size > 2 && lefts.drop(1).agree() -> Align.LEFT
            centers.agree(size * 0.5f) -> Align.CENTER
            rights.agree() && lefts.min() - column.left > size -> Align.RIGHT
            else -> Align.LEFT
        }
        val leading = if (rows.size > 1) (rows.last().base - first.base) / (rows.size - 1) else column.leadings[key(size)]
        val body = when {
            mark != null -> markerEnd(first)
            rows.size > 1 -> lefts.drop(1).min()
            else -> first.x0
        }
        val flush = align == Align.CENTER || align == Align.RIGHT
        fun clean(v: Float) = if (abs(v) < 1.5f) 0f else v
        // Centered lines keep their length, so that they break where they did.
        val several = align == Align.CENTER && rows.size > 1
        val half = rows.maxOf { it.x1 - it.x0 } / 2 + size
        val middle = centers.average().toFloat()
        val inset = if (several) max(0f, middle - half - left) else 0f
        val indent = if (flush) inset else clean(body - left)
        val hang = if (flush) 0f else clean(first.x0 - body)
        // A picture further to the right, which the text ends before, stays free.
        val free = pictures.filter { p -> rows.all { it.x1 < p.box.x0 - size * 3 } }
        val rightIndent = when {
            align == Align.CENTER -> if (several) max(0f, right - middle - half) else 0f
            align == Align.RIGHT -> 0f
            rows.size > 2 && right - rights.max() > size * 1.5f -> right - rights.max()
            rows.size > 1 && free.isNotEmpty() -> max(0f, right - free.minOf { it.box.x0 } + size)
            else -> 0f
        }

        val tabs = ArrayList<TabStop>()
        val runs = ArrayList<Inline>()
        for (p in pictures) {
            // Text that is indented past the picture, or ends before it, needs not flow around it.
            val clear = indent + left >= p.box.x1 - 1 || p in free
            runs += PictureRun(p.picture, p.box.width, p.box.height, if (clear) Float2(p.box.x0, p.box.y0, behind = true, page = true) else Float2(p.box.x0 - left, p.box.y0 - first.top))
        }
        val look = first.visible.first()
        val chars = ArrayList<SourceChar?>()
        rows.forEachIndexed { r, row ->
            var parts = row.parts.map { it.chars }
            if (r == 0 && mark != null) {
                var skip = mark.length
                parts = parts.map { p -> val n = min(skip, p.size); skip -= n; p.drop(n).let { if (n > 0 || it.size == p.size && skip == 0) it.dropWhile { c -> c.c <= 32 } else it } }.filter { it.isNotEmpty() }
            }
            if (r > 0) {
                val last = chars.lastOrNull { it != null }
                val next = parts.first().first()
                val before = chars.getOrNull(chars.size - 2)
                if (last != null && last.c == 0xAD) chars.removeAt(chars.lastIndex)
                else if (last != null && last.c == '-'.code && before != null && Character.isLetter(before.c) && Character.isLowerCase(next.c)) chars[chars.lastIndex] = SourceChar(HYPHEN.code, last.x0, last.x1, last.base, last.size, last.look, last.underline, last.strike)
                // "A-1" and names with a hyphen have no space behind it.
                else if (last != null && last.c == '-'.code && before != null && Character.isLetterOrDigit(before.c) && Character.isLetterOrDigit(next.c)) Unit
                // A dash between two names has no space after it, wherever the line ends.
                else if (last != null && last.c == 0x2013 && before != null && Character.isLetter(before.c)) Unit
                else if (last != null && !isCjk(last.c, next.c)) chars += SourceChar(32, last.x1, last.x1, last.base, last.size, last.look, last.underline && next.underline, false)
            }
            parts.forEachIndexed { i, part ->
                if (i > 0) {
                    // A wide space between two sentences is no tab.
                    val space = chars.last()!!
                    chars += if (rows.size > 1 && part.first().x0 - space.x1 < size * 2.2f) SourceChar(32, space.x1, space.x1, space.base, space.size, space.look) else null
                }
                chars += part
            }
        }
        // Large gaps become tabs that end up where the text stood; dots before a page number belong to the tab.
        val text = chars.dropWhile { it != null && it.c <= 32 }
        var k = 0
        val pending = ArrayList<SourceChar>()
        fun flushText() { if (pending.isNotEmpty()) { runs += runs(pending, size); pending.clear() } }
        while (k < text.size) {
            val dots = dotsAt(text, k)
            val c = text[k]
            if (dots > 0 || c == null) {
                flushText()
                k += max(dots, 1)
                while (k < text.size && (text[k] == null || text[k]!!.c <= 32)) k++
                val rest = text.drop(k)
                val end = rest.takeWhile { it != null }.filterNotNull().lastOrNull { it.c > 32 } ?: break
                val start = rest.first()!!
                val toEdge = rest.none { it == null } && (column.right - end.x1 < size * 0.6f || dots > 0)
                tabs += if (toEdge) TabStop(max(end.x1, if (dots > 0) column.right else 0f) - left, Align.RIGHT, dots > 0) else TabStop(start.x0 - left, Align.LEFT, dots > 0)
                runs += TabRun
                continue
            }
            pending += c
            k++
        }
        flushText()
        val backs = rows.map { background(it.box()) }
        val shade = backs.firstOrNull()?.takeIf { b -> backs.all { it?.color == b.color } && b.box.width > (rows.maxOf { it.x1 } - rows.minOf { it.x0 }) + size && !Rules.isWhite(b.color) }?.color
        val shaded = if (shade == null) runs else runs.map { if (it is TextRun && it.look.background == shade) it.copy(look = it.look.copy(background = null)) else it }
        return ParagraphBlock(
            shaded, align, indent, rightIndent, hang, 0f, leading, size, tabs, shade,
            mark?.let { ListMark(it.number, it.format, it.prefix, it.suffix, lookOf(look, size).copy(underline = false)) },
            open = align != Align.CENTER && rows.last().let { it.x1 > column.right - it.size * 3 && it.visible.last().c.toChar() !in ".!?:;" },
            lineCount = rows.size,
        )
    }

    private fun Row.box() = PRect(x0, top, x1, bottom)

    /** Number of entries from [k] on that are a dotted line, as in a table of contents. */
    private fun dotsAt(text: List<SourceChar?>, k: Int): Int {
        var i = k
        var dots = 0
        while (i < text.size) {
            val c = text[i]
            if (c != null && (c.c == '.'.code || c.c == 0x2026 || c.c == 0xB7)) dots += if (c.c == 0x2026) 3 else 1
            else if (c != null && c.c > 32) break
            i++
        }
        return if (dots >= 5 && i < text.size) i - k else 0
    }

    private fun isCjk(a: Int, b: Int) = a in 0x2E80..0x9FFF && b in 0x2E80..0x9FFF || a in 0xF900..0xFAFF

    private fun background(box: PRect): SourceVector? =
        page.fills.lastOrNull { f -> f.box.x0 <= box.x0 + 1 && f.box.x1 >= box.x1 - 1 && f.box.y0 <= box.centerY && f.box.y1 >= box.centerY && f.box.height > box.height * 0.6f && f.box.height < page.height * 0.9f }

    private fun lookOf(c: SourceChar, size: Float, lift: Lift = Lift.NONE): RunLook {
        val back = page.fills.lastOrNull { c.centerX in it.box.x0..it.box.x1 && c.centerY in it.box.y0..it.box.y1 && it.box.height < page.height * 0.9f }?.color?.takeIf { !Rules.isWhite(it) }
        val link = page.links.firstOrNull { c.centerX in it.box.x0..it.box.x1 && c.centerY in it.box.y0..it.box.y1 }?.uri
        val shown = if (lift == Lift.NONE) (c.size * 2 + 0.5f).toInt() / 2f else (size * 2 + 0.5f).toInt() / 2f
        return RunLook(c.look, shown, c.underline, c.strike, lift, back, link)
    }

    /** Letters missing in a font were taken from another one. Word does that by itself. */
    private fun sameFont(chars: List<SourceChar>): List<SourceChar> {
        val result = ArrayList<SourceChar>(chars.size)
        var i = 0
        while (i < chars.size) {
            var end = i
            while (end < chars.size && chars[end].c > 32) end++
            if (end == i) { result += chars[i++]; continue }
            val word = chars.subList(i, end)
            val main = word.filter { it.c < 0x80 }.groupingBy { it.look }.eachCount().maxByOrNull { it.value }?.key
            word.forEach { result += if (main != null && it.c in 0x80..0x2FF && it.look.color == main.color) it.looking(main) else it }
            i = end
        }
        return result
    }

    private fun runs(all: List<SourceChar>, size: Float): List<Inline> {
        val chars = sameFont(all)
        val result = ArrayList<Inline>()
        val text = StringBuilder()
        var look: RunLook? = null
        // The baseline of the line a small letter stands in, from its larger neighbours.
        fun lift(i: Int): Lift {
            val c = chars[i]
            if (c.size > size * 0.84f || c.c <= 32) return Lift.NONE
            val near = (chars.subList(max(0, i - 14), i).asReversed() + chars.subList(i, min(chars.size, i + 14))).firstOrNull { it.size > size * 0.9f && it.c > 32 && abs(it.base - c.base) < size * 0.7f } ?: return Lift.NONE
            return if (c.base < near.base - size * 0.14f) Lift.SUPER else if (c.base > near.base + size * 0.06f) Lift.SUB else Lift.NONE
        }
        var from = 0
        fun put(until: Int) {
            val l = look ?: return
            if (text.isEmpty()) return
            // Typewriter letters are all equally wide, so the width of the replacement can be set exactly.
            val part = if (l.look.font == "Courier New") chars.subList(from, until).zipWithNext { a, b -> (b.x0 - a.x0) / a.size / 0.6f }.filter { it in 0.6f..1.4f }.sorted() else emptyList()
            val stretch = if (part.size < 3) 100 else (part[part.size / 2] * 100).toInt().let { if (it in 98..102) 100 else it }
            result += TextRun(text.toString(), l.copy(stretch = stretch))
            text.clear()
            from = until
        }
        chars.forEachIndexed { i, c ->
            c.formula?.let {
                put(i)
                from = i + 1
                look = null
                result += MathRun(it, alone = false)
                return@forEachIndexed
            }
            c.picture?.let { (box, image) ->
                put(i)
                from = i + 1
                look = null
                result += PictureRun(image, box.width, box.height, drop = max(0f, box.y1 - c.base))
                return@forEachIndexed
            }
            if (c.c <= 32) {
                if (text.isNotEmpty() && text.last() == ' ') return@forEachIndexed
                // A space looks like what is before it, so that it does not cut the run in two.
                if (look == null) look = lookOf(c, size)
                else if (look!!.underline != c.underline || look!!.lift != Lift.NONE || look!!.link != null) {
                    val next = look!!.copy(underline = c.underline, lift = Lift.NONE, link = look!!.link?.takeIf { l -> chars.getOrNull(i + 1)?.let { lookOf(it, size).link } == l })
                    if (next != look) { put(i); look = next }
                }
                text.append(' ')
                return@forEachIndexed
            }
            val now = lookOf(c, size, lift(i))
            if (now != look) {
                put(i)
                look = now
            }
            if (c.mark == 0) text.appendCodePoint(symbol(c.c))
            else text.append(accented(c))
        }
        put(chars.size)
        return result
    }

    /** A letter with its accent, as one letter where there is such. */
    private fun accented(c: SourceChar) = buildString {
        appendCodePoint(when (c.c) { 0x131 -> 'i'.code; 0x237 -> 'j'.code; else -> c.c })
        appendCodePoint(c.mark)
    }.let { Normalizer.normalize(it, Normalizer.Form.NFC) }

    // ---- Tables -------------------------------------------------------------------------------

    private fun table(item: GridItem, left: Float): TableBlock {
        val g = item.grid
        val cells = g.cells.map { c ->
            val inner = c.box.inset(2f)
            val content = (item.texts[c].orEmpty().map(::TextItem) + item.pictures[c].orEmpty()).sortedBy { it.box.y0 }
            // The space the text keeps from the border is the margin of the cell.
            val from = content.minOfOrNull { it.box.x0 }?.coerceIn(c.box.x0, c.box.x0 + 6f) ?: inner.x0
            val to = max(c.box.x1 - (from - c.box.x0), content.maxOfOrNull { it.box.x1 } ?: inner.x1)
            val blocks = if (content.isEmpty()) emptyList() else blocks(content, from, max(to, from + 5f))
            val top = (content.minOfOrNull { it.box.y0 } ?: 0f) - c.box.y0
            val bottom = c.box.y1 - (content.maxOfOrNull { it.box.y1 } ?: 0f)
            val back = page.fills.lastOrNull { f -> c.box.centerX in f.box.x0..f.box.x1 && c.box.centerY in f.box.y0..f.box.y1 && f.box.width > c.box.width * 0.7f && f.box.height > c.box.height * 0.7f && f.box.height < page.height * 0.9f }?.color
            Cell(c.row, c.column, c.rows, c.columns, blocks, back?.takeIf { !Rules.isWhite(it) }, c.borders, middle = content.isNotEmpty() && abs(top - bottom) < 4f && top > 6f)
        }
        return TableBlock(g.box.x0 - left, g.xs.zipWithNext { a, b -> b - a }, g.ys.zipWithNext { a, b -> b - a }, cells)
    }

    /** Rows between long lines, as many reports and articles print their tables: above, below the head and at the end. */
    private fun ruledTable(rows: List<Row>, at: Int, lines: List<RuleItem>): Int {
        val first = lines.lastOrNull { it.box.centerY < rows[at].base && it.box.centerY > rows[at].top - rows[at].size * 2 } ?: return 0
        val same = lines.filter { it.box.centerY >= first.box.centerY && abs(it.box.x0 - first.box.x0) < 4 && abs(it.box.x1 - first.box.x1) < 4 }
        if (same.size < 3) return 0
        val end = same.last().box.centerY
        val part = rows.drop(at).takeWhile { it.base < end }
        if (part.size < 2 || part.any { it.x0 < first.box.x0 - 3 || it.x1 > first.box.x1 + 3 }) return 0
        var gaps = freeStrips(part[0])
        for (r in part.drop(1)) {
            val own = freeStrips(r)
            gaps = gaps.flatMap { a -> own.mapNotNull { b -> val s = max(a.start, b.start); val e = min(a.endInclusive, b.endInclusive); if (e - s >= r.size * 0.5f) s..e else null } }
        }
        val x0 = part.minOf { it.x0 }
        val x1 = part.maxOf { it.x1 }
        return if (gaps.any { it.start > x0 && it.endInclusive < x1 }) part.size else 0
    }

    /** Number of rows from [at] on that stand in columns without lines around them, or 0. */
    private fun looseTable(rows: List<Row>, at: Int): Int {
        if (rows[at].parts.size < 2 || rows[at].leader) return 0
        var end = at
        var gaps: List<ClosedFloatingPointRange<Float>>? = null
        var full = 0
        var i = at
        while (i < rows.size) {
            val row = rows[i]
            if (row.leader) break
            if (i > at && row.base - rows[i - 1].base > row.size * 3.2f) break
            val own = freeStrips(row)
            val next = gaps?.let { g -> g.flatMap { a -> own.mapNotNull { b -> max(a.start, b.start).let { s -> min(a.endInclusive, b.endInclusive).let { e -> if (e - s >= row.size * 0.5f) s..e else null } } } } } ?: own.filter { it.start > row.x0 && it.endInclusive < row.x1 }
            // At least one gap has to run through all rows.
            if (next.none { g -> rows.subList(at, i + 1).any { it.x0 < g.start + 0.1f } && rows.subList(at, i + 1).any { it.x1 > g.endInclusive - 0.1f } }) break
            if (row.parts.size == 1 && i > at && marker(row) != null) break
            // Another table with other columns begins.
            val before = gaps
            if (before != null && i - at >= 2 && next.size < before.size && row.base - rows[i - 1].base > row.size * 1.9f) break
            gaps = next
            if (row.parts.size > 1) { full++; end = i }
            i++
        }
        val n = end - at + 1
        if (full < 3 || full < n * 0.6f) return 0
        val part = rows.subList(at, end + 1)
        // Numbered or bulleted lines have a gap after the marker, but they are no table.
        if (part.count { marker(it) != null } > n * 0.5f && part.all { it.parts.size <= 2 }) return 0
        return n
    }

    private fun freeStrips(row: Row): List<ClosedFloatingPointRange<Float>> {
        val result = ArrayList<ClosedFloatingPointRange<Float>>()
        result += -1000f..row.x0
        // Narrow gaps count as well; in running text they are not above each other.
        row.visible.zipWithNext { a, b -> if (b.x0 - a.x1 > row.size * 0.5f) result += a.x1..b.x0 }
        result += row.x1..10_000f
        return result
    }

    /** The words of a line that stand in column [c]. */
    private fun cut(row: Row, xs: List<Float>, c: Int): List<Segment> = row.parts.mapNotNull { part ->
        val from = if (c == 0) Float.NEGATIVE_INFINITY else xs[c]
        val to = if (c == xs.size - 2) Float.POSITIVE_INFINITY else xs[c + 1]
        val own = part.chars.filter { it.centerX >= from && it.centerX < to }.dropWhile { it.c <= 32 }.dropLastWhile { it.c <= 32 }
        if (own.any { it.c > 32 }) Segment(own) else null
    }

    private fun looseTable(rows: List<Row>, left: Float, rules: List<RuleItem>): TableBlock {
        var gaps = freeStrips(rows[0])
        for (r in rows.drop(1)) {
            val own = freeStrips(r)
            gaps = gaps.flatMap { a -> own.mapNotNull { b -> val s = max(a.start, b.start); val e = min(a.endInclusive, b.endInclusive); if (e - s >= r.size * 0.5f) s..e else null } }
        }
        val from = rows.minOf { it.x0 }
        val to = rows.maxOf { it.x1 }
        val inner = gaps.filter { it.start > from - 1 && it.endInclusive < to + 1 }.sortedBy { it.start }
        val xs = listOf(from - CELL) + inner.map { it.endInclusive - CELL - min(4f, (it.endInclusive - it.start) * 0.35f) } + (to + CELL + 6f)
        fun ruled(i: Int) = i > 0 && rules.any { it.box.centerY in rows[i - 1].base..rows[i].base }
        val groups = ArrayList<ArrayList<Row>>()
        var i = 0
        while (i < rows.size) {
            var end = i + 1
            while (end < rows.size && !ruled(end)) end++
            val part = rows.subList(i, end)
            // Between two lines there is one row, unless every printed line starts in the first column.
            if ((i > 0 || end < rows.size) && (part.size < 12 || rules.size > 2) && part.count { it.x0 < xs[1] } < part.size * 0.7f) groups += ArrayList(part)
            else part.forEachIndexed { k, r ->
                // Rows whose first cell is empty go on with the row above.
                if (k > 0 && r.x0 > xs[1] && r.parts.size < xs.size - 1 && r.base - part[k - 1].base < r.size * 1.6f) groups.last() += r else groups += arrayListOf(r)
            }
            i = end
        }
        val tops = groups.map { it.first().top } + rows.last().bottom
        // Lines above, between and below the rows.
        fun line(r: Int, c: Int): Int? {
            val from = if (r == 0) Float.NEGATIVE_INFINITY else groups[r - 1].last().base
            val to = if (r == groups.size) Float.POSITIVE_INFINITY else groups[r].first().base
            val x = (xs[c] + xs[c + 1]) / 2
            return rules.firstOrNull { it.box.centerY in from..to && x in it.box.x0..it.box.x1 }?.color
        }
        val cells = groups.flatMapIndexed { r, group ->
            (0 until xs.size - 1).map { c ->
                val segments = group.flatMap { cut(it, xs, c) }
                val a = segments.minOfOrNull { it.x0 }
                val edges = rows.flatMap { cut(it, xs, c) }
                val l = edges.minOf { it.x0 }
                val e = edges.maxOf { it.x1 }
                val blocks = if (a == null) emptyList() else blocks(segments.map(::TextItem), l, max(e, l + 5f))
                // Numbers at the right edge of their column stay there.
                val before = max(0f, l - xs[c] - CELL)
                val after = max(0f, xs[c + 1] - CELL - e)
                blocks.forEach {
                    if (it !is ParagraphBlock) return@forEach
                    // Centered text gets the same additional room on both sides.
                    val slack = if (it.align == Align.CENTER) min(before, after) else 0f
                    if (it.align != Align.RIGHT) it.left += before - slack
                    if (it.align == Align.RIGHT || it.align == Align.CENTER) it.right += after - slack
                }
                val back = segments.firstOrNull()?.let { background(it.box) }?.color?.takeIf { !Rules.isWhite(it) }
                Cell(r, c, 1, 1, blocks, back, Borders(line(r, c), line(r + 1, c), null, null), false)
            }
        }
        return TableBlock(xs[0] - left, xs.zipWithNext { a, b -> b - a }, tops.zipWithNext { a, b -> b - a }, cells, margin = CELL)
    }

    companion object {
        /** Distance of text from the border of its cell. */
        const val CELL = 0.5f

        /** Stands for a hyphen at the end of a line until the whole text is known. */
        const val HYPHEN = '\uE0FF'
        private val ARROWS = "→➔➜".map { it.code }.toSet()
        private val BULLETS = "•◦▪▫■□●○‣⁃∙·–—-*➢✓✔►❖➤◆◇".map { it.code }.toSet() + (0xF000..0xF0FF) + ARROWS
        private val NUMBERED = Regex("""^(\(?)(\d{1,3}|[a-zA-Z]|[ivx]{2,5})([.)])""")
        private val ROMAN = listOf("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x", "xi", "xii", "xiii", "xiv", "xv", "xvi", "xvii", "xviii", "xix", "xx")
        /** Letters of the old Symbol and Wingdings fonts, which have no meaning outside of them. */
        private fun symbol(c: Int) = if (c in 0xF000..0xF0FF) 0x2022 else c
    }
}
