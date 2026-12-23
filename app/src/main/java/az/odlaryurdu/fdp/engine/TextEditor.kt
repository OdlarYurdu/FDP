package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredTextWalker
import java.io.File
import kotlin.math.abs

/**
 * Edits text that is already printed on a page.
 *
 * PDF has no words or paragraphs, only positioned glyphs. So an edit removes the old glyphs from the
 * page and draws the new ones in the same place: with the document's own font when it contains every
 * needed letter, otherwise with a metric-compatible bundled one (Liberation = Arial/Times/Courier).
 */
class TextEditor internal constructor(private val session: PdfSession) {

    private class Glyph(
        val c: Int, val origin: PPoint, val quad: PQuad, val font: Font, val size: Float, val color: Int,
        val flags: Int,
    ) {
        /** How far the letter stands above the line it is in; negative for lowered ones. */
        var rise = 0f
        /** False for spaces MuPDF made up from a gap between words. */
        val isReal get() = flags and SYNTHETIC == 0
    }

    private class Line(val direction: PPoint, val vertical: Boolean, val glyphs: List<Glyph>) {
        val text = buildString { glyphs.forEach { appendCodePoint(it.c) } }
        val rect = PRect.bounding(glyphs.flatMap { listOf(it.quad.ul, it.quad.ur, it.quad.ll, it.quad.lr) })
        val isHorizontal get() = !vertical && direction.x > 0.999f

        private val visible = glyphs.filter { it.c > 32 }
        val size = visible.groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key ?: 0f
        /** Where the letters stand that are neither raised nor lowered. */
        private val level = visible.filter { it.size == size }.map { height(it.origin) }.let { all -> all.maxByOrNull { h -> all.count { abs(it - h) < size * 0.05f } } } ?: 0f
        val left = visible.firstOrNull()?.origin?.x ?: rect.x0
        val right = visible.lastOrNull()?.quad?.ur?.x ?: rect.x1
        val baseline = if (visible.isEmpty()) rect.y1 else -level
        val firstWordWidth = visible.firstOrNull()?.let { first ->
            glyphs.dropWhile { it.c <= 32 }.takeWhile { it.c > 32 }.last().quad.ur.x - first.origin.x
        } ?: 0f
        /** The colour and weight shared by the whole line, or null when it is mixed. */
        val uniformLook = visible.map { it.color to it.font.isBold }.distinct().singleOrNull()
        val startsListItem = LIST_ITEM.containsMatchIn(text)

        init {
            glyphs.forEach { g -> g.rise = (height(g.origin) - level).takeIf { it != 0f && abs(it) > size * 0.02f } ?: 0f }
        }

        private fun height(p: PPoint) = p.x * direction.y - p.y * direction.x
    }

    private enum class Align { LEFT, CENTER, RIGHT, JUSTIFY }

    private class Row(val chars: List<StyledChar>, val width: Float, val endsParagraph: Boolean)

    /** A run of glyphs in its final place on the page. */
    private class Placement(
        val font: String, val glyphs: IntArray, val size: Float, val at: PPoint, val dir: PPoint, val color: Int, val width: Float,
    ) {
        /** Corners of the area the run covers: from the descenders to the capitals. */
        val corners get() = listOf(at, PPoint(at.x + dir.x * width, at.y + dir.y * width)).flatMap { p ->
            listOf(-0.7f, 0.2f).map { PPoint(p.x - dir.y * size * it, p.y + dir.x * size * it) }
        }
    }

    private data class RunStyle(val font: Font, val style: TextStyle)

    /** A letter to draw, with the look and the height it takes from the text it replaces. */
    private class StyledChar(val c: Int, val look: RunStyle, val rise: Float)

    /** A glyph to draw a letter with; number 0 when the font has none. */
    private class Shape(val font: Font, val resource: String, val glyph: Int)

    private class Shapes(private val fonts: Map<TextStyle, (Int) -> Shape>) {
        operator fun get(ch: StyledChar) = fonts.getValue(ch.look.style)(ch.c)
    }

    /** Everything that can be edited on a page: its lines of text. */
    fun lines(page: Int): List<EditableText> = paragraphs(page).flatMapIndexed { b, block ->
        block.mapIndexedNotNull { l, line ->
            if (line.vertical || line.text.isBlank()) return@mapIndexedNotNull null
            EditableText(page, b, l, line.text, line.rect, dominant(line.glyphs).style, block.size > 1)
        }
    }

    fun lineAt(page: Int, at: PPoint): EditableText? =
        lines(page).filter { it.rect.inset(-4f).contains(at) }.minByOrNull { abs(it.rect.centerY - at.y) }

    /** The whole paragraph [line] belongs to, for edits that should wrap again. */
    fun paragraph(line: EditableText): EditableText {
        val block = paragraphs(line.page)[line.block]
        return line.copy(
            line = -1,
            text = join(line.page, block).glyphs.joinToString("") { String(Character.toChars(it.c)) },
            rect = block.map { it.rect }.reduce(PRect::union),
        )
    }

