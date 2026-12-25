package az.odlaryurdu.fdp.engine.word

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Part of a document with one page size and one set of columns. */
internal class Section(
    val width: Float, val height: Float, val margins: Margins, val columns: List<ColumnShape>, val newPage: Boolean,
    val blocks: MutableList<Block> = ArrayList(),
)
internal data class Margins(val left: Float, val top: Float, val right: Float, val bottom: Float)
internal data class ColumnShape(val width: Float, val space: Float)

/** Headers and footers. Those of the pages with even numbers are null when all pages have the same. */
internal class Running(
    val header: List<Block>, val footer: List<Block>, val onFirstPage: Boolean, val firstNumber: Int?,
    val evenHeader: List<Block>? = null, val evenFooter: List<Block>? = null,
)

internal class WordContent(val sections: List<Section>, val running: Running, val body: RunLook, val headings: Map<Int, RunLook>, val hyphenate: Boolean = false)

/** Puts the pages together: repeated headers, headings, sections, text that goes on on the next page. */
internal class WordDocument(private val pages: List<PageItems>) {

    fun build(): WordContent {
        val edges = edges()
        val repeated = edges.taken
        val bodies = pages.mapIndexed { i, p -> p.items.filter { it !in repeated[i] } }
        val margins = margins(bodies, repeated)
        val laidOut = pages.mapIndexed { i, p ->
            val m = margins.getValue(sizeOf(p))
            if (p.slide) return@mapIndexed BlockBuilder(p).slide(bodies[i], m.left, p.width - m.right, m.top).let { listOf(Band(listOf(ColumnBlocks(m.left, p.width - m.right, it)))) }
            val first = bodies[i].firstOrNull()?.box?.y0 ?: 0f
            BlockBuilder(p).bands(bodies[i], m.left, p.width - m.right, if (first - m.top > 9f) m.top else Float.NaN)
        }
        val all = laidOut.flatten().flatMap { it.columns }.flatMap { it.blocks }
        val body = bodyLook(all)
        val headings = markHeadings(all, body)
        val paper = pages.groupingBy { it.paper }.eachCount().maxByOrNull { it.value }?.takeIf { it.value > pages.size * 0.6f }?.key
        val sections = sections(laidOut, bodies, margins, paper)
        val running = running(edges, margins, paper)
        val hyphens = joinWords(sections.flatMap { it.blocks } + running.header + running.footer + running.evenHeader.orEmpty() + running.evenFooter.orEmpty())
        return WordContent(sections, running, body, headings, hyphens)
    }

    /** Puts words together again that had been divided at the end of a line. Returns whether there were several. */
    private fun joinWords(blocks: List<Block>): Boolean {
        val paragraphs = ArrayList<ParagraphBlock>()
        fun visit(b: Block) {
            if (b is ParagraphBlock) paragraphs += b else if (b is TableBlock) b.cells.forEach { it.blocks.forEach(::visit) }
        }
        blocks.forEach(::visit)
        val divided = paragraphs.filter { p -> p.runs.any { it is TextRun && BlockBuilder.HYPHEN in it.text } }
        if (divided.isEmpty()) return false
        val words = HashSet<String>()
        for (p in paragraphs) WORD.findAll(p.text).forEach { words += it.value.lowercase() }
        for (p in divided) p.runs = p.runs.map { r ->
            if (r !is TextRun || BlockBuilder.HYPHEN !in r.text) r else TextRun(DIVIDED.replace(r.text) { m ->
                val a = m.groupValues[1]
                val b = m.groupValues[2]
                val whole = (a + b).lowercase()
                val keep = if (whole in words) false else "$a-$b".lowercase() in words || a.length > 2 && b.length > 1 && a.lowercase() in words && b.lowercase() in words
                if (keep) "$a-$b" else a + b
            }.replace(BlockBuilder.HYPHEN.toString(), ""), r.look)
        }
        return divided.size > 2
    }

    /** Slides are told apart by a negative height: they have margins of their own. */
    private fun sizeOf(p: PageItems) = (p.width + 0.5f).toInt() to (p.height + 0.5f).toInt() * (if (p.slide) -1 else 1)

    // ---- Headers and footers ------------------------------------------------------------------

    private class Line(val items: List<Item>, val key: String, val numbers: List<Long>, val y: Float, val page: Int)

