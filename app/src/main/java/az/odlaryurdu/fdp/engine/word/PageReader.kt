package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.PRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A piece of a printed line without large gaps. */
internal class Segment(val chars: List<SourceChar>) {
    val visible = chars.filter { it.c > 32 }
    val size = visible.groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key ?: chars.first().size
    val base = visible.filter { it.size == size }.map { it.base }.let { b -> if (b.isEmpty()) chars.first().base else b.sorted()[b.size / 2] }
    val x0 = visible.minOf { it.x0 }
    val x1 = visible.maxOf { it.x1 }
    val box = PRect(x0, base - size * 0.75f, x1, base + size * 0.22f)
    val text = buildString { chars.forEach { appendCodePoint(it.c) } }
}

/** What stands on the page, in the order of its top edges. */
internal sealed interface Item { val box: PRect }
internal class TextItem(val segment: Segment) : Item { override val box get() = segment.box }
internal class PictureItem(override val box: PRect, val picture: Picture) : Item
internal class GridItem(val grid: Grid, val texts: Map<GridCell, List<Segment>>, val pictures: Map<GridCell, List<PictureItem>>) : Item { override val box get() = grid.box }
internal class RuleItem(override val box: PRect, val color: Int, val thick: Float) : Item

/** A page taken apart, small enough to be kept until the whole document has been read. */
internal class PageItems(
    val width: Float, val height: Float, val items: List<Item>, val fills: List<SourceVector>, val links: List<SourceLink>,
    /** Pictures that stay at their place on the page, behind the text. */
    val fixed: List<PictureItem> = emptyList(),
    /** Color of the paper, when it is not white. */
    val paper: Int? = null,
    /** A slide: everything keeps its place, and nothing goes on on the next one. */
    val slide: Boolean = false,
)

/** Tells tables, drawings, pictures and running text of a page apart. */
internal object PageReader {