    /**
     * Replaces the text of [target] with [newText]; empty text just removes it.
     * @throws UnsupportedGlyphException when no available font has a needed letter
     * @throws NoRoomException when the text would end up outside the page or on top of something else
     */
    fun replace(target: EditableText, newText: String, override: StyleOverride = StyleOverride()) {
        val block = paragraphs(target.page)[target.block]
        if (target.line < 0) replaceParagraph(target.page, block, newText.trimEnd(), override)
        else replaceLine(target.page, block, target.line, newText.replace('\n', ' ').trimEnd(), override)
    }

    private fun replaceLine(page: Int, block: List<Line>, index: Int, newText: String, override: StyleOverride) {
        val line = block[index]
        val old = line.glyphs.dropLastWhile { it.c <= 32 }
        val new = newText.codePoints().toArray()
        // Untouched letters at the start stay exactly as they are in the file.
        val prefix = if (override.isEmpty) commonPrefix(old, new) else 0
        if (override.isEmpty && prefix == old.size && prefix == new.size) return
        val chars = restyle(old, new, override).drop(prefix)
        val start = if (prefix < old.size) onLine(old[prefix], line.direction) else endOf(old.last(), line.direction)
        val letters = lettersFor(page, chars, old)
        // A line on its own can wrap or shrink when it grows into something else.
        if (block.size == 1 && line.isHorizontal && override.size == null) {
            val end = start.x + chars.sumOf { advance(it, letters.measures).toDouble() }.toFloat()
            if (end > roomRightOf(line, others(page, block), columnOf(page, block).right) + line.size * 0.1f) {
                return replaceParagraph(page, block, newText, override)
            }
        }
        val spaces = chars.count { it.c == 32 }
        // In a justified paragraph the line keeps ending at the margin.
        val justified = spaces > 0 && index < block.lastIndex && alignment(block) == Align.JUSTIFY
        fun gap(fonts: Shapes) = ((line.right - start.x - chars.sumOf { advance(it, fonts).toDouble() }.toFloat()) / spaces)
            .takeIf { justified && it > -line.size * 0.08f && it < line.size }
        /** How much of the line there is room for: 1 when all of it fits. */
        fun share(fonts: Shapes): Float {
            if (!line.isHorizontal || gap(fonts) != null) return 1f
            val width = chars.sumOf { advance(it, fonts).toDouble() }.toFloat()
            val size = session.pageSize(page)
            val column = columnOf(page, block)
            val margin = size.x1 - (blocks(page).flatten().filter { it.isHorizontal && it.text.isNotBlank() }.minOf { it.left } - size.x0)
            val right = when {
                // A size chosen on purpose may go past the paragraph, but not off the page.
                override.size != null -> size.x1 - line.size * 0.5f
                column.align == Align.JUSTIFY -> roomRightOf(line, others(page, block), column.right) + line.size * 0.1f
                // Lines of different lengths do not show where the text ends. The margins of a page are mostly alike.
                else -> roomRightOf(line, others(page, block), maxOf(column.right, margin)) + line.size * 0.1f
            }
            return ((right - start.x) / width).coerceIn(0.1f, 1f)
        }
        if (block.size > 1 && override.isEmpty && share(letters.measures) < 1f) {
            // What no longer fits goes on in the lines below.
            val joined = join(page, block)
            val text = StringBuilder()
            joined.glyphs.take(joined.starts[index]).forEach { text.appendCodePoint(it.c) }
            var words = newText.trim()
            // Half a word in the line above only goes on in this one when its other half is still there.
            if (joined.splits(index)) {
                val half = line.text.trim().takeWhile { it.isLetter() }
                if (!words.startsWith(half) || words.getOrNull(half.length)?.isLetter() == true) text.append("- ")
            }
            val next = joined.starts.getOrNull(index + 1)
            if (next != null) when {
                !joined.splits(index + 1) -> words += String(Character.toChars(joined.glyphs[next - 1].c))
                words.endsWith('-') -> words = words.dropLast(1)
                else -> words += " "
            }
            text.append(words)
            if (next != null) joined.glyphs.drop(next).forEach { text.appendCodePoint(it.c) }
            return replaceParagraph(page, block, text.toString(), override)
        }
        rewrite(page, line.glyphs.drop(prefix), old, old.getOrNull(prefix - 1), chars, letters) { fonts ->
            place(fonts, chars, start, line.direction, gap(fonts) ?: 0f, share(fonts))
        }
    }

    /** Everything written on the page outside of [block]. */
    private fun others(page: Int, block: List<Line>): List<PRect> {
        val own = block.map { it.rect }
        return blocks(page).flatten().filter { it.text.isNotBlank() }.map { it.rect }.filter { it !in own }
    }

    /** How far to the right [line] may reach before it meets one of [others]; at most to [right]. */
    private fun roomRightOf(line: Line, others: List<PRect>, right: Float): Float {
        val next = others.filter { it.x0 > line.right - line.size * 0.1f && it.y0 < line.baseline && it.y1 > line.baseline - line.size * 0.5f }.minOfOrNull { it.x0 }
        return if (next == null) right else minOf(right, maxOf(line.right, next - line.size * 0.2f))
    }