    private fun edgeLines(page: Int): List<Line> {
        val p = pages[page]
        val edge = p.items.filter { it.box.y1 < p.height * 0.13f || it.box.y0 > p.height * 0.87f }
        val rows = BlockBuilder(p).rows(edge.filterIsInstance<TextItem>().map { it.segment })
        val lines = rows.map { r ->
            val text = r.parts.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ").trim()
            Line(edge.filter { it is TextItem && it.segment in r.parts }, text.replace(NUMBER, "#"), NUMBER.findAll(text).map { it.value.toLongOrNull() ?: 0 }.toList(), r.base, page)
        }
        val others = edge.filter { it is RuleItem || it is PictureItem }.map { Line(listOf(it), if (it is RuleItem) "~rule" else "~picture ${it.box.width.toInt()} ${(it as PictureItem).picture.id}", emptyList(), it.box.y0, page) }
        return lines + others
    }

    /** The numbers in a header stay the same or grow with the pages. Others belong to the text, such as those of a table that goes on. */
    private fun near(a: Line, b: Line) = a.key == b.key && abs(a.y - b.y) < 6f && a.numbers.zip(b.numbers).all { (m, n) -> m == n || m - n == (a.page - b.page).toLong() }

    /** For every page the items that stand in the same place on many pages. */
    private fun repeated(): List<Set<Item>> {
        if (pages.size < 2 || pages.any { it.slide }) return pages.map { emptySet() }
        val lines = pages.indices.map(::edgeLines)
        val need = if (pages.size <= 3) 2 else max(3, (pages.size * 0.3f).toInt())
        // Long documents are compared by a table instead of every page with every other.
        val count = HashMap<String, MutableList<Line>>()
        lines.forEach { page -> page.forEach { count.getOrPut(it.key) { ArrayList() } += it } }
        return lines.map { page ->
            page.filter { l -> count.getValue(l.key).count { near(it, l) } >= need && (l.key.startsWith("~") || l.numbers.isNotEmpty() || pages.size > 2 || l.key.length > 3) }
                .flatMap { it.items }.toSet()
        }
    }

    /** Lines of [page] that stand for those of all pages like it. */
    private class Chosen(val page: Int, val lines: List<Line>)

    /**
     * What is written as header and footer. Books have one on the left pages and another on the right ones.
     * @property even null when all pages have the same
     * @property taken for every page the items that these stand for; everything else remains in the text
     */
    private class Edges(val main: Chosen?, val even: Chosen?, val offset: Int?, val taken: List<Set<Item>>)

    private fun edges(): Edges {
        val repeated = repeated()
        val lines = pages.indices.map { i -> if (repeated[i].isEmpty()) emptyList() else edgeLines(i).filter { l -> l.items.any { it in repeated[i] } } }
        if (lines.all { it.isEmpty() }) return Edges(null, null, null, repeated)
        // The page number is the number that grows with the pages.
        val offsets = lines.flatMapIndexed { i, page -> page.flatMap { l -> l.numbers.distinct().filter { it < 100_000 }.map { it.toInt() - i } } }.groupingBy { it }.eachCount()
        val offset = offsets.maxByOrNull { it.value }?.takeIf { it.value >= max(2, (lines.count { it.isNotEmpty() } * 0.5f).toInt()) }?.key
        // The fullest of the later pages stands for the others, with what at least half of them have.
        fun choose(which: List<Int>): Chosen? {
            val later = which.filter { it > 0 }.ifEmpty { which }
            val sample = later.maxByOrNull { lines[it].sumOf { l -> l.items.size } * 1000 - it } ?: return null
            return Chosen(sample, lines[sample].filter { l -> later.count { i -> lines[i].any { near(it, l) } } * 2 >= later.size }).takeIf { it.lines.isNotEmpty() }
        }
        val (left, right) = pages.indices.partition { (it + (offset ?: 1)) % 2 == 0 }
        var main = choose(pages.indices.toList())
        var even: Chosen? = null
        if (pages.size >= 4) {
            val a = choose(right)
            val b = choose(left)
            fun Chosen?.texts() = this?.lines?.mapTo(HashSet()) { it.key }.orEmpty()
            if (a.texts() != b.texts() && a.texts().size + b.texts().size > main.texts().size * 2) {
                main = a
                even = b ?: Chosen(left.first(), emptyList())
            }
        }
        val taken = pages.indices.map { i ->
            val by = if (even != null && i in left) even else main
            lines[i].filter { l -> by?.lines.orEmpty().any { near(it, l) } }.flatMap { it.items }.toSet()
        }
        return Edges(main, even, offset, taken)
    }