    fun read(page: SourcePage): PageItems {
        page.backdrop?.let { return slide(page, it) }
        val found = Rules.sort(page)
        val area = page.width * page.height
        val printed = FormulaFinder.tidy(FormulaFinder.joinAccents(page.lines))
        fun segments(of: List<List<SourceChar>>) = rows(of).flatMap(::split)
        val all = segments(printed)
        val plain = Rules.grids(found, page) { false }.filter { it.cells.size > 1 }.map { it.box }
        val formulas = FormulaFinder.displays(printed, found, plain, if (page.vectors.any { !it.rectangle }) drawings(page, all) else emptyList(), ::segments)
        val rest = small(page, formulas.rest, found)
        // The line of a root or a fraction can come close to the words above it, but it does not underline them.
        val inFormulas = formulas.items.map { it.box } + rest.flatten().mapNotNull { c -> c.formula?.box ?: c.picture?.first }
        val underlines = found.horizontal.filter { r -> inFormulas.none { r.at in it.y0 - 1.5f..it.y1 + 1.5f && r.from > it.x0 - 1.5f && r.to < it.x1 + 1.5f } }
        val text = segments(rest).map { mark(it, underlines) }
        val fixed = ArrayList<PictureItem>()

        val shown = formulas.pictures
        val charts = Rules.grids(found, page) { false }.filter { Rules.isChart(it, found, page) }.map { it.box.inset(-1f) } + Rules.openCharts(found, page)
        val drawn = (drawings(page, text) + charts).filter { d -> shown.none { it.intersects(d) } && formulas.items.none { it.box.intersects(d) } }
        val drawings = (if (charts.isEmpty()) drawn else merge(drawn)).map { panel(it, page, text, area) }.let { if (it.size > 1) merge(it) else it } + shown
        val pictures = ArrayList<PictureItem>()
        var remaining = text
        for (d in drawings) {
            val box = if (d in shown) d.inset(-1.5f).within(page) ?: continue else withLabels(d, remaining)
            val image = page.render(box) ?: continue
            pictures += PictureItem(box, image)
            remaining = remaining.filter { !box.contains(it.box.centerX, it.box.centerY) }
        }

        for (group in touching(page.images.filter { it.box.width > 3f && it.box.height > 3f })) {
            val box = group.map { it.box }.reduce(PRect::union).within(page) ?: continue
            if (drawings.any { it.contains(box.centerX, box.centerY) }) continue
            val over = remaining.filter { box.contains(it.box.centerX, it.box.centerY) }
            val letters = over.sumOf { it.visible.size }
            val background = box.width * box.height > area * 0.45f && letters > 20
            // The picture of a scanned page would only repeat the recognized text. What is no text on it is taken alone.
            if (background && page.scanned) {
                for (photo in page.photos().filter { it.intersects(box) }) {
                    val inside = remaining.filter { photo.contains(it.box.centerX, it.box.centerY) }
                    // Many words: a coloured part of the page and no photograph.
                    if (inside.sumOf { it.visible.size } > 60) continue
                    pictures += PictureItem(photo, page.picture(photo) ?: continue)
                    remaining = remaining - inside.toSet()
                }
                continue
            }
            val drawnOver = !background && letters in 1..250
            val picture = (if (group.size == 1 && !drawnOver && box == group[0].box) group[0].load() else null) ?: (if (background || letters > 0 && !drawnOver) page.picture(box) else page.render(box)) ?: continue
            if (drawnOver) remaining = remaining - over.toSet()
            if (background || letters > 0 && !drawnOver) fixed += PictureItem(box, picture) else pictures += PictureItem(box, picture)
        }

        val grounds = page.vectors.filter { v ->
            (v.gradient || !v.stroked && !v.rectangle && !Rules.isWhite(v.color)) && v.box.width * v.box.height > area * 0.3f && drawings.none { it.intersects(v.box) && it.width * it.height > area * 0.2f } &&
                remaining.any { v.box.contains(it.box.centerX, it.box.centerY) }
        }
        merge(grounds.map { it.box }).forEach { b -> b.within(page)?.let { box -> page.ground(box)?.let { fixed += PictureItem(box, it) } } }
        val grids = Rules.grids(found, page) { box -> drawings.any { it.intersects(box) && it.width * it.height > box.width * box.height * 0.2f } }
        val items = ArrayList<Item>()
        val cellTexts = grids.associateWith { LinkedHashMap<GridCell, MutableList<Segment>>() }
        for (s in remaining) {
            val grid = grids.firstOrNull { g -> s.visible.any { g.box.contains(it.centerX, it.centerY) } }
            if (grid == null) {
                items += TextItem(s)
                continue
            }
            // A printed line can run through several cells.
            var last: GridCell? = null
            var run = ArrayList<SourceChar>()
            fun flush() {
                val cell = last
                if (run.any { it.c > 32 }) if (cell != null) cellTexts.getValue(grid).getOrPut(cell) { ArrayList() } += Segment(run) else items += TextItem(Segment(run))
                run = ArrayList()
            }
            for (c in s.chars) {
                // The last letters of a full cell may stick out of it.
                val cell = if (c.c <= 32) last else grid.cellAt(c.centerX, c.centerY) ?: last?.takeIf { c.x0 - run.last().x1 < c.size * 0.3f }
                if (cell !== last) flush()
                last = cell
                run += c
            }
            flush()
        }
        val inCells = HashSet<PictureItem>()
        val empty = ArrayList<PRect>()
        for (g in grids) {
            val own = pictures.groupBy { g.cellAt(it.box.centerX, it.box.centerY) }.filterKeys { it != null }.mapKeys { it.key!! }
            own.values.forEach(inCells::addAll)
            // An empty frame holds nothing worth keeping, unless it is a table to be filled in.
            if (cellTexts.getValue(g).isEmpty() && own.isEmpty() && g.cells.size < 4) {
                empty += g.box
                continue
            }
            items += GridItem(g, cellTexts.getValue(g), own)
        }
        items += pictures.filter { it !in inCells }
        items += shapes(page, found, empty, remaining, drawings + formulas.items.map { it.box } + items.filterIsInstance<GridItem>().map { it.box } + pictures.map { it.box })
        for (t in page.turned) {
            val box = t.inset(-1f).within(page) ?: continue
            if (drawings.any { it.contains(box.centerX, box.centerY) } || remaining.any { box.contains(it.box.centerX, it.box.centerY) }) continue
            page.render(box)?.let { fixed += PictureItem(box, it) }
        }
        items += formulas.items
        items += lines(found, page, grids, drawings + formulas.items.map { it.box.inset(-1f) }, remaining)
        val paper = found.fills.lastOrNull { it.box.width > page.width * 0.93f && it.box.height > page.height * 0.93f }?.color?.takeIf { !Rules.isWhite(it) }
        return PageItems(page.width, page.height, items.sortedBy { it.box.y0 }, found.fills.filter { it !in grounds }, page.links, fixed, paper)
    }