    /** @param entire lay out all lines again, also those above the change */
    private fun replaceParagraph(page: Int, block: List<Line>, newText: String, override: StyleOverride, entire: Boolean = false) {
        val joined = join(page, block)
        val old = joined.glyphs
        val new = newText.codePoints().toArray()
        val prefix = commonPrefix(old, new)
        if (override.isEmpty && prefix == old.size && prefix == new.size) return
        // Lines above the change stay as they are. A change in the first word of a line can move that
        // word up, so then the line above is laid out again too.
        val from = if (entire || !override.isEmpty) 0 else joined.starts.indexOfLast { start ->
            start == 0 || start <= prefix && (start until minOf(prefix, old.size)).any { old[it].c <= 32 }
        }
        val lines = block.drop(from)
        val chars = restyle(old, new, override).drop(joined.starts[from])
        val area = columnOf(page, block)
        val align = area.align
        val bodyLeft = area.left
        val firstLeft = if (from == 0 && align != Align.CENTER && align != Align.RIGHT) block.first().left else bodyLeft
        val right = area.right
        val oldSize = dominant(old).style.size
        val steps = block.map { it.baseline }.zipWithNext { a, b -> b - a }.sorted()
        val leading = (steps.getOrNull(steps.size / 2) ?: (oldSize * 1.2f)) * ((override.size ?: oldSize) / oldSize)
        val kept = block.take(from).flatMap { it.glyphs }.lastOrNull { it.isReal }
        val others = others(page, block)
        val rights = lines.map { roomRightOf(it, others, right) }
        val bottom = session.pageSize(page).y1
        fun leftOf(row: Int) = if (row == 0) firstLeft else bodyLeft
        fun rightOf(row: Int) = rights.getOrElse(row) { right }
        fun baselineOf(row: Int) = if (override.size == null && row < lines.size) lines[row].baseline else lines.last().baseline + (row - lines.lastIndex) * leading
        fun rows(fonts: Shapes, scale: Float) = wrap(chars, fonts, scale) { rightOf(it) - leftOf(it) }
        fun onPage(rows: List<Row>) = rows.size <= lines.size || baselineOf(rows.lastIndex) < bottom
        /** Whether no word is too long for its row, and the rows that were not there before stay clear of everything else. */
        fun fits(rows: List<Row>) = onPage(rows) && rows.withIndex().all { (i, row) ->
            row.chars.any { it.c == 32 } || row.width <= (rightOf(i) - leftOf(i)) * 1.05f + 0.5f
        } && (lines.size until rows.size).all { i ->
            val y = baselineOf(i)
            others.none { it.x1 > leftOf(i) && it.x0 < leftOf(i) + rows[i].width && it.y1 > y - oldSize * 0.6f && it.y0 < y }
        }
        // Text that grows into what stands below gets a little smaller instead, like in a full text box.
        fun scaleFor(fonts: Shapes) = if (override.size != null) 1f else SCALES.firstOrNull { fits(rows(fonts, it)) }
        val letters = lettersFor(page, chars, old)
        val measured = scaleFor(letters.measures)
        // Then all of its lines do, or it would look patched.
        if (from > 0 && measured != 1f) return replaceParagraph(page, block, newText, override, entire = true)
        // Nothing has been touched yet, so the text can still be made shorter.
        if (measured == null || !onPage(rows(letters.measures, measured))) throw NoRoomException()
        rewrite(page, lines.flatMap { it.glyphs }, old, kept, chars, letters) { fonts ->
            val scale = scaleFor(fonts) ?: throw NoRoomException()
            rows(fonts, scale).flatMapIndexed { i, row ->
                val left = leftOf(i)
                val free = rightOf(i) - left - row.width
                val spaces = row.chars.count { it.c == 32 }
                // Kerning made the old line a little shorter than its letters add up to: take that from the spaces.
                val squeeze = if (free < 0 && spaces > 0) free / spaces else 0f
                val gap = if (align == Align.JUSTIFY && !row.endsParagraph && spaces > 0) free / spaces else squeeze
                val x = when (align) {
                    Align.CENTER -> left + free.coerceAtLeast(0f) / 2
                    Align.RIGHT -> left + free.coerceAtLeast(0f)
                    else -> left
                }
                place(fonts, row.chars, PPoint(x, baselineOf(i)), PPoint(1f, 0f), gap, scale)
            }
        }
    }

    private fun commonPrefix(old: List<Glyph>, new: IntArray) =
        (0 until minOf(old.size, new.size)).takeWhile { old[it].c == new[it] }.size

    private fun alignment(block: List<Line>): Align {
        if (block.size < 2) return Align.LEFT
        val tolerance = block.first().size * 0.15f
        fun List<Float>.agree() = max() - min() <= tolerance
        val left = block.drop(1).map { it.left }.agree() && abs(block[0].left - block[1].left) < block[0].size * 4
        val right = block.map { it.right }
        return when {
            left && block.size > 2 && right.dropLast(1).agree() -> Align.JUSTIFY
            block.map { it.left }.agree() -> Align.LEFT
            block.map { (it.left + it.right) / 2 }.agree() -> Align.CENTER
            right.agree() -> Align.RIGHT
            else -> Align.LEFT
        }
    }

    private class Column(val left: Float, val right: Float, val align: Align)