    private fun running(edges: Edges, margins: Map<Pair<Int, Int>, Margins>, paper: Int?): Running {
        val back = paper?.let { listOf(ParagraphBlock(listOf(paperOf(pages[0], it)), size = 1f)) }.orEmpty()
        fun part(of: Chosen?, top: Boolean): List<Block> {
            val p = pages[of?.page ?: return emptyList()]
            val m = margins.getValue(sizeOf(p))
            val items = of.lines.flatMap { it.items }.filter { (it.box.centerY < p.height / 2) == top }.sortedBy { it.box.y0 }
            if (items.isEmpty()) return emptyList()
            val blocks = BlockBuilder(p).blocks(items, m.left, p.width - m.right)
            return if (edges.offset == null) blocks else blocks.map { withNumber(it, of.page + edges.offset) }
        }
        if (edges.taken.all { it.isEmpty() }) return Running(back, emptyList(), true, null)
        return Running(
            back + part(edges.main, true), part(edges.main, false), edges.taken[0].isNotEmpty() || paper != null, edges.offset,
            edges.even?.let { back + part(it, true) }, edges.even?.let { part(it, false) },
        )
    }

    private fun paperOf(p: PageItems, color: Int) = PictureRun(solid(color), p.width, p.height, Float2(0f, 0f, behind = true, page = true))

    private fun withNumber(block: Block, number: Int): Block {
        if (block !is ParagraphBlock) return block
        val word = Regex("""(?<!\d)0*$number(?!\d)""")
        var done = false
        val runs = block.runs.asReversed().flatMap { r ->
            val at = if (!done && r is TextRun) word.findAll(r.text).lastOrNull() else null
            if (at == null) listOf(r) else {
                done = true
                r as TextRun
                listOf(TextRun(r.text.substring(at.range.last + 1), r.look), PageNumber, TextRun(r.text.substring(0, at.range.first), r.look)).filter { it !is TextRun || it.text.isNotEmpty() }
            }
        }.asReversed()
        return ParagraphBlock(runs, block.align, block.left, block.right, block.first, block.before, block.leading, block.size, block.tabs, block.background, block.mark, false, block.lineCount).also {
            it.ruleBelow = block.ruleBelow
        }
    }

    // ---- Page geometry ------------------------------------------------------------------------

    private fun margins(bodies: List<List<Item>>, repeated: List<Set<Item>>): Map<Pair<Int, Int>, Margins> = pages.indices.groupBy { sizeOf(pages[it]) }.mapValues { (_, which) ->
        val p = pages[which[0]]
        if (p.slide) return@mapValues Margins(14f, 6f, 14f, 0f)
        val solid = which.map { i -> bodies[i].filter { it !is RuleItem } }.map { s -> s.filter { it is TextItem || it is GridItem }.ifEmpty { s } }.filter { it.isNotEmpty() }
        if (solid.isEmpty()) return@mapValues Margins(56f, 56f, 56f, 56f)
        fun low(v: List<Float>) = v.sorted()[v.size / 10]
        fun high(v: List<Float>) = v.sortedDescending()[v.size / 10]
        val left = low(solid.map { s -> s.minOf { it.box.x0 } }).coerceIn(min(14f, p.width * 0.1f), p.width * 0.35f)
        val right = p.width - max(high(solid.map { s -> s.maxOf { it.box.x1 } }), p.width - left)
        // Letters of the first line stand below the edge of the line, so the margin starts higher.
        val top = low(which.mapNotNull { i -> bodies[i].minOfOrNull { it.box.y0 } }) - 3f
        val bottom = p.height - high(which.map { i -> bodies[i].maxOfOrNull { it.box.y1 } ?: 0f })
        val footTop = which.minOf { i -> repeated[i].filter { it.box.centerY > p.height / 2 }.minOfOrNull { it.box.y0 } ?: p.height }
        val headBottom = which.maxOf { i -> repeated[i].filter { it.box.centerY < p.height / 2 }.maxOfOrNull { it.box.y1 } ?: 0f }
        // A little room at the bottom keeps the pages apart when Word sets the lines slightly wider.
        Margins(left, max(top, headBottom + 2f).coerceIn(min(14f, p.height * 0.1f), p.height * 0.4f), right.coerceIn(min(14f, p.width * 0.1f), p.width * 0.4f), min(bottom - 12f, p.height * 0.2f).coerceAtLeast(min(p.height - footTop + 2f, bottom)).coerceAtLeast(18f))
    }