    /** The text and the tables of a slide over a picture of everything else. */
    private fun slide(page: SourcePage, backdrop: (List<PRect>, List<PRect>) -> Picture?): PageItems {
        val found = Rules.sort(page)
        val printed = FormulaFinder.tidy(FormulaFinder.joinAccents(page.lines))
        fun segments(of: List<List<SourceChar>>) = rows(of).flatMap(::split)
        val all = segments(printed)
        val grids = Rules.grids(found, page) { false }
        fun Grid.filled() = cells.count { c -> val b = PRect(xs[c.column], ys[c.row], xs[c.column + c.columns], ys[c.row + c.rows]); all.any { b.contains(it.box.centerX, it.box.centerY) } }
        // Most cells of a table have text. Between the lines of a chart there is hardly any.
        val real = grids.filter { it.cells.size > 3 && it.filled() * 3 > it.cells.size && !Rules.isChart(it, found, page) }
        val charts = grids.filter { it.cells.size > 3 && it !in real }.map { it.box } + axes(found, all) + (if (page.fromSlides) emptyList() else drawings(page, all).filter { d -> isDiagram(d, all) && real.none { it.box.intersects(d) } })
        // Words of charts, formulas and text that is turned to the side stay in the picture.
        val formulas = FormulaFinder.displays(printed, found, emptyList(), emptyList(), ::segments)
        val keep = merge(charts.map { withLabels(it, all) }) + (formulas.items.map { it.box } + formulas.pictures).map { it.inset(-3f) } + page.turned.map { it.inset(-1f) }
        val tables = real.filter { g -> keep.none { it.intersects(g.box) } }
        // Lines under words are written with them.
        val lines = found.horizontal.filter { r -> all.any { belongs(r, it) && r.from > it.x0 - 2 && r.to < it.x1 + 2 } }
        val items = ArrayList<Item>()
        val texts = tables.associateWith { LinkedHashMap<GridCell, MutableList<Segment>>() }
        for (s in all.map { mark(it, lines) }) {
            if (keep.any { it.contains(s.box.centerX, s.box.centerY) }) continue
            val table = tables.firstOrNull { it.box.contains(s.box.centerX, s.box.centerY) }
            if (table == null) items += TextItem(s)
            // A printed line can run through several cells.
            else s.chars.groupBy { table.cellAt(it.centerX, it.centerY) ?: table.cellAt(s.box.centerX, s.box.centerY) }.forEach { (cell, part) ->
                if (cell != null && part.any { it.c > 32 }) texts.getValue(table).getOrPut(cell) { ArrayList() } += Segment(part.dropWhile { it.c <= 32 }.dropLastWhile { it.c <= 32 })
            }
        }
        tables.forEach { items += GridItem(it, texts.getValue(it), emptyMap()) }
        val ground = backdrop(keep, tables.map { it.box } + lines.map { PRect(it.from, it.at, it.to, it.at) })?.let { listOf(PictureItem(PRect(0f, 0f, page.width, page.height), it)) }.orEmpty()
        val inTables = found.fills.filter { f -> tables.any { it.box.contains(f.box.centerX, f.box.centerY) } }
        return PageItems(page.width, page.height, items.sortedBy { it.box.y0 }, inTables, page.links, ground, slide = true)
    }

    /** Charts show in the lines behind them: several of equal length above each other, with a number or a name at most of them. */
    private fun axes(found: Rules.Found, text: List<Segment>): List<PRect> = (
        found.horizontal.filter { it.length > 60f }.groupBy { (it.to / 4).toInt() to (it.from / 4).toInt() }.values.filter { h -> h.size >= 4 && h.count { r -> text.any { it.visible.size < 24 && abs(it.box.centerY - r.at) < it.size && (it.x1 < r.from + 2 && it.x1 > r.from - it.size * 3 || it.x0 > r.to - 2 && it.x0 < r.to + it.size * 3) } } * 3 > h.size * 2 }
            .map { h -> PRect(h.minOf { it.from }, h.minOf { it.at }, h.maxOf { it.to }, h.maxOf { it.at }) } +
            found.vertical.filter { it.length > 60f }.groupBy { (it.to / 4).toInt() to (it.from / 4).toInt() }.values.filter { v -> v.size >= 4 && v.count { r -> text.any { it.visible.size < 24 && abs(it.box.centerX - r.at) < it.size && it.base > r.to && it.base < r.to + it.size * 3 } } * 3 > v.size * 2 }
                .map { v -> PRect(v.minOf { it.at }, v.minOf { it.from }, v.maxOf { it.at }, v.maxOf { it.to }) }
        )

    /** Whether the words in a drawing are only its labels: short, and spread over it. */
    private fun isDiagram(d: PRect, text: List<Segment>): Boolean {
        val inside = text.filter { d.contains(it.box.centerX, it.box.centerY) }
        if (inside.size < 5 || inside.any { it.visible.size > 24 }) return false
        return inside.map { (it.x0 / 12).toInt() }.distinct().size >= 4 && inside.map { (it.base / 12).toInt() }.distinct().size >= 3
    }

    private fun PRect.contains(x: Float, y: Float) = x in x0..x1 && y in y0..y1

    private fun PRect.within(page: SourcePage) = PRect(max(x0, 0f), max(y0, 0f), min(x1, page.width), min(y1, page.height)).takeIf { it.width > 3f && it.height > 3f }

    /** Cuts a line where the next letter is far away: that is a new column, a tab or a table cell. */
    private fun split(line: List<SourceChar>): List<Segment> {
        val result = ArrayList<Segment>()
        var run = ArrayList<SourceChar>()
        var end = Float.NaN
        fun flush() {
            if (run.any { it.c > 32 }) result += Segment(run.dropWhile { it.c <= 32 }.dropLastWhile { it.c <= 32 })
            run = ArrayList()
        }
        for (c in line) {
            if (c.c > 32) {
                val number = c.c in 48..57 && run.lastOrNull { it.c > 32 }?.let { it.c in 48..57 || it.c == '%'.code } == true
                if (!end.isNaN() && c.x0 - end > c.size * (if (number) 0.62f else 1.35f)) flush()
                end = c.x1
            }
            run += c
        }
        flush()
        return result
    }

    /** Whether a line was drawn under or through these words, and not below a whole paragraph or cell. */
    private fun belongs(r: Rule, s: Segment) = r.at in s.base - s.size * 0.5f..s.base + s.size * 0.32f && r.from > s.x0 - s.size && r.to < s.x1 + s.size && r.to > s.x0 && r.from < s.x1