    /** The strip a paragraph may fill when it is laid out again. */
    private fun columnOf(page: Int, block: List<Line>): Column {
        val lines = blocks(page).flatten().filter { it.isHorizontal && it.text.isNotBlank() }
        val first = block.first()
        val own = block.maxOf { it.right }
        if (block.size == 1) {
            // One line tells nothing about its column, so it may grow to where the page's text ends.
            val left = lines.minOfOrNull { it.left } ?: first.left
            val right = lines.maxOfOrNull { it.right } ?: own
            val centered = abs((first.left + own) - (left + right)) < first.size && first.left - left > first.size * 2
            return if (centered) Column(left, right, Align.CENTER) else Column(first.left, maxOf(own, right, session.pageSize(page).run { x1 - (left - x0) }), Align.LEFT)
        }
        val align = alignment(block)
        if (align == Align.CENTER || align == Align.RIGHT) return Column(block.minOf { it.left }, own, align)
        val left = block.drop(1).minOf { it.left }
        val right = lines.filter { abs(it.left - left) < first.size }.maxOfOrNull { it.right } ?: own
        return Column(left, maxOf(own, right), align)
    }

    // ---- Reading ------------------------------------------------------------------------------

    private fun blocks(page: Int): List<List<Line>> {
        val blocks = ArrayList<List<Line>>()
        session.structuredText(page).walk(object : StructuredTextWalker {
            private var lines = ArrayList<Line>()
            private var glyphs = ArrayList<Glyph>()
            private var direction = PPoint(1f, 0f)
            private var vertical = false

            override fun beginTextBlock(bbox: Rect?, flags: Int) { lines = ArrayList() }
            override fun endTextBlock() { if (lines.isNotEmpty()) blocks += lines }
            override fun beginLine(bbox: Rect?, wmode: Int, dir: Point) {
                glyphs = ArrayList()
                direction = dir.toPPoint()
                vertical = wmode != 0
            }
            override fun endLine() { if (glyphs.isNotEmpty()) lines.add(Line(direction, vertical, glyphs)) }
            override fun onChar(c: Int, origin: Point, font: Font, size: Float, q: Quad, argb: Int, flags: Int, bidi: Int) {
                // Right-to-left text needs reordering and shaping; it is left alone rather than damaged.
                if (bidi and 1 != 0) vertical = true
                glyphs.add(Glyph(if (c == 0xA0) 32 else c, origin.toPPoint(), q.toPQuad(), font, size, argb and 0xFFFFFF, flags))
            }
            override fun onImageBlock(bbox: Rect?, transform: Matrix?, image: Image?) = Unit
            override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit
            override fun endStruct() = Unit
            override fun onVector(bbox: Rect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
        })
        return blocks
    }

    /**
     * Lines grouped into paragraphs by how they stand on the page. MuPDF's own blocks are not used
     * because they break wherever a font or a word gap changes.
     */
    private fun paragraphs(page: Int): List<List<Line>> {
        val runs = ArrayList<ArrayList<Line>>()
        for (line in blocks(page).flatten().filter { it.text.isNotBlank() }) {
            val run = runs.lastOrNull()
            if (run != null && continues(run, line)) run.add(line) else runs.add(arrayListOf(line))
        }
        return runs.flatMap(::splitAtShortLines)
    }

    private fun continues(run: List<Line>, next: Line): Boolean {
        val last = run.last()
        if (!last.isHorizontal || !next.isHorizontal || next.startsListItem) return false
        val size = last.size
        if (abs(next.size - size) > size * 0.06f) return false
        val step = next.baseline - last.baseline
        if (step < size * 0.8f || step > size * 2f) return false
        if (run.size > 1 && abs(step - (last.baseline - run[run.size - 2].baseline)) > step * 0.12f) return false
        if (run.size == 1 && last.uniformLook != null && next.uniformLook != null && last.uniformLook != next.uniformLook) return false
        if (next.left >= last.right || next.right <= last.left) return false
        val sameLeft = if (run.size == 1) abs(next.left - last.left) < size * 4 else abs(next.left - last.left) < size * 0.6f
        return sameLeft || abs(next.left + next.right - last.left - last.right) < size || abs(next.right - last.right) < size * 0.2f
    }

    /** A line that had room for the next word was ended on purpose, so a new paragraph starts there. */
    private fun splitAtShortLines(run: List<Line>): List<List<Line>> {
        if (run.size < 2) return listOf(run)
        val centered = alignment(run) == Align.CENTER || alignment(run) == Align.RIGHT
        val limit = if (centered) run.maxOf { it.right - it.left } else run.maxOf { it.right }
        val result = arrayListOf(arrayListOf(run.first()))
        run.zipWithNext { line, next ->
            val used = if (centered) line.right - line.left else line.right
            if (used + next.firstWordWidth + line.size * 0.55f <= limit) result.add(arrayListOf(next)) else result.last().add(next)
        }
        return result
    }

    /** @property starts where each line begins in [glyphs] */
    private class Joined(val glyphs: List<Glyph>, val starts: List<Int>) {
        /** Whether line [line] begins in the middle of a word that was divided there. */
        fun splits(line: Int) = line in 1..starts.lastIndex && glyphs[starts[line] - 1].let { it.c > 32 && it.c != '-'.code }
    }

    /**
     * Lines of a paragraph as one text: words are joined by spaces and end-of-line hyphens removed, except in
     * words like "well-known". Lines that do not read like one text, as in an address, stay lines.
     */
    private fun join(page: Int, block: List<Line>): Joined {
        val result = ArrayList<Glyph>()
        val flows = flows(block)
        val words by lazy { blocks(page).flatten().flatMap { it.text.lowercase().split(NOT_IN_WORD) }.toSet() }
        val starts = block.mapIndexed { i, line ->
            val glyphs = line.glyphs.dropLastWhile { it.c <= 32 }.dropWhile { it.c <= 32 }
            if (i > 0) {
                val last = result.last()
                if (hyphenated(result, glyphs)) {
                    val first = result.takeLastWhile { it.c > 32 }.dropLast(1).letters()
                    val second = glyphs.takeWhile { it.c > 32 }.letters()
                    val whole = '-' in first || "$first-$second" in words || first in COMPOUNDS && first + second !in words
                    if (!whole) result.removeAt(result.lastIndex)
                } else result += Glyph(if (flows) 32 else '\n'.code, last.origin, last.quad, last.font, last.size, last.color, last.flags)
            }
            result.size.also { result += glyphs }
        }
        return Joined(result, starts)
    }

    private fun hyphenated(before: List<Glyph>, after: List<Glyph>) = before.size > 1 && before.last().c == '-'.code &&
        Character.isLetter(before[before.size - 2].c) && Character.isLowerCase(after.first().c)

    private fun List<Glyph>.letters() =
        joinToString("") { String(Character.toChars(it.c)) }.lowercase().trim { !it.isLetterOrDigit() }

    /** Whether the lines are one running text: then some line begins in the middle of a sentence or of a word. */
    private fun flows(block: List<Line>) = alignment(block) == Align.JUSTIFY || block.drop(1).any { line ->
        val first = line.text.trimStart().codePointAt(0)
        Character.isLetter(first) && !Character.isUpperCase(first) && !Character.isTitleCase(first)
    }

    private fun endOf(g: Glyph, dir: PPoint): PPoint {
        val width = g.quad.ul.distanceTo(g.quad.ur)
        val at = onLine(g, dir)
        return PPoint(at.x + dir.x * width, at.y + dir.y * width)
    }

    /** Where [g] would stand if it were neither raised nor lowered. */
    private fun onLine(g: Glyph, dir: PPoint) = PPoint(g.origin.x - dir.y * g.rise, g.origin.y + dir.x * g.rise)

    private fun lookOf(g: Glyph): RunStyle {
        val name = g.font.name.orEmpty()
        val plain = name.substringAfter('+').lowercase()
        val family = when {
            g.font.isMono || MONO_NAMES.any(plain::contains) -> FontFamily.MONO
            // Names come first: many files mark every embedded font as a serif one.
            SANS_NAMES.any(plain::contains) -> FontFamily.SANS
            SERIF_NAMES.any(plain::contains) || g.font.isSerif -> FontFamily.SERIF
            else -> FontFamily.SANS
        }
        val bold = g.font.isBold || listOf("bold", "black", "heavy", "cmbx").any(plain::contains)
        val italic = g.font.isItalic || listOf("italic", "oblique", "cmti").any(plain::contains)
        return RunStyle(g.font, TextStyle(name, family, bold, italic, g.size, g.color))
    }

    private fun dominant(glyphs: List<Glyph>): RunStyle =
        glyphs.filter { it.c > 32 }.ifEmpty { glyphs }.groupBy { lookOf(it).style }.maxBy { it.value.size }.value.first().let(::lookOf)

    // ---- Styling and layout -------------------------------------------------------------------

    /**
     * Gives every letter of the new text a look: letters kept from the old text keep theirs, new ones look
     * like the letters they replace, and inserted ones like the letter before them.
     */
    private fun restyle(old: List<Glyph>, new: IntArray, override: StyleOverride): List<StyledChar> {
        val limit = minOf(old.size, new.size)
        val prefix = (0 until limit).takeWhile { old[it].c == new[it] }.size
        val suffix = (0 until limit - prefix).takeWhile { old[old.size - 1 - it].c == new[new.size - 1 - it] }.size
        val replaced = old.subList(prefix, old.size - suffix).filter { it.c > 32 }
        val before = old[(prefix - 1).coerceAtLeast(0)]
        val flat = old.take(prefix).lastOrNull { it.rise == 0f && it.c > 32 } ?: old.drop(prefix).firstOrNull { it.rise == 0f && it.c > 32 } ?: before
        val model = when {
            replaced.isNotEmpty() -> replaced.first()
            // Text written behind a square metre does not go on up there.
            before.rise != 0f && old.getOrNull(prefix)?.rise != before.rise -> flat
            else -> before
        }
        // A raised number may become another one, but not a whole sentence.
        val space = (prefix until new.size - suffix).firstOrNull { new[it] <= 32 } ?: new.size
        val size = dominant(old).style.size
        return new.mapIndexed { i, c ->
            val source = when {
                i < prefix -> old[i]
                i >= new.size - suffix -> old[old.size - (new.size - i)]
                model.rise != 0f && i >= space -> flat
                else -> model
            }
            val look = lookOf(source)
            if (override.isEmpty) return@mapIndexed StyledChar(c, look, source.rise)
            val scale = (override.size ?: size) / size
            val own = if (source.rise != 0f && override.size != null) override.copy(size = look.style.size * scale) else override
            StyledChar(c, look.copy(style = look.style.with(own)), source.rise * scale)
        }
    }

    private fun TextStyle.with(o: StyleOverride) = copy(
        // A changed face can no longer come from the embedded font.
        fontName = if (o.family != null || o.bold != null || o.italic != null) "" else fontName,
        family = o.family ?: family, bold = o.bold ?: bold, italic = o.italic ?: italic,
        size = o.size ?: size, color = o.color ?: color,
    )

    private fun wrap(
        chars: List<StyledChar>, fonts: Shapes, scale: Float, width: (row: Int) -> Float,
    ): List<Row> {
        val rows = ArrayList<Row>()
        var row = ArrayList<StyledChar>()
        var rowWidth = 0f
        fun limit() = width(rows.size) * 1.015f + 0.5f
        fun flush(endsParagraph: Boolean) {
            val trimmed = row.dropLastWhile { it.c == 32 }
            rows += Row(trimmed, trimmed.sumOf { advance(it, fonts).toDouble() }.toFloat() * scale, endsParagraph)
            row = ArrayList()
            rowWidth = 0f
        }
        var i = 0
        while (i < chars.size) {
            if (chars[i].c == '\n'.code) {
                flush(true)
                i++
                continue
            }
            var end = i
            while (end < chars.size && chars[end].c != 32 && chars[end].c != '\n'.code) end++
            val word = chars.subList(i, end)
            val wordWidth = word.sumOf { advance(it, fonts).toDouble() }.toFloat() * scale
            if (row.isNotEmpty() && rowWidth + wordWidth > limit()) flush(false)
            row.addAll(word)
            rowWidth += wordWidth
            while (end < chars.size && chars[end].c == 32) {
                row.add(chars[end])
                rowWidth += advance(chars[end], fonts) * scale
                end++
            }
            i = end
        }
        if (row.isNotEmpty()) flush(true)
        return rows
    }

    private fun advance(ch: StyledChar, fonts: Shapes): Float {
        val shape = fonts[ch]
        return (if (shape.glyph == 0) SPACE else shape.font.advanceGlyph(shape.glyph)) * ch.look.style.size
    }

    /** Lays out one row from [start]; [gap] is added to the width of every space. */
    private fun place(
        fonts: Shapes, chars: List<StyledChar>, start: PPoint, dir: PPoint, gap: Float = 0f, scale: Float = 1f,
    ): List<Placement> {
        val result = ArrayList<Placement>()
        var pen = start
        var at = pen
        val glyphs = ArrayList<Int>()
        var first: StyledChar? = null
        fun emit() {
            val ch = first
            if (ch != null && glyphs.isNotEmpty()) {
                val style = ch.look.style
                val origin = PPoint(at.x + dir.y * ch.rise * scale, at.y - dir.x * ch.rise * scale)
                result += Placement(fonts[ch].resource, glyphs.toIntArray(), style.size * scale, origin, dir, style.color, at.distanceTo(pen))
            }
            glyphs.clear()
            at = pen
        }
        for (ch in chars) {
            val shape = fonts[ch]
            val run = first
            if (run != null && (run.look.style != ch.look.style || run.rise != ch.rise || shape.glyph != 0 && fonts[run].resource != shape.resource)) emit()
            // Fonts without a space glyph get a gap instead.
            if (shape.glyph == 0) emit()
            val isSpace = ch.c == 32
            val step = advance(ch, fonts) * scale + if (isSpace) gap else 0f
            pen = PPoint(pen.x + dir.x * step, pen.y + dir.y * step)
            if (shape.glyph == 0) {
                at = pen
            } else {
                if (glyphs.isEmpty()) first = ch
                glyphs.add(shape.glyph)
            }
            if (isSpace && gap != 0f) emit()
        }
        emit()
        return result
    }

    // ---- Writing ------------------------------------------------------------------------------

    /** Where the letters of a new text come from. */
    private inner class Letters(val needed: Map<TextStyle, Set<Int>>, val own: Map<TextStyle, OwnFont>) {
        /** For trying a layout out: a font that is once added to the document cannot be taken back. */
        val measures = Shapes(needed.mapValues { (style, letters) ->
            val choose = chooser(style, letters, own[style])
            val shapes = HashMap<Int, Shape>()
            return@mapValues { c: Int -> shapes.getOrPut(c) { choose(c).let { Shape(it.font, "", it.glyph) } } }
        })
    }

    /**
     * @param sample text around the change, to judge whether the document's fonts can be used again
     * @throws UnsupportedGlyphException when no available font has a needed letter
     */
    private fun lettersFor(page: Int, chars: List<StyledChar>, sample: List<Glyph>): Letters {
        val needed = chars.groupBy { it.look.style }.mapValues { (_, group) -> group.filter { it.c > 32 }.map { it.c }.toSet() }
        val looks = chars.associate { it.look.style to it.look }
        val printed = PrintedGlyphs()
        if (chars.isNotEmpty()) {
            try {
                session.pdfPage(page).runPageContents(printed, Matrix(), null)
                printed.close()
            } finally {
                printed.destroy()
            }
        }
        val own = looks.mapNotNull { (style, look) -> OwnFont.of(look, sample, printed)?.let { style to it } }.toMap()
        // Check before touching the document, so a missing letter never costs the user their text.
        val missing = needed.flatMap { (style, letters) -> letters.filter { chooser(style, letters, own[style])(it).glyph == 0 } }.distinct()
        if (missing.isNotEmpty()) throw UnsupportedGlyphException(missing.joinToString("") { String(Character.toChars(it)) })
        return Letters(needed, own)
    }

    /** @param kept the letter in front of the change when it is on the same line or paragraph */
    private fun rewrite(
        page: Int, remove: List<Glyph>, sample: List<Glyph>, kept: Glyph?, chars: List<StyledChar>, letters: Letters,
        layout: (Shapes) -> List<Placement>,
    ) {
        session.edit("Edit text") { pdf ->
            val before = if (kept?.isReal == true) kept.origin else glyphBefore(page, remove.firstOrNull() ?: sample.last())
            removeGlyphs(page, remove)
            if (chars.isNotEmpty()) {
                val pdfPage = session.pdfPage(page)
                val writer = ContentWriter(pdf, pdfPage.`object`)
                val toPdf = Affine.from(pdfPage.transform).inverted()
                val fonts = Shapes(letters.needed.mapValues { (style, needed) ->
                    val font = letters.own[style]?.takeIf { f -> writer.tryFont(f.font, letters = f.letters) != null }
                    val choose = chooser(style, needed, font)
                    val shapes = HashMap<Int, Shape>()
                    return@mapValues { c: Int ->
                        shapes.getOrPut(c) {
                            val (f, glyph) = choose(c)
                            if (glyph == 0 && c > 32) throw UnsupportedGlyphException(String(Character.toChars(c)))
                            val name = checkNotNull(writer.tryFont(f, called = names[f])) { "Bundled font could not be embedded" }
                            if (glyph != 0) writer.means(name, glyph, c)
                            Shape(f, name, glyph)
                        }
                    }
                })
                val placed = layout(fonts)
                val slot = findSlot(pdfPage, before?.let(toPdf::apply), placed.flatMap { it.corners }.map(toPdf::apply))
                val transform = if (slot == null) toPdf else toPdf.then(slot.first.ctm.inverted())
                placed.forEach { writer.text(it.font, it.glyphs, it.size, it.at, it.dir, transform, it.color) }
                if (slot == null) writer.commit() else writer.commitAt(slot.first, slot.second)
            }
            session.reloadPage(page)
        }
    }

    /** Start of the last letter that comes before [glyph] in the file, or null when it is the first. */
    private fun glyphBefore(page: Int, glyph: Glyph): PPoint? {
        var last: PPoint? = null
        for (g in blocks(page).flatMap { b -> b.flatMap { it.glyphs } }) {
            if (g.origin == glyph.origin) return last
            if (g.isReal) last = g.origin
        }
        return last
    }

    /** Where in the page's operators the new text goes; null when that is unclear or would cut off [corners]. */
    private fun findSlot(page: PDFPage, before: PPoint?, corners: List<PPoint>): Pair<ContentStream.Slot, ByteArray>? {
        val contents = page.`object`.get("Contents")
        if (!contents.isStream) return null
        val bytes = contents.readStream()
        val slot = ContentStream(bytes).slotAfter(before) ?: return null
        val clip = slot.clip?.inset(-1f) ?: return slot to bytes
        return if (corners.all(clip::contains)) slot to bytes else null
    }

    private val bundledFonts = HashMap<String, Font>()
    private val names = HashMap<Font, String>()

    private fun bundled(style: TextStyle): Font = session.fonts.fontPath(style.family, style.bold, style.italic).let { path ->
        bundledFonts.getOrPut(path) { Font(path).also { names[it] = File(path).nameWithoutExtension } }
    }

    private data class Choice(val font: Font, val glyph: Int)

    /**
     * Decides which font draws which of the [letters] of one look. Words keep to one font: the document's own
     * if it has them all, else a bundled one. Signs that ordinary fonts do not have are looked for on their own.
     */
    private fun chooser(style: TextStyle, letters: Set<Int>, own: OwnFont?): (Int) -> Choice {
        val bundled = bundled(style)
        // The integral of ordinary fonts is wider than its place and runs into what stands beside it.
        val (words, signs) = letters.partition { it != INTEGRAL && bundled.encodeCharacter(it) != 0 }
        val main = own?.takeIf { f -> words.all { f.glyph(it) != 0 } }
        return { c ->
            if (c in signs) {
                val glyph = own?.glyph(c) ?: 0
                if (glyph != 0) Choice(own!!.font, glyph) else bundled(style.copy(family = FontFamily.MATH)).let { Choice(it, it.encodeCharacter(c)) }
            } else {
                // Fonts of formulas often have no space.
                val glyph = main?.glyph(c) ?: 0
                if (glyph != 0) Choice(main!!.font, glyph) else Choice(bundled, bundled.encodeCharacter(c))
            }
        }
    }

    /** A font of the document that can draw more text. */
    private class OwnFont(val font: Font, private val printed: Map<Int, Int>, private val hasTable: Boolean) {
        val letters get() = printed.entries.associate { (c, glyph) -> glyph to c }

        fun glyph(c: Int) = printed[c] ?: if (hasTable) font.encodeCharacter(c) else 0

        companion object {
            /**
             * Null when the font cannot be used again. What it says is checked against the widths of letters
             * already on the page, because fonts cut down to a few letters sometimes carry a wrong table.
             */
            fun of(look: RunStyle, sample: List<Glyph>, printed: PrintedGlyphs): OwnFont? {
                if (look.style.fontName.isEmpty()) return null
                val font = look.font
                val known = sample.filter { it.c > 32 && it.font.name == font.name }
                if (known.isEmpty()) return null
                fun fits(g: Glyph, glyph: Int) = glyph != 0 && abs(font.advanceGlyph(glyph) * g.size - g.quad.ul.distanceTo(g.quad.ur)) < g.size * 0.05f
                val seen = printed.of(font.name.orEmpty()).takeIf { all -> known.all { g -> all[g.c]?.let { fits(g, it) } != false } }.orEmpty()
                val hasTable = known.all { fits(it, font.encodeCharacter(it.c)) }
                return if (hasTable || seen.isNotEmpty()) OwnFont(font, seen, hasTable) else null
            }
        }
    }

    private fun removeGlyphs(page: Int, glyphs: List<Glyph>) {
        // Spaces MuPDF made up from a gap have no glyph that could be removed.
        val quads = glyphs.filter { it.isReal }.map { g ->
            // A sliver through the middle of each letter: enough to hit it, too small to touch its neighbours.
            val ul = g.quad.ul
            val ll = g.quad.ll
            val along = g.quad.ur - ul
            val down = ll - ul
            fun at(u: Float, v: Float) = PPoint(ul.x + along.x * u + down.x * v, ul.y + along.y * u + down.y * v)
            PQuad(at(0.35f, 0.48f), at(0.65f, 0.48f), at(0.35f, 0.52f), at(0.65f, 0.52f))
        }
        if (quads.isEmpty()) return
        val pdfPage = session.pdfPage(page)
        val before = annotationObjects(pdfPage)
        val mark = pdfPage.createAnnotation(PDFAnnotation.TYPE_REDACT)
        mark.setQuadPoints(quads.map { it.toFitz() }.toTypedArray())
        mark.applyRedaction(false, PDFPage.REDACT_IMAGE_NONE, PDFPage.REDACT_LINE_ART_NONE, PDFPage.REDACT_TEXT_REMOVE)
        restoreAnnotations(pdfPage, before)
    }

    private fun annotationObjects(page: PDFPage): List<PDFObject> {
        val annots = page.`object`.get("Annots")
        return if (annots.isArray) List(annots.size()) { annots.get(it) } else emptyList()
    }

    /** Redaction also drops links and text boxes above the text. Editing a word must not do that. */
    private fun restoreAnnotations(page: PDFPage, before: List<PDFObject>) {
        val left = annotationObjects(page).map { it.toString() }.toHashSet()
        val lost = before.filter { it.toString() !in left }
        if (lost.isEmpty()) return
        if (!page.`object`.get("Annots").isArray) page.`object`.put("Annots", session.pdf!!.newArray())
        val annots = page.`object`.get("Annots")
        lost.forEach(annots::append)
    }

    private companion object {
        const val INTEGRAL = 0x222B
        const val SPACE = 0.25f
        val MONO_NAMES = listOf("courier", "mono", "consol", "menlo", "cmtt")
        val SANS_NAMES = listOf(
            "sans", "arial", "helvetica", "inter", "roboto", "calibri", "verdana", "tahoma", "trebuchet", "segoe", "lato",
            "montserrat", "poppins", "ubuntu", "raleway", "oswald", "futura", "gotham", "carlito", "myriad", "aptos", "cmss",
        )
        val SERIF_NAMES = listOf("times", "serif", "roman", "georgia", "garamond", "cambria", "cmr", "minion", "palatino", "book", "caladea", "math", "stix")
        /** How much smaller text may get to stay in its place. */
        val NOT_IN_WORD = Regex("[^\\p{L}\\p{N}-]+")
        /** With one of these in front, a hyphen at the end of a line most likely belongs to the word. */
        val COMPOUNDS = setOf("well", "self", "half", "high", "long", "short", "full", "hard", "open", "real", "low", "non", "cross", "two", "three", "four", "five")
        val SCALES = listOf(1f, 0.97f, 0.94f, 0.91f, 0.88f, 0.85f, 0.82f, 0.79f, 0.76f, 0.7f, 0.64f, 0.58f, 0.52f)
        /** FZ_STEXT_SYNTHETIC: not in the file, added by MuPDF. */
        const val SYNTHETIC = 4
        val LIST_ITEM = Regex("""^\s*([•◦‣▪■●○–—*-]|\(?(\d{1,3}|\p{L})[.)])\s""")
    }
}