    // ---- Headings -----------------------------------------------------------------------------

    private fun bodyLook(blocks: List<Block>): RunLook {
        val count = HashMap<RunLook, Int>()
        fun visit(b: Block) {
            when (b) {
                is ParagraphBlock -> b.runs.forEach { if (it is TextRun) count.merge(RunLook(it.look.look.copy(bold = false, italic = false, color = 0), it.look.size), it.text.length, Int::plus) }
                is TableBlock -> b.cells.forEach { c -> c.blocks.forEach(::visit) }
                is ColumnBreak -> Unit
            }
        }
        blocks.forEach(::visit)
        return count.maxByOrNull { it.value }?.key ?: RunLook(Look("Calibri", bold = false, italic = false, color = 0), 11f)
    }

    private fun lookOf(p: ParagraphBlock) = p.runs.filterIsInstance<TextRun>().maxByOrNull { it.text.length }?.look?.copy(underline = false, strike = false, lift = Lift.NONE, background = null, link = null)

    private fun markHeadings(blocks: List<Block>, body: RunLook): Map<Int, RunLook> {
        val short = blocks.filterIsInstance<ParagraphBlock>().filter { p ->
            val t = p.text.trim()
            p.lineCount <= 3 && t.length in 2..160 && t.any(Char::isLetter) && (!t.contains('\t') || SECTION.containsMatchIn(t) && t.count { it == '\t' } == 1 && p.tabs.none { it.dots } && !t.last().isDigit()) && p.runs.none { it is PictureRun } && lookOf(p) != null && (p.mark == null || p.mark.number != null)
        }
        val large = short.filter { p -> p.size >= body.size * 1.14f && p.text.trim().last() !in ",;" }
        val sizes = large.map { (it.size * 2 + 0.5f).toInt() }.distinct().sortedDescending().take(4)
        for (p in large) p.heading = sizes.indexOf((p.size * 2 + 0.5f).toInt()) + 1
        // Numbered bold lines of the usual size are headings as well.
        for (p in short) if (p.heading == 0 && sizes.size < 5 && p.lineCount <= 2 && p.runs.all { it !is TextRun || it.look.look.bold || it.text.isBlank() } && (SECTION.containsMatchIn(p.text) || p.mark?.number != null && p.mark.look.look.bold)) p.heading = sizes.size + 1
        return blocks.filterIsInstance<ParagraphBlock>().filter { it.heading > 0 }.groupBy { it.heading }.mapValues { (_, all) -> all.groupingBy { lookOf(it)!! }.eachCount().maxBy { it.value }.key }
    }

    // ---- Sections -----------------------------------------------------------------------------