    private fun mark(s: Segment, lines: List<Rule>): Segment {
        val own = lines.filter { belongs(it, s) }
        if (own.isEmpty()) return if (s.chars.none { it.underline || it.strike }) s else Segment(s.chars.map { it.lined(false, false) })
        return Segment(s.chars.map { c ->
            val over = own.filter { c.centerX in it.from..it.to }
            c.lined(over.any { it.at > s.base - s.size * 0.05f }, over.any { it.at in s.base - s.size * 0.5f..s.base - s.size * 0.12f })
        })
    }

    /** Fractions and roots within running text become little pictures in the line. */
    private fun small(page: SourcePage, all: List<List<SourceChar>>, found: Rules.Found): List<List<SourceChar>> {
        val odd = all.flatten().filter { it.c == 0xFFFD }
        val bars = if (all.none { l -> l.any { it.math || it.mark != 0 } }) emptyList() else found.single.filter { it.length in 3f..150f && it.thick < 1.5f }
        var lines = all
        /** Replaces [parts] by a picture in the line whose letters stand on [base]. */
        fun replace(parts: Set<SourceChar>, box: PRect, base: Float, bars: List<Rule> = emptyList(), known: Formula? = null): Boolean {
            fun near(c: SourceChar) = min(abs(c.x1 - box.x0), abs(c.x0 - box.x1))
            val like = lines.flatten().filter { it.c > 32 && it !in parts && abs(it.base - base) < it.size * 0.32f }.minByOrNull(::near) ?: return false
            if (near(like) > like.size * 2) return false
            val line = lines.first { like in it }
            val main = line.filter { it.c > 32 && it !in parts }.maxBy { it.size }
            val formula = known ?: FormulaReader.read(parts.toList(), bars + found.single.filter { r -> r !in bars && bars.isNotEmpty() && r.thick < 1.5f && r.from > box.x0 - 1 && r.to < box.x1 + 1.5f && r.at > box.y0 - 1.5f && r.at < box.y1 })?.singleOrNull()
            val image = if (formula != null) null else page.render(box.inset(-0.4f)) ?: return false
            // Spaces that made room for what is gone go too.
            lines = lines.map { l -> l.filter { it !in parts && !(it.c == 32 && it.centerX in box.x0..box.x1 && it.base in box.y0..box.y1 + main.size * 0.3f) } }.filter { it.isNotEmpty() } + listOf(listOf(SourceChar(SourceChar.PICTURE, box.x0, box.x1, main.base, main.size, main.look, math = true, picture = image?.let { box to it }, formula = formula)))
            return true
        }
        for (bar in bars) {
            val letters = lines.flatten().filter { it.c > 32 && it.c != SourceChar.PICTURE }
            val inside = letters.filter { it.centerX in bar.from - 1..bar.to + 1 }
            val below = inside.filter { it.base - bar.at in it.size * 0.55f..it.size * 1.45f }
            /** Letters with the small ones that hang below them. */
            fun withIndices(all: List<SourceChar>): List<SourceChar> {
                val size = all.maxOfOrNull { it.size } ?: return all
                return all + inside.filter { s -> s !in all && s.size < size * 0.85f && all.any { l -> s.base - l.base in 0f..l.size * 0.4f && s.x0 - l.x1 in -l.size * 0.2f..l.size * 0.9f } }
            }
            val root = letters.firstOrNull { it.c == 0x221A && abs(it.x1 - bar.from) < it.size * 0.5f && it.base > bar.at - it.size * 1.2f && it.base < bar.at + it.size * 1.6f }
            if (root == null && isOver(bar, below, letters, bars)) {
                val parts = withIndices(below).toSet()
                val box = parts.map { PRect(it.x0, it.base - it.size * 0.8f, it.x1, it.base + it.size * 0.25f) }.reduce(PRect::union).union(PRect(bar.from, bar.at - 0.5f, bar.to, bar.at + 0.5f))
                if (parts.none { it.c == 0xFFFD } && replace(parts, box, below.maxBy { it.size }.base, listOf(bar))) continue
            }
            val above = if (root != null) emptyList() else inside.filter { bar.at - it.base in -it.size * 0.05f..it.size * 0.75f }.let { all ->
                // Letters of the line above can come down as far as a small fraction reaches up.
                all.filter { big -> all.none { it.size < big.size * 0.85f && it.base - big.base > big.size * 0.35f } }
            }
            if (below.isEmpty() || root == null && above.isEmpty()) continue
            val signs = if (root != null) listOf(root) else letters.filter { it.c == 0x221A && it.x0 > bar.from - 2 && it.x1 < bar.to + 2 && abs(it.base - bar.at) < it.size * 1.6f }
            val parts = (withIndices(above) + withIndices(below) + signs).toSet()
            // Letters that go on beyond the bar belong to a line of text above a rule.
            // Digits of a formula can come from the font of the text, but then they are smaller.
            val little = root == null && parts.all { p -> p.size < 0.85f * (letters.filter { it !in parts && abs(it.base - bar.at) < it.size * 0.6f && min(abs(it.x0 - bar.to), abs(it.x1 - bar.from)) < it.size * 2 }.maxOfOrNull { it.size } ?: 0f) }
            if (parts.none { it.math } && !little || parts.any { it !== root && (it.x0 < bar.from - 2.5f || it.x1 > bar.to + 2.5f) }) continue
            val usual = letters.filter { it !in parts }.maxOfOrNull { c -> if (abs(c.base - bar.at) < c.size * 1.2f) c.size else 0f } ?: 0f
            if (parts.size > 24 && parts.any { it.size > usual * 0.85f }) continue
            var box = parts.map { PRect(it.x0, it.base - it.size * 0.8f, it.x1, it.base + it.size * 0.25f) }.reduce(PRect::union).union(PRect(bar.from, bar.at - 0.5f, bar.to, bar.at + 0.5f))
            if (root != null) box = PRect(box.x0, bar.at - 0.6f, box.x1, box.y1)
            replace(parts, box, if (root != null) below.maxOf { it.base } else bar.at + usual * 0.25f, listOf(bar))
        }
        if (bars.isNotEmpty() || all.any { l -> l.any { it.math || it.mark != 0 } }) for (i in inLine(lines)) {
            replace(i.parts.toSet(), i.parts.map { PRect(it.x0, it.base - it.size * 0.8f, it.x1, it.base + it.size * 0.25f) }.reduce(PRect::union), i.base, known = i.formula)
        }
        // Signs without a known letter behind them, unless the whole text is like that.
        if (odd.size <= max(3, all.sumOf { it.size } / 40)) for (c in odd) {
            replace(setOf(c), PRect(c.x0, c.base - c.size * 0.85f, c.x1, c.base + c.size * 0.25f), c.base)
        }
        return lines
    }

    /** Whether [bar] is drawn over the letters [below]: it ends where they do, and the text beside goes on at their height. */
    private fun isOver(bar: Rule, below: List<SourceChar>, letters: List<SourceChar>, bars: List<Rule>): Boolean {
        val first = below.maxByOrNull { it.size } ?: return false
        val size = first.size
        val main = below.filter { it.size > size * 0.85f }
        if (main.any { abs(it.base - first.base) > size * 0.05f } || below.none { it.ink != null || it.math || it.look.italic }) return false
        val top = main.minOf { it.ink?.y0 ?: (it.base - size * 0.68f) }
        if (top - bar.at !in -size * 0.02f..size * 0.3f) return false
        if (abs(main.minOf { it.x0 } - bar.from) > size * 0.25f || abs(main.maxOf { it.x1 } - bar.to) > size * 0.25f) return false
        val beside = letters.filter { it !in below && it.size > size * 0.85f && min(abs(it.x1 - bar.from), abs(it.x0 - bar.to)) < size * 1.5f && it.base > bar.at }
        // The text beside a fraction has its middle where the line is.
        if (beside.any { abs(it.base - it.size * MathSigns.AXIS - bar.at) < it.size * 0.12f }) return false
        fun isBelowAnother(c: SourceChar) = bars.any { it !== bar && abs(it.at - bar.at) < size * 0.3f && c.centerX in it.from..it.to }
        return beside.any { abs(it.base - first.base) < size * 0.05f && !MathSigns.isOperator(it.c) && !isBelowAnother(it) }
    }

    private class Inline(val parts: List<SourceChar>, val base: Float, val formula: Formula)