    private fun sections(laidOut: List<List<Band>>, bodies: List<List<Item>>, margins: Map<Pair<Int, Int>, Margins>, paper: Int?): List<Section> {
        val result = ArrayList<Section>()
        /** The part of the last page that stayed empty, from 0 to 1. */
        var empty = 0f
        for ((i, all) in laidOut.withIndex()) {
            val p = pages[i]
            val m = margins.getValue(sizeOf(p))
            // The editor begins a new page after a column break, so columns with something below them stand in cells.
            val bands = all.mapIndexed { b, band -> if (b == all.lastIndex) band else beside(band, m.left, p.width - m.right) }
            val height = p.height - m.top - m.bottom
            if (bands.all { b -> b.columns.all { it.blocks.isEmpty() } } && p.fixed.isEmpty()) {
                // An empty page stays one.
                result.lastOrNull()?.blocks?.add(ParagraphBlock(emptyList()).also { it.pageBreak = true }) ?: result.add(Section(p.width, p.height, m, listOf(ColumnShape(p.width - m.left - m.right, 0f)), true, arrayListOf(ParagraphBlock(emptyList()))))
                empty = 1f
                continue
            }
            // A page can have nothing but pictures at a fixed place, like text that is turned to the side.
            val shown = if (bands.any { b -> b.columns.any { it.blocks.isNotEmpty() } }) bands else listOf(Band(listOf(ColumnBlocks(m.left, p.width - m.right, listOf(ParagraphBlock(emptyList(), size = 1f))))))
            shown.forEachIndexed { b, band ->
                val shape = band.columns.mapIndexed { c, col -> ColumnShape(col.right - col.left, band.columns.getOrNull(c + 1)?.let { it.left - col.right } ?: 0f) }
                val last = result.lastOrNull()
                var blocks = join(band, if (b == shown.lastIndex) p.height - m.bottom else Float.MAX_VALUE)
                if (blocks.isEmpty()) return@forEachIndexed
                if (b == 0) blocks = withFixed(p, blocks, paper).let { if (p.slide && p.fixed.isEmpty()) listOf(ParagraphBlock(emptyList(), size = 1f)) + it else it }
                val first = blocks.first()
                val firstOnPage = b == 0
                if (firstOnPage && first is ParagraphBlock) first.startsPage = true
                val sameSize = last != null && last.width == p.width && last.height == p.height && last.margins == m
                val same = sameSize && last!!.columns.size == shape.size && (shape.size == 1 || last.columns.zip(shape).all { (x, y) -> abs(x.width - y.width) < 12f && abs(x.space - y.space) < 12f })
                val flows = firstOnPage && last != null && !p.slide && goesOn(last.blocks.lastOrNull(), first)
                val breaks = firstOnPage && last != null && !flows && (p.slide || empty > 0.1f || empty > 0.05f && (first is ParagraphBlock && first.heading == 1 || first !is ParagraphBlock || first.runs.any { it is PictureRun }) || first is ParagraphBlock && first.runs.any { it is PictureRun && it.float?.page == true })
                if (firstOnPage && same && !breaks && first is ParagraphBlock) first.before = first.before.coerceIn(first.size * 0.5f, first.size)
                if (same) {
                    if (flows) last!!.blocks[last.blocks.lastIndex] = glue(last.blocks.last() as ParagraphBlock, first as ParagraphBlock) else {
                        if (breaks) if (first is ParagraphBlock) first.pageBreak = true else last!!.blocks += ParagraphBlock(emptyList(), size = 1f).also { it.pageBreak = true }
                        last!!.blocks += first
                    }
                    last!!.blocks += blocks.drop(1)
                } else {
                    result += Section(p.width, p.height, m, shape, newPage = firstOnPage, ArrayList(blocks))
                }
            }
            val lowest = bodies[i].maxOfOrNull { it.box.y1 } ?: 0f
            empty = ((p.height - m.bottom) - lowest) / height
        }
        if (result.isEmpty()) result += Section(595f, 842f, Margins(56f, 56f, 56f, 56f), listOf(ColumnShape(483f, 0f)), true, arrayListOf(ParagraphBlock(emptyList())))
        return result
    }

    /** Pictures at a fixed place on the page belong to its first paragraph. */
    private fun withFixed(p: PageItems, blocks: List<Block>, paper: Int?): List<Block> {
        val fixed = (if (p.paper != null && p.paper != paper) listOf(paperOf(p, p.paper)) else emptyList()) + p.fixed.map { PictureRun(it.picture, it.box.width, it.box.height, Float2(it.box.x0, it.box.y0, behind = true, page = true)) }
        if (fixed.isEmpty()) return blocks
        val first = blocks.first()
        // At the top of a page some programs leave out the space above a paragraph, so on slides a low line comes first.
        if (first is ParagraphBlock && !p.slide) {
            first.runs = fixed + first.runs
            return blocks
        }
        return listOf(ParagraphBlock(fixed, size = 1f)) + blocks
    }

    /** Columns that do not flow into each other as cells without borders. */
    private fun beside(band: Band, left: Float, right: Float): Band {
        val c = band.columns
        if (c.size < 2 || c.zipWithNext().any { (a, b) -> b.blocks.isEmpty() || goesOn(a.blocks.lastOrNull(), b.blocks.first()) }) return band
        val bare = Borders(null, null, null, null)
        val before = c.minOf { (it.blocks.firstOrNull() as? ParagraphBlock)?.before ?: 0f }
        val widths = ArrayList<Float>()
        val cells = ArrayList<Cell>()
        c.forEachIndexed { i, col ->
            if (i > 0) { cells += Cell(0, widths.size, 1, 1, emptyList(), null, bare, false); widths += max(1f, col.left - c[i - 1].right) }
            (col.blocks.firstOrNull() as? ParagraphBlock)?.let { it.before -= before }
            cells += Cell(0, widths.size, 1, 1, col.blocks, null, bare, false)
            widths += col.right - col.left
        }
        return Band(listOf(ColumnBlocks(left, right, listOf(TableBlock(c[0].left - left, widths, listOf(1f), cells, before, margin = 0f)))))
    }