    /**
     * What a line of text cannot show with raised and lowered letters alone, with the line it stands on: arrows over
     * letters, an index right below a power, and integrals or sums with their limits.
     */
    private fun inLine(lines: List<List<SourceChar>>): List<Inline> {
        val all = lines.flatten().filter { it.c > 32 && it.c != SourceChar.PICTURE }
        val main = all.filter { it.math && MathSigns.isOperator(it.c) || Character.isLetter(it.c) || it.c == ')'.code }
        val little = all.filter { c -> c.size < 11f }.sortedBy { it.x0 }
        val places = little.groupBy { (it.base / 10f).toInt() }
        /** The small letters that begin at [x] and go on without a gap. */
        fun run(x: ClosedFloatingPointRange<Float>, base: ClosedFloatingPointRange<Float>, size: Float): List<SourceChar> {
            val near = ((base.start / 10f).toInt()..(base.endInclusive / 10f).toInt()).flatMap { places[it].orEmpty() }.filter { it.size < size && it.base in base }.sortedBy { it.x0 }
            val result = ArrayList<SourceChar>()
            for (c in near) {
                val last = result.lastOrNull()
                if (last == null && c.x0 in x || last != null && c.x0 - last.x1 in -c.size * 0.3f..c.size * 0.25f && abs(c.base - last.base) < (if (c.size < last.size * 0.9f || c.size > last.size * 1.1f) c.size * 0.55f else c.size * 0.1f)) result += c
            }
            return result
        }
        val before = HashMap<SourceChar, SourceChar>()
        for (l in lines) for (i in 1 until l.size) before[l[i]] = l[i - 1]
        /** The upright letters that end with [m], such as those of dist. */
        fun word(m: SourceChar): List<SourceChar> {
            val result = arrayListOf(m)
            while (!m.look.italic && result.size < 12) {
                val last = before[result.last()] ?: break
                if (!Character.isLetter(last.c) || last.look != m.look || last.base != m.base || result.last().x0 - last.x1 > m.size * 0.1f) break
                result += last
            }
            return result.reversed()
        }
        val used = HashSet<SourceChar>()
        val result = ArrayList<Inline>()
        for (m in main) {
            if (m in used) continue
            val small = m.size * 0.85f
            var own: Formula? = null
            var base = m.base
            val parts = if (MathSigns.isOperator(m.c)) {
                val signs = main.filter { it.c == m.c && it !in used && abs(it.base - m.base) < 1f && it.x0 >= m.x0 && it.x0 - m.x0 < m.size * 1.6f }
                val ink = signs.map { it.ink ?: PRect(it.x0, it.base - it.size * 0.8f, it.x1, it.base + it.size * 0.2f) }.reduce(PRect::union)
                val end = ink.x1 - m.size * 0.55f..ink.x1 + m.size * 0.25f
                val up = run(end, ink.y0 - 1..ink.centerY, small)
                val down = run(end, ink.centerY..ink.y1 + m.size * 0.35f, small)
                own = FormulaReader.operator(signs, up, down)
                base = all.filter { it.size >= small && it !in signs && it.x0 > m.x0 && it.x0 - m.x1 < m.size * 2 && abs(it.base - m.base) < m.size }.minByOrNull { it.x0 }?.base ?: base
                signs + up + down
            } else {
                val at = m.x1 - m.size * 0.12f..m.x1 + m.size * 0.2f
                val up = run(at, m.base - m.size * 0.6f..m.base - m.size * 0.2f, small)
                val down = if (up.isEmpty()) up else run(at, m.base + m.size * 0.08f..m.base + m.size * 0.4f, small)
                if (up.isNotEmpty() && down.isNotEmpty() && Character.isLetter(m.c)) word(m) + up + down
                else if (m.mark != 0 && java.text.Normalizer.normalize(String(Character.toChars(m.c)) + String(Character.toChars(m.mark)), java.text.Normalizer.Form.NFC).length > 1 && m.mark !in 0x300..0x36F) listOf(m)
                else continue
            }
            if (parts.any { it in used || it.c == 0xFFFD }) continue
            // Only as a formula. What cannot be read stays as it is.
            val formula = own ?: if (MathSigns.isOperator(m.c)) continue else FormulaReader.read(parts, emptyList())?.singleOrNull() ?: continue
            used += parts
            result += Inline(parts, base, formula)
        }
        return result
    }

    /** Letters of other fonts and raised letters come as lines of their own; here they get back to their place. */
    private fun rows(lines: List<List<SourceChar>>): List<List<SourceChar>> {
        class Run(var chars: List<SourceChar>) {
            val main = chars.filter { it.c > 32 }.maxByOrNull { it.size } ?: chars[0]
            var x0 = chars.minOf { it.x0 }
            var x1 = chars.maxOf { it.x1 }
            var parts = 1
        }
        fun fits(big: Run, small: Run): Boolean {
            val d = small.main.base - big.main.base
            val size = big.main.size
            val level = if (small.main.size < size * 0.85f) d > -size * 0.62f && d < size * 0.3f else kotlin.math.abs(d) < small.main.size * 0.3f
            return level && small.x0 < big.x1 + size * 0.5f && small.x1 > big.x0 - size * 0.5f
        }
        val result = ArrayList<Run>()
        for (run in lines.filter { l -> l.any { it.c > 32 } }.map(::Run).sortedBy { it.main.base }) {
            var joined = run
            while (true) {
                val home = result.takeLast(24).lastOrNull { if (it.main.size >= joined.main.size) fits(it, joined) else fits(joined, it) } ?: break
                result -= home
                joined = Run(home.chars + joined.chars).also { it.parts = home.parts + joined.parts }
            }
            result += joined
        }
        return result.map { r ->
            if (r.parts == 1 || r.chars.any { it.c in 0x590..0x8FF }) r.chars else {
                // The second letter of a ligature has no width and begins where the next one does.
                val sorted = r.chars.filter { it.c > 32 }.sortedBy { if (it.x1 - it.x0 < 0.01f) it.x0 - it.size * 0.2f else it.x0 }
                // The same word printed twice at one place, to look bolder.
                val letters = sorted.filterIndexed { i, c -> (max(0, i - 3) until i).none { k -> sorted[k].let { it.c == c.c && abs(it.x0 - c.x0) < c.size * 0.17f && abs(it.base - c.base) < c.size * 0.12f && it.size == c.size } } }
                // Spaces that had only made room for the other letters are dropped.
                val spaces = r.chars.filter { s -> s.c <= 32 && letters.none { it.x0 < s.x1 - s.size * 0.08f && it.x1 > s.x0 + s.size * 0.08f } }
                val all = if (spaces.isEmpty()) letters else (letters + spaces).sortedBy { if (it.x1 - it.x0 < 0.01f) it.x0 - it.size * 0.2f else it.x0 }
                // Parts that were apart had no space between them.
                all.flatMapIndexed { i, c ->
                    val last = all.getOrNull(i - 1)
                    if (last != null && last.c > 32 && c.c > 32 && c.x0 - last.x1 > max(c.size, last.size) * (if (MathSigns.isPunctuation(c.c) || c.c == ')'.code) 0.3f else 0.17f)) listOf(SourceChar(32, last.x1, c.x0, last.base, last.size, last.look), c) else listOf(c)
                }
            }
        }
    }

    /** Colored areas and frames without text in them. */
    private fun shapes(page: SourcePage, found: Rules.Found, frames: List<PRect>, text: List<Segment>, taken: List<PRect>): List<PictureItem> {
        val fills = found.fills.filter { !Rules.isWhite(it.color) }.map { it.box }.filter { it.width >= 5f && it.height >= 5f && it.width * it.height < page.width * page.height * 0.45f }
        val free = (fills + frames).filter { b -> taken.none { it.intersects(b) } && text.none { it.box.intersects(b) } }
        return merge(free).filter { it.width >= 8f && it.height >= 8f && text.none { s -> s.box.intersects(it) } }.mapNotNull { b ->
            val box = b.inset(-1f).within(page) ?: return@mapNotNull null
            page.render(box)?.let { PictureItem(box, it) }
        }
    }

    /** Lines that divide the text. Underlines, table borders and strokes of drawings are not among them. */
    private fun lines(found: Rules.Found, page: SourcePage, grids: List<Grid>, drawings: List<PRect>, text: List<Segment>): List<RuleItem> =
        found.horizontal.filter { r ->
            r.length > 40f && r.at in 1f..page.height - 1 && !Rules.isWhite(r.color) &&
                grids.none { r.at in it.box.y0 - 4..it.box.y1 + 4 && r.from < it.box.x1 && r.to > it.box.x0 } &&
                drawings.none { it.contains((r.from + r.to) / 2, r.at) } &&
                text.none { s -> belongs(r, s) }
        }.map { RuleItem(PRect(it.from, it.at - 0.3f, it.to, it.at + 0.3f), it.color, it.thick) }

    /** Sliced pictures are drawn as strips that touch each other. */
    private fun touching(images: List<SourceImage>): List<List<SourceImage>> {
        val groups = ArrayList<MutableList<SourceImage>>()
        for (i in images) {
            val near = groups.filter { g -> g.any { o -> strips(o.box, i.box) } }
            groups -= near.toSet()
            groups += (near.flatten() + i).toMutableList()
        }
        return groups
    }

    private fun strips(a: PRect, b: PRect): Boolean {
        val same = abs(a.x0 - b.x0) < 1.5f && abs(a.x1 - b.x1) < 1.5f && (abs(a.y1 - b.y0) < 1.5f || abs(b.y1 - a.y0) < 1.5f) ||
            abs(a.y0 - b.y0) < 1.5f && abs(a.y1 - b.y1) < 1.5f && (abs(a.x1 - b.x0) < 1.5f || abs(b.x1 - a.x0) < 1.5f)
        val over = a.inset(-0.5f).let { it.x0 <= b.x0 && it.y0 <= b.y0 && it.x1 >= b.x1 && it.y1 >= b.y1 }
        val under = b.inset(-0.5f).let { it.x0 <= a.x0 && it.y0 <= a.y0 && it.x1 >= a.x1 && it.y1 >= a.y1 }
        return same || over || under
    }

    // ---- Drawings -----------------------------------------------------------------------------

    private const val STEP = 4f