    /** The columns one after the other, with breaks between them where the text would not flow over by itself. */
    private fun join(band: Band, end: Float): List<Block> {
        val result = ArrayList<Block>()
        band.columns.forEachIndexed { i, c ->
            val first = c.blocks.firstOrNull() ?: return@forEachIndexed
            if (i > 0 && goesOn(result.lastOrNull(), first)) {
                result[result.lastIndex] = glue(result.last() as ParagraphBlock, first as ParagraphBlock)
                result += c.blocks.drop(1)
            } else {
                val last = result.lastOrNull()
                // Only text that fills its column to the end flows over by itself. What stands far to the right would have no room before.
                val flows = last is ParagraphBlock && last.runs.any { it is TextRun } && band.columns[i - 1].bottom > end - last.size * 2.5f
                if (i > 0 && !(flows && (first !is ParagraphBlock || first.left < band.columns[i - 1].let { it.right - it.left } * 0.5f))) result += ColumnBreak
                result += c.blocks
            }
        }
        return result
    }

    private fun goesOn(a: Block?, b: Block): Boolean {
        if (a !is ParagraphBlock || b !is ParagraphBlock || !a.open || b.mark != null || a.heading > 0 || b.heading > 0) return false
        if (abs(a.size - b.size) > a.size * 0.06f || b.align == Align.CENTER || a.runs.lastOrNull() !is TextRun) return false
        val start = b.runs.firstOrNull() as? TextRun ?: return false
        return start.text.firstOrNull()?.let { it.isLowerCase() || it.isDigit() || it in "(„“«" } == true || a.text.trimEnd().lastOrNull().let { it == ',' || it == '-' }
    }

    private fun glue(a: ParagraphBlock, b: ParagraphBlock): ParagraphBlock {
        val end = a.runs.last() as TextRun
        val start = b.runs.first() as TextRun
        val text = end.text.trimEnd()
        val hyphen = text.length > 1 && text.last() == '-' && text[text.length - 2].isLetter() && start.text.first().isLowerCase()
        val joined = if (hyphen) text.dropLast(1) + BlockBuilder.HYPHEN else "$text "
        val runs = a.runs.dropLast(1) + if (end.look == start.look) listOf(TextRun(joined + start.text, end.look)) else listOf(TextRun(joined, end.look), start)
        return ParagraphBlock(
            runs + b.runs.drop(1), if (b.align == Align.JUSTIFY) b.align else a.align, a.left, a.right, a.first, a.before, a.leading ?: b.leading, a.size, a.tabs, a.background, a.mark, b.open, a.lineCount + b.lineCount,
        ).also {
            it.pageBreak = a.pageBreak
            it.ruleBelow = b.ruleBelow
        }
    }

    companion object {
        /** An A4 page with nothing on it. */
        fun blank() = WordContent(
            listOf(Section(595.3f, 841.9f, Margins(70.9f, 56.7f, 42.5f, 56.7f), listOf(ColumnShape(481.9f, 0f)), true, arrayListOf(ParagraphBlock(emptyList(), size = 11f)))),
            Running(emptyList(), emptyList(), true, null), RunLook(Look("Calibri", bold = false, italic = false, color = 0), 11f), emptyMap(),
        )

        private val WORD = Regex("""\p{L}+(-\p{L}+)*""")
        private val DIVIDED = Regex("""(\p{L}+)${BlockBuilder.HYPHEN}(\p{L}+)""")
        private val NUMBER = Regex("""\d+""")
        private val SECTION = Regex("""^\s*(\d{1,2}(\.\d{1,2}){0,4}\.?|[IVX]{1,5}\.|§\s*\d+)\s+\S""")
    }
}

/** A picture of one dot in the color, as a PNG file. */
internal fun solid(color: Int): Picture {
    val out = java.io.ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
    fun chunk(name: String, data: ByteArray) {
        val body = name.toByteArray() + data
        val crc = java.util.zip.CRC32().apply { update(body) }.value.toInt()
        out.write(java.nio.ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(body)
        out.write(java.nio.ByteBuffer.allocate(4).putInt(crc).array())
    }
    chunk("IHDR", java.nio.ByteBuffer.allocate(13).putInt(1).putInt(1).put(8).put(2).put(0).put(0).put(0).array())
    val pixel = java.io.ByteArrayOutputStream()
    java.util.zip.DeflaterOutputStream(pixel).use { it.write(byteArrayOf(0, (color shr 16).toByte(), (color shr 8).toByte(), color.toByte())) }
    chunk("IDAT", pixel.toByteArray())
    chunk("IEND", ByteArray(0))
    return Picture(out.toByteArray(), "png")
}