    /** Areas with curves and slanted lines: charts, diagrams, logos. Found on a coarse map of the page. */
    private fun drawings(page: SourcePage, text: List<Segment>): List<PRect> {
        val complex = page.vectors.filter { !it.rectangle && it.box.width > 3.2f && it.box.height > 3.2f && it.box.width < page.width * 0.97f }
        if (complex.isEmpty()) return emptyList()
        val w = (page.width / STEP).toInt() + 1
        val h = (page.height / STEP).toInt() + 1
        val marked = BooleanArray(w * h)
        fun mark(b: PRect) {
            for (y in max(0, (b.y0 / STEP).toInt())..min(h - 1, (b.y1 / STEP).toInt())) for (x in max(0, (b.x0 / STEP).toInt())..min(w - 1, (b.x1 / STEP).toInt())) marked[y * w + x] = true
        }
        // Backgrounds of paragraphs, cells and pages do not belong to a drawing.
        val area = page.width * page.height
        page.vectors.filter { it.box.width * it.box.height < area * 0.6f && !(it.rectangle && !it.stroked && it.box.width > page.width * 0.6f && it.box.height > 6f) }.forEach { mark(it.box) }
        val label = IntArray(w * h)
        val boxes = ArrayList<PRect>()
        val queue = IntArray(w * h)
        for (start in marked.indices) {
            if (!marked[start] || label[start] != 0) continue
            val id = boxes.size + 1
            var head = 0
            var tail = 0
            queue[tail++] = start
            label[start] = id
            var x0 = w; var y0 = h; var x1 = 0; var y1 = 0
            while (head < tail) {
                val at = queue[head++]
                val x = at % w
                val y = at / w
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                // Parts up to one step apart belong together.
                for (dy in -2..2) for (dx in -2..2) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val n = ny * w + nx
                    if (marked[n] && label[n] == 0) { label[n] = id; queue[tail++] = n }
                }
            }
            boxes += PRect(x0 * STEP, y0 * STEP, (x1 + 1) * STEP, (y1 + 1) * STEP)
        }
        fun cell(b: PRect) = label[((b.centerY / STEP).toInt().coerceIn(0, h - 1)) * w + (b.centerX / STEP).toInt().coerceIn(0, w - 1)]
        val byArea = complex.groupBy { cell(it.box) }
        val chosen = boxes.filterIndexed { i, box ->
            val parts = byArea[i + 1].orEmpty()
            val big = parts.maxOfOrNull { min(it.box.width, it.box.height) } ?: 0f
            parts.isNotEmpty() && box.width >= 14f && box.height >= 10f && (parts.size >= 3 || big >= 14f) &&
                // Round corners of a frame around text do not make it a drawing.
                parts.sumOf { (it.box.width * it.box.height).toDouble() } > 0
        }
        // Exact edges instead of map squares.
        val exact = chosen.map { box ->
            val parts = page.vectors.filter { box.contains(it.box.centerX, it.box.centerY) && it.box.width * it.box.height < area * 0.6f }
            // MuPDF leaves room for pointed corners around curves, more than they need.
            val core = parts.map { v ->
                if (v.stroked && !v.rectangle) PRect(v.box.x0 + min(24f, v.box.width * 0.2f), v.box.y0 + min(24f, v.box.height * 0.2f), v.box.x1 - min(24f, v.box.width * 0.2f), v.box.y1 - min(24f, v.box.height * 0.2f)) else v.box
            }.reduce(PRect::union)
            // A frame or background around everything shows where it ends.
            parts.filter { it.rectangle }.map { it.box }.firstOrNull { it.width > core.width * 0.95f && it.height > core.height * 0.95f }?.let { return@map it.inset(-1f) }
            var full = parts.map { it.box }.reduce(PRect::union).inset(-1f)
            for (s in text) if (s.box.intersects(full) && !s.box.intersects(core)) full = when {
                s.box.centerY < core.y0 -> PRect(full.x0, max(full.y0, min(s.box.y1, core.y0)), full.x1, full.y1)
                s.box.centerY > core.y1 -> PRect(full.x0, full.y0, full.x1, min(full.y1, max(s.box.y0, core.y1)))
                else -> full
            }
            full
        }
        return merge(exact).mapNotNull { it.within(page) }
    }

    private fun merge(boxes: List<PRect>): List<PRect> {
        val result = ArrayList(boxes)
        while (true) {
            val pair = result.indices.firstNotNullOfOrNull { i -> (i + 1 until result.size).firstOrNull { j -> result[i].inset(-6f).intersects(result[j]) }?.let { i to it } } ?: return result
            val b = result.removeAt(pair.second)
            result[pair.first] = result[pair.first].union(b)
        }
    }

    /** The coloured area a chart with its names stands on, when there is no running text on it. */
    private fun panel(d: PRect, page: SourcePage, text: List<Segment>, area: Float): PRect =
        page.vectors.filter { f -> !f.stroked && !Rules.isWhite(f.color) && f.box.inset(-1f).let { it.x0 <= d.x0 && it.y0 <= d.y0 && it.x1 >= d.x1 && it.y1 >= d.y1 } && f.box.width * f.box.height < area * 0.75f }
            .minByOrNull { it.box.width * it.box.height }?.box?.takeIf { b -> d.width * d.height > b.width * b.height * 0.3f && text.none { it.visible.size > 40 && b.contains(it.box.centerX, it.box.centerY) } } ?: d

    private val CAPTION = Regex("""^\s*(fig|figure|table|şəkil|cədvəl|tablo|şekil|рис|табл)\b""", RegexOption.IGNORE_CASE)

    /** Numbers and names at the axes of a chart are part of it. */
    private fun withLabels(drawing: PRect, text: List<Segment>): PRect {
        var box = drawing
        val usual = text.flatMap { it.visible }.groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key ?: 0f
        // A line at the edge of the running text belongs to it.
        fun running(s: Segment) = s.size > usual * 0.93f && text.count { abs(it.x0 - s.x0) < 1.5f && it.visible.size > 20 } >= 3
        repeat(2) {
            val reach = box.inset(-max(9f, usual * 1.3f))
            text.filter { s ->
                !CAPTION.containsMatchIn(s.text) && !running(s) && s.visible.size <= 40 && s.box.intersects(reach) &&
                    s.box.width < box.width * 0.8f && !(box.x0 <= s.box.x0 && box.x1 >= s.box.x1 && box.y0 <= s.box.y0 && box.y1 >= s.box.y1)
            }.forEach { box = box.union(it.box.inset(-1f)) }
        }
        return box
    }
}
