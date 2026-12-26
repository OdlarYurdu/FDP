package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredText
import com.artifex.mupdf.fitz.StructuredTextWalker
import az.odlaryurdu.fdp.engine.word.MathSigns
import java.io.File
import java.text.Normalizer
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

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
        /** The letter the page itself has here, or a number of ours for a glyph that stands for none. */
        val print: Int = c,
        /** The number of such a glyph in its font. */
        val number: Int = 0,
        /** The letter this accent belongs to. It follows that letter, wherever the page prints it. */
        val over: Glyph? = null,
        /** Where a sign without a letter really is; the height of its font says nothing about that. */
        val ink: PRect? = null,
        /** How many of the next letters belong to the same glyph. */
        val rest: Int = 0,
        val isHidden: Boolean = false,
        /** The line around the letter. */
        val edge: PrintedInk.Edge? = null,
    ) {
        val isMark get() = over != null
        val middle get() = (origin.x + quad.ur.x) / 2
        val rect = quad.bounds
        /** Whether this letter is part of the glyph of the one before it. */
        val isJoined get() = isReal && c > 32 && !isMark && !isMark(c) && quad.ul.distanceTo(quad.ur) < size * 0.001f
        /** The line drawn over this letter, as in roots and means. */
        var bar: Bar? = null
        /** How far the letter stands above the line it is in; negative for lowered ones. */
        var rise = 0f
        /** False for spaces MuPDF made up from a gap between words. */
        val isReal get() = flags and SYNTHETIC == 0
        val isFormula get() = TextFormula.isCode(c)
        /** For a formula, and for the gaps beside it, the letter whose look new letters take. */
        var beside: Glyph? = null
    }

    /**
     * A line drawn over the letters from [first] to [last]; it goes where they go.
     * @property rise from the line of writing to its lower edge
     */
    private class Bar(val rect: PRect, val first: Glyph, val last: Glyph, val rise: Float) {
        val before = rect.x0 - first.origin.x
        val after = rect.x1 - last.quad.ur.x
    }

    /** @property fraction the rule of the fraction that this is the upper or the lower half of */
    private class Line(val direction: PPoint, val vertical: Boolean, val glyphs: List<Glyph>, val fraction: PRect? = null) {
        val text = buildString { glyphs.forEach { appendCodePoint(it.c) } }
        val rect = glyphs.map { it.ink ?: it.rect }.reduce(PRect::union)
        val isHorizontal get() = !vertical && direction.x > 0.999f

        private val visible = glyphs.filter { it.c > 32 }
        val size = visible.groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key ?: 0f
        /** Where the letters stand that are neither raised nor lowered. */
        private val level = visible.filter { it.size == size }.groupingBy { height(it.origin) }.eachCount().let { all ->
            all.keys.maxByOrNull { h -> all.entries.sumOf { (other, count) -> if (abs(other - h) < size * 0.05f) count else 0 } }
        } ?: 0f
        val left = visible.firstOrNull()?.origin?.x ?: rect.x0
        val right = visible.lastOrNull { !it.isMark }?.quad?.ur?.x ?: rect.x1
        val baseline = if (visible.isEmpty()) rect.y1 else -level
        val firstWordWidth = visible.firstOrNull()?.let { first ->
            glyphs.dropWhile { it.c <= 32 }.takeWhile { it.c > 32 }.last().quad.ur.x - first.origin.x
        } ?: 0f
        /** The colour and weight shared by the whole line, or null when it is mixed. */
        val uniformLook = visible.map { it.color to it.font.isBold }.distinct().singleOrNull()
        /** The signs of fonts like Wingdings, and the round one of Symbol, are codes that mean nothing by themselves. */
        val startsListItem = LIST_ITEM.containsMatchIn(text) || visible.firstOrNull()?.let { g -> g.c == 0xF0B7 || g.c in 0xF020..0xF0FF && SIGN_FONTS.any { it in g.font.name.orEmpty() } } == true
        val isListSign = LIST_SIGN.matches(text) || text.trim() == "o" && "Courier" in visible[0].font.name.orEmpty()

        init {
            for ((i, g) in glyphs.withIndex()) if (g.isFormula || g.font.name == TextFormula.NAME) {
                fun isLetter(o: Glyph) = o.c > 32 && !o.isFormula && !o.isMark
                g.beside = glyphs.take(i).lastOrNull(::isLetter) ?: glyphs.drop(i).firstOrNull(::isLetter)
            }
            glyphs.forEach { g -> g.rise = (height(g.origin) - level).takeIf { it != 0f && abs(it) > size * 0.02f } ?: 0f }
        }

        private fun height(p: PPoint) = p.x * direction.y - p.y * direction.x
    }

    private enum class Align { LEFT, CENTER, RIGHT, JUSTIFY }

    private class Row(val chars: List<StyledChar>, val width: Float, val endsParagraph: Boolean)

    /** Something in its final place on the page. */
    private sealed interface Drawn { val corners: List<PPoint> }

    private class Stripe(override val corners: List<PPoint>, val color: Int) : Drawn

    private class Placement(
        val shape: Shape, val glyphs: IntArray, val gaps: FloatArray, val size: Float, val at: PPoint, val dir: PPoint, val color: Int, val width: Float,
        val edge: Pair<Float, Int?>? = null,
    ) : Drawn {
        /** Corners of the area the run covers: from the descenders to the capitals. */
        override val corners get() = listOf(at, PPoint(at.x + dir.x * width, at.y + dir.y * width)).flatMap { p ->
            listOf(-0.7f, 0.2f).map { PPoint(p.x - dir.y * size * it, p.y + dir.x * size * it) }
        }
    }

    /** @property edge the width of a line around the letters for each point of their size, and its colour if that is another one */
    private data class RunStyle(val font: Font, val style: TextStyle, val edge: Pair<Float, Int?>? = null)

    /**
     * A letter to draw, with the look and the height it takes from the text it replaces.
     * @property from the letter of the old text that this one is, when it was not changed
     */
    private class StyledChar(val c: Int, val look: RunStyle, val rise: Float, val from: Glyph? = null, private val sign: Int? = null) {
        /** Accents of the page are signs of their own; of new ones only the font knows whether they join letters. */
        val print get() = if (rest.isNotEmpty()) from!!.print else from?.print?.takeIf { from.rest == 0 } ?: sign ?: SPACING[c] ?: c
        /** The letters after this one that its glyph stands for too, while they are together. */
        var rest = emptyList<StyledChar>()
        /** Whether the glyph of an earlier letter shows this one. */
        var isShown = false
        /** Without its glyph every letter is drawn on its own. */
        fun part() { rest.forEach { it.isShown = false }; rest = emptyList() }
        val isMark = isMark(c)
        /** The letter an accent stands over. */
        var under: StyledChar? = null
        /** Room between this letter and the next one that its width does not tell of. */
        var extra = 0f
        /** Width of a space that is to stay as it is. */
        var step = Float.NaN
    }

    /** A glyph to draw a letter with; number 0 when the font has none. [code] is what stands for it in the page. */
    private class Shape(val font: Font, val resource: String, val glyph: Int, val code: Int = glyph, val narrow: Boolean = false, private val formula: TextFormula? = null) {
        val advance get() = formula?.width ?: font.advanceGlyph(glyph)
    }

    private class Shapes(private val of: Map<StyledChar, Shape>) {
        operator fun get(ch: StyledChar) = of.getValue(ch)
    }

    /** Everything that can be edited on a page: its lines of text. */
    fun lines(page: Int): List<EditableText> = lines(page, latexOf(page))

    private fun latexOf(page: Int): Map<Int, String> =
        if (blocks(page).none { b -> b.any { l -> l.glyphs.any { it.isFormula } } }) emptyMap() else TextFormula.on(session.pdfPage(page).`object`).mapValues { it.value.latex }

    /** The letter for the next formula that is written into the text of [page]. */
    fun nextFormula(page: Int): Int = (TextFormula.on(session.pdfPage(page).`object`).keys.maxOrNull() ?: (TextFormula.FIRST - 1)) + 1

    private fun lines(page: Int, formulas: Map<Int, String>): List<EditableText> = paragraphs(page).flatMapIndexed { b, block ->
        block.mapIndexedNotNull { l, line ->
            // Nobody can see what a scan was read as, so there is nothing to change.
            if (line.vertical || line.text.isBlank() || line.glyphs.all { it.isHidden || it.c <= 32 }) return@mapIndexedNotNull null
            EditableText(page, b, l, line.text, line.rect, dominant(line.glyphs).style, block.size > 1, formulas)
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

    /** The place in the text of [target] that is nearest to [at], for the caret. */
    fun offsetAt(target: EditableText, at: PPoint): Int {
        val block = paragraphs(target.page)[target.block]
        val glyphs = if (target.line < 0) join(target.page, block).glyphs else block[target.line].glyphs
        val nearest = glyphs.indices.filter { glyphs[it].c > 32 }.minByOrNull { i -> glyphs[i].rect.let { hypot(maxOf(it.x0 - at.x, at.x - it.x1, 0f), maxOf(it.y0 - at.y, at.y - it.y1, 0f)) } } ?: return target.text.length
        val isBehind = glyphs[nearest].let { (at.x - it.quad.ul.x) * (it.quad.ur.x - it.quad.ul.x) + (at.y - it.quad.ul.y) * (it.quad.ur.y - it.quad.ul.y) > it.quad.ul.distanceTo(it.quad.ur).let { w -> w * w / 2 } }
        return glyphs.take(if (isBehind) nearest + 1 else nearest).sumOf { Character.charCount(it.c) }.coerceAtMost(target.text.length)
    }

    /** Where the text that [replace] has changed last stands now, with the lines that stayed as they were; null when nothing is left of it. */
    var written: PRect? = null
        private set
    /** The letters of the text that is being replaced. */
    private var target = emptyList<Glyph>()

    /**
     * Replaces the text of [target] with [newText]; empty text just removes it.
     * @throws UnsupportedGlyphException when no available font has a needed letter
     * @throws NoRoomException when the text would end up outside the page or on top of something else
     */
    fun replace(target: EditableText, newText: String, override: StyleOverride = StyleOverride(), added: Map<Int, Formula> = emptyMap()) {
        val block = paragraphs(target.page)[target.block]
        this.target = (if (target.line < 0) block else listOf(block[target.line])).flatMap { it.glyphs }.filter { it.c > 32 }
        written = this.target.map { it.rect }.reduceOrNull(PRect::union)
        val new = added.filterKeys(TextFormula::isCode).mapValues { (code, f) -> TextFormula.of(code, f) }
        formulas = TextFormula.on(session.pdfPage(target.page).`object`) + new
        room = if (new.isEmpty()) null else roomFor(target.page, block)
        try {
            // A letter for a formula that is not there would be an empty box.
            val text = if (newText.none(Char::isSurrogate)) newText else buildString { newText.codePoints().forEach { if (!TextFormula.isCode(it) || it in formulas) appendCodePoint(it) } }
            if (target.line < 0) replaceParagraph(target.page, block, text.trimEnd(), override)
            else replaceLine(target.page, block, target.line, text.replace('\n', ' ').trimEnd(), override)
        } finally {
            formulas = emptyMap()
            this.target = emptyList()
            room = null
            spreads = 0f
        }
    }

    /**
     * Puts [new] in the place of every one of [hits], which are places on [page] where [query] was found.
     * @return how many could be replaced. The others are left as they were: there is no room, no font has the letters, or
     * the words are not text of the page itself, like those of a stamp.
     */
    fun replaceFound(page: Int, hits: List<List<PQuad>>, query: String, new: String): Int {
        /** Where a hit begins and ends in the text of its paragraph. */
        class Found(val block: Int, val range: IntRange)
        fun find(hit: List<PQuad>, blocks: List<List<Line>>): Found? {
            val areas = hit.map { it.bounds }
            fun isIn(g: Glyph) = g.c > 32 && g.rect.let { r -> PPoint(r.centerX, r.centerY) }.let { p -> areas.any { it.contains(p) } }
            val b = blocks.indices.maxByOrNull { i -> blocks[i].sumOf { l -> l.glyphs.count(::isIn) } } ?: return null
            val glyphs = join(page, blocks[b]).glyphs
            val first = glyphs.indexOfFirst(::isIn)
            if (first < 0) return null
            val range = first..glyphs.indexOfLast(::isIn)
            // What stands there has to be what was looked for: letters and digits tell that well enough.
            fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKD).filter(Char::isLetterOrDigit).lowercase().replace('ı', 'i')
            val text = glyphs.subList(range.first, range.last + 1).joinToString("") { String(Character.toChars(it.c)) }
            return Found(b, range).takeIf { plain(text) == plain(query) && text.trim().length >= query.trim().length / 2 }
        }
        var done = 0
        val left = hits.toMutableList()
        while (true) {
            // A change can part or join what is below it, so the rest is looked for anew every time.
            val blocks = paragraphs(page)
            val all = left.mapNotNull { hit -> find(hit, blocks)?.let { hit to it } }
            // From the lowest one up: what a longer text moves is below it.
            val block = all.map { it.second.block }.maxByOrNull { b -> blocks[b].maxOf { it.rect.y1 } } ?: break
            val (hit, found) = all.filter { it.second.block == block }.sortedByDescending { it.second.range.first }.unzip()
            left -= hit.toSet()
            val line = lines(page).firstOrNull { it.block == block } ?: continue
            val glyphs = join(page, blocks[block]).glyphs.map { String(Character.toChars(it.c)) }.toMutableList()
            for (f in found) {
                glyphs.subList(f.range.first, f.range.last + 1).clear()
                glyphs.add(f.range.first, new)
            }
            try {
                replace(line.copy(line = -1), glyphs.joinToString(""))
                done += found.size
            } catch (_: NoRoomException) {
            } catch (_: UnsupportedGlyphException) {
            }
        }
        return done
    }

    /** The formulas that the text being written may have, and how far a new one may go above and below its line. */
    private var formulas = emptyMap<Int, TextFormula>()
    private var room: Pair<Float, Float>? = null
    /** The size of new formulas when the lines make room for them; 0 when they do not. */
    private var spreads = 0f

    private fun roomFor(page: Int, block: List<Line>): Pair<Float, Float> {
        val size = dominant(block.flatMap { it.glyphs }).style.size
        val left = block.minOf { it.left }
        val right = columnOf(page, block).right
        // What goes on behind the line stands beside it, not above or below.
        val beside = if (block.size == 1) followers(page, block[0]).lines.map { it.rect } else emptyList()
        val near = others(page, block).filter { it.x0 < right && it.x1 > left && it !in beside }
        val bounds = session.pageSize(page)
        val first = block.minOf { it.baseline }
        val last = block.maxOf { it.baseline }
        var up = first - maxOf(bounds.y0, near.filter { it.y1 < first - size * 0.3f }.maxOfOrNull { it.y1 } ?: bounds.y0)
        var down = minOf(bounds.y1, near.filter { it.y0 > last - size * 0.3f }.minOfOrNull { it.y0 } ?: bounds.y1) - last
        block.map { it.baseline }.zipWithNext { a, b -> b - a }.minOrNull()?.let { step ->
            up = minOf(up, step - size * 0.22f)
            down = minOf(down, step - size * 0.72f)
        }
        return maxOf(up, size) to maxOf(down, size * 0.25f)
    }

    /** How much smaller than its text a new formula has to be, so that it stays clear of the lines around it. */
    private fun shareOf(formula: TextFormula, size: Float): Float {
        if (spreads > 0) return spreads
        val (up, down) = room ?: return 1f
        return minOf(up / (formula.ascent * size).coerceAtLeast(0.01f), down / (formula.descent * size).coerceAtLeast(0.01f)).coerceIn(0.5f, 1f)
    }

    /** @param entire write the letters at the start again, too */
    private fun replaceLine(page: Int, block: List<Line>, index: Int, newText: String, override: StyleOverride, entire: Boolean = false) {
        val line = block[index]
        if (line.isHorizontal && block.size == 1 && !followers(page, line).isEmpty) return replaceParagraph(page, block, newText, override)
        if (line.isHorizontal && isCrossed(page, block, index) && !followers(page, line).isEmpty) return squeeze(page, block, mapOf(index to newText), override)
        // Bigger letters need the lines below to make room.
        if (line.isHorizontal && (override.size ?: 0f) > line.size * 1.02f) return replaceParagraph(page, listOf(line), newText, override, whole = block)
        if (line.isHorizontal && block.size == 1 && columnOf(page, block).let { it.align == Align.RIGHT || it.isCell }) return replaceParagraph(page, block, newText, override)
        val old = line.glyphs.dropLastWhile { it.c <= 32 }
        val new = composed(newText, old)
        // Untouched letters at the start stay exactly as they are in the file.
        val prefix = if (override.isEmpty && !entire) commonPrefix(old, new) else 0
        if (override.isEmpty && prefix == old.size && prefix == new.size) return
        val justifies = index < block.lastIndex && alignment(block) == Align.JUSTIFY
        val chars = restyle(old, new, override, line.direction, spaces = true).drop(prefix)
        val start = if (prefix < old.size) onLine(old[prefix], line.direction) else endOf(old.last { !it.isMark }, line.direction)
        val letters = lettersFor(page, chars, old)
        val place by lazy { Room(page, listOf(line)).reflow }
        /** How far to the right there is nothing else, up to [right]. */
        fun freeTo(right: Float) = place.rightLimit(roomRightOf(line, others(page, block), right))
        // A line on its own can wrap or shrink when it grows into something else.
        if (block.size == 1 && line.isHorizontal && override.size == null) {
            val end = start.x + chars.sumOf { advance(it, letters.measures).toDouble() }.toFloat()
            if (end > line.right + line.size * 0.1f && end > freeTo(columnOf(page, block).right) + line.size * 0.1f) {
                return replaceParagraph(page, block, newText, override)
            }
        }
        val spaces = chars.count { it.c == 32 }
        // In a justified paragraph the line keeps ending at the margin.
        val justified = spaces > 0 && justifies
        fun gap(fonts: Shapes): Float? {
            if (!justified) return null
            val gap = (line.right - start.x - chars.sumOf { advance(it, fonts).toDouble() }.toFloat()) / spaces
            val space = gap + chars.filter { it.c == 32 }.sumOf { advance(it, fonts).toDouble() }.toFloat() / spaces
            return gap.takeIf { space > line.size * 0.17f && space < line.size * 1.25f }
        }
        /** How much of the line there is room for: 1 when all of it fits. */
        fun share(fonts: Shapes): Float {
            if (gap(fonts) != null) return 1f
            val width = chars.sumOf { advance(it, fonts).toDouble() }.toFloat()
            val size = session.pageSize(page)
            if (!line.isHorizontal) {
                // Turned text can go on to the edge of the page, but not beyond, or nobody could read or touch it.
                fun toEdge(at: Float, step: Float, low: Float, high: Float) = if (step > 0.01f) (high - at) / step else if (step < -0.01f) (low - at) / step else Float.MAX_VALUE
                val edge = minOf(toEdge(start.x, line.direction.x, size.x0, size.x1), toEdge(start.y, line.direction.y, size.y0, size.y1)) - line.size * 0.3f
                val along = minOf(edge, roomAlong(page, line, start) - line.size * 0.3f)
                val share = if (along >= width || edge <= 0f) 1f else along / width
                if (share < SCALES.last()) throw NoRoomException()
                return share
            }
            val column = columnOf(page, block)
            val margin = size.x1 - (blocks(page).flatten().filter { it.isHorizontal && it.text.isNotBlank() }.minOf { it.left } - size.x0)
            val right = when {
                start.x + width <= line.right -> return 1f
                column.align == Align.JUSTIFY -> freeTo(column.right) + line.size * 0.1f
                // Lines of different lengths do not show where the text ends. The margins of a page are mostly alike.
                else -> freeTo(maxOf(column.right, margin)) + line.size * 0.1f
            }
            return ((right - start.x) / width).coerceIn(0.1f, 1f)
        }
        if (!line.isHorizontal && prefix > 0 && share(letters.measures) < 1f) return replaceLine(page, block, index, newText, override, entire = true)
        // A line that looks different from the rest cannot flow into the lines below, but it can become two.
        if (line.isHorizontal && !override.isEmpty && share(letters.measures) < 0.97f) return replaceParagraph(page, listOf(line), newText, override, whole = block)
        if (block.size > 1 && override.isEmpty && share(letters.measures) < 1f) {
            if (isCrossed(page, block, index)) return aroundFormulas(page, block, mapOf(index to newText), override)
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
                joined.glyphs[next - 1].c <= 32 -> words += String(Character.toChars(joined.glyphs[next - 1].c))
                // The hyphen of a word like "well-known", which is still there or was taken out.
                !joined.splits(index + 1) -> if (!words.endsWith('-')) words += " "
                words.endsWith('-') -> words = words.dropLast(1)
                else -> words += " "
            }
            text.append(words)
            if (next != null) joined.glyphs.drop(next).forEach { text.appendCodePoint(it.c) }
            return replaceParagraph(page, block, text.toString(), override)
        }
        rewrite(page, line.glyphs.drop(prefix), old, old.take(prefix).lastOrNull { !it.isMark }, chars, letters) { fonts ->
            place(fonts, chars, start, line.direction, gap(fonts) ?: 0f, share(fonts))
        }
    }

    /**
     * Whether something that is not part of the text stands in its lines from [from] on, like a fraction or a root. Such
     * lines cannot be filled again, because that would stay where it is.
     */
    private fun isCrossed(page: Int, block: List<Line>, from: Int): Boolean {
        val others = others(page, block)
        val left = block.minOf { it.left }
        val right = block.maxOf { it.right }
        return block.drop(from).any { line ->
            val margin = line.rect.height * 0.25f
            others.any { it.x0 < right && it.x1 > left && it.y0 < line.rect.y1 - margin && it.y1 > line.rect.y0 + margin }
        }
    }

    /** The new text of every line that changes, when all lines keep their words. */
    private fun byLines(block: List<Line>, joined: Joined, new: IntArray, all: Boolean): Map<Int, String> {
        val same = matches(joined.glyphs, new)
        val texts = List(block.size) { StringBuilder() }
        var line = 0
        for ((i, c) in new.withIndex()) {
            if (same[i] >= 0) while (line < block.lastIndex && joined.starts[line + 1] <= same[i]) line++
            texts[line].appendCodePoint(if (c == '\n'.code) 32 else c)
        }
        return texts.withIndex().mapNotNull { (i, text) ->
            val old = joined.glyphs.subList(joined.starts[i], joined.starts.getOrElse(i + 1) { joined.glyphs.size }).joinToString("") { String(Character.toChars(it.c)) }
            if (!all && old.trim() == text.trim().toString()) return@mapNotNull null
            val indent = block[i].text.takeWhile { it <= ' ' }
            i to indent + text.trim() + if (joined.splits(i + 1) && text.isNotBlank() && !text.endsWith('-')) "-" else ""
        }.toMap()
    }

    /** What goes on right behind a line, like the integral or the fraction after an equals sign. */
    private class Followers(val lines: List<Line>, val rules: List<PRect>, val right: Float, val gap: Float) {
        val isEmpty get() = lines.isEmpty()
    }

    private fun followers(page: Int, line: Line): Followers {
        val margin = line.rect.height * 0.25f
        val top = line.rect.y0 + margin
        val bottom = line.rect.y1 - margin
        fun PRect.isBeside(more: Float) = x0 > line.right - line.size * 0.3f && y0 < bottom + more && y1 > top - more
        val lines = blocks(page).flatten().filter { it.isHorizontal && it !== line && it.text.isNotBlank() }
        val rules = lines.mapNotNull { it.fraction }.distinct().filter { it.isBeside(0f) }
        // This line may have been made smaller than the rest to fit in.
        val size = lines.filter { it.fraction == null && it.rect.isBeside(0f) }.maxOfOrNull { it.size }?.coerceIn(line.size, line.size * 2.5f) ?: line.size
        val all = lines.filter { l -> if (l.fraction != null) l.fraction in rules else l.rect.isBeside(if (l.size < size * 0.85f) size * 0.5f else 0f) }
        val found = LinkedHashSet<Line>()
        val bars = LinkedHashSet<PRect>()
        var right = line.right
        // The space behind a letter belongs to what comes next only when it is not wider than one of a formula.
        for (l in all.sortedBy { it.fraction?.x0 ?: it.left }) {
            if ((l.fraction?.x0 ?: l.left).let { it - right > size || isParted(line, right, it) }) break
            found += l
            l.fraction?.let { bars += it }
            right = maxOf(right, l.right, l.fraction?.x1 ?: 0f)
        }
        return Followers(all.filter { it in found }, bars.toList(), right, (found.minOfOrNull { it.fraction?.x0 ?: it.left } ?: line.right) - line.right)
    }

    /**
     * Changes lines without moving words between them. What follows a line on the same height makes room for it; when
     * there is none left, the line gets a little narrower.
     */
    private fun squeeze(page: Int, block: List<Line>, texts: Map<Int, String>, override: StyleOverride, least: Float = SCALES.last()) {
        class Part(val line: Line, val old: List<Glyph>, val prefix: Int, val chars: List<StyledChar>) {
            val start = if (prefix < old.size) onLine(old[prefix], line.direction) else endOf(old.last { !it.isMark }, line.direction)
            val spaces = chars.dropLastWhile { it.c == 32 }.count { it.c == 32 }
            var followers = Followers(emptyList(), emptyList(), line.right, 0f)
            var moved = emptyList<Pair<Line, List<StyledChar>>>()
            var limit = 0f

            /** Room to add to every space, the size of the text, and how far the rest of the line moves. */
            fun fit(fonts: Shapes): Triple<Float, Float, Float> {
                val width = chars.dropLastWhile { it.c == 32 }.sumOf { advance(it, fonts).toDouble() }.toFloat()
                val change = start.x + width - line.right
                val room = limit - followers.right
                // What stands further away than a word, like the next cell of a table, does not move up.
                if (change < 0 && (followers.gap > line.size * 0.5f || prefix == 0 && chars.all { it.c == 32 })) return Triple(0f, 1f, 0f)
                if (moved.isNotEmpty() && change <= maxOf(0f, room)) return Triple(0f, 1f, change)
                val most = line.right + maxOf(0f, if (moved.isNotEmpty() || followers.isEmpty) room else 0f)
                val excess = start.x + width - most
                val shift = if (moved.isNotEmpty()) most - line.right else 0f
                if (excess <= line.size * 0.05f) return Triple(0f, 1f, shift)
                if (spaces > 0 && excess / spaces < line.size * 0.08f) return Triple(-excess / spaces, 1f, shift)
                return Triple(0f, (most - start.x).coerceAtLeast(0f) / width, shift)
            }
        }
        fun part(line: Line, text: String, whole: Boolean): Part {
            val old = line.glyphs.dropLastWhile { it.c <= 32 }
            val new = composed(text.replace('\n', ' ').trimEnd(), old)
            val prefix = if (whole || !override.isEmpty) 0 else commonPrefix(old, new)
            return Part(line, old, prefix, restyle(old, new, override, line.direction, spaces = true).drop(prefix))
        }
        val others = others(page, block)
        val written = blocks(page).flatten().filter { it.isHorizontal && it.text.isNotBlank() }
        val size = session.pageSize(page)
        // The margins of a page are mostly alike.
        val column = maxOf(columnOf(page, block).right, if (block.size == 1) size.x1 - (written.minOf { it.left } - size.x0) else 0f)
        fun complete(part: Part) {
            val line = part.line
            part.followers = followers(page, line)
            val beyond = others.filter { it.x0 > part.followers.right && it.y0 < line.baseline && it.y1 > line.baseline - line.size * 0.5f }.minOfOrNull { it.x0 }
            part.limit = maxOf(part.followers.right, minOf(column, beyond?.minus(line.size) ?: column))
            val moved = part.followers.lines.map { l -> l to l.glyphs.dropLastWhile { it.c <= 32 }.let { old -> restyle(old, IntArray(old.size) { old[it].c }, StyleOverride(), l.direction, spaces = true) } }
            // Only what can be printed again just as it is may move.
            val same = moved.all { (l, chars) -> lettersFor(page, chars, l.glyphs, check = false).choices.all { (ch, choice) -> ch.c <= 32 || choice.glyph != 0 && choice.font !in fileNames } }
            if (same) part.moved = moved
        }
        val parts = texts.map { (i, text) ->
            val short = part(block[i], text, whole = false).also(::complete)
            if (short.fit(lettersFor(page, short.chars, short.old).measures).second == 1f) short else part(block[i], text, whole = true).also(::complete)
        }.filter { it.prefix < it.old.size || it.chars.isNotEmpty() }
        if (parts.isEmpty()) return
        val letters = lettersFor(page, parts.flatMap { it.chars }, parts.flatMap { it.old })
        val fits = parts.associateWith { it.fit(letters.measures) }
        if (fits.values.any { it.second < least }) throw NoRoomException()
        val moving = parts.filter { it.moved.isNotEmpty() && abs(fits.getValue(it).third) > 0.02f }
        val chars = parts.flatMap { it.chars } + moving.flatMap { part -> part.moved.flatMap { it.second } }
        val sample = parts.flatMap { it.old } + moving.flatMap { part -> part.moved.flatMap { it.first.glyphs } }
        val first = parts.first()
        val remove = parts.flatMap { it.line.glyphs.drop(it.prefix) } + moving.flatMap { part -> part.moved.flatMap { it.first.glyphs } }
        rewrite(page, remove, sample, first.old.take(first.prefix).lastOrNull { !it.isMark }, chars, lettersFor(page, chars, sample), moving.flatMap { it.followers.rules }) { fonts ->
            parts.flatMap { part ->
                val (gap, scale, shift) = part.fit(fonts)
                val own = place(fonts, part.chars, part.start, part.line.direction, gap, scale)
                if (part !in moving) own else own + part.moved.flatMap { (line, chars) ->
                    val from = onLine(line.glyphs.first(), line.direction)
                    place(fonts, chars, PPoint(from.x + shift, from.y), line.direction)
                } + part.followers.rules.map { r -> Stripe(listOf(PPoint(r.x0 + shift, r.y1), PPoint(r.x1 + shift, r.y1), PPoint(r.x1 + shift, r.y0), PPoint(r.x0 + shift, r.y0)), part.old[0].color) }
            }
        }
    }

    /**
     * Changes lines of a paragraph with fractions or roots in it, which words cannot flow around. When there is no room
     * left in a line, the lines before the next formula get one more, and that formula moves down with the rest.
     */
    private fun aroundFormulas(page: Int, block: List<Line>, texts: Map<Int, String>, override: StyleOverride) {
        val index = texts.keys.singleOrNull() ?: return squeeze(page, block, texts, override)
        try { return squeeze(page, block, texts, override, READABLE) } catch (_: NoRoomException) { }
        val end = (index + 1..block.lastIndex).firstOrNull { isCrossed(page, block.subList(0, it + 1), it) } ?: block.size
        val part = block.subList(index, if (isCrossed(page, block.subList(0, index + 1), index)) index + 1 else end)
        val joined = join(page, part)
        val text = StringBuilder(texts.getValue(index).trim())
        if (part.size > 1) {
            if (joined.splits(1)) text.setLength(text.length - if (text.endsWith('-')) 1 else 0) else if (joined.glyphs[joined.starts[1] - 1].c <= 32) text.append(' ')
            joined.glyphs.drop(joined.starts[1]).forEach { text.appendCodePoint(it.c) }
        }
        try { replaceParagraph(page, part, text.toString(), override, whole = block) } catch (_: NoRoomException) { squeeze(page, block, texts, override) }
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

    /** How far [line], which does not run from left to right, can go from [start] on before it meets something. */
    private fun roomAlong(page: Int, line: Line, start: PPoint): Float {
        val dir = line.direction
        fun along(p: PPoint) = (p.x - start.x) * dir.x + (p.y - start.y) * dir.y
        fun above(p: PPoint) = (p.x - start.x) * dir.y - (p.y - start.y) * dir.x
        val end = along(endOf(line.glyphs.last { it.c > 32 && !it.isMark }, dir)) - line.size * 0.1f
        val letters = blocks(page).flatten().filter { it !== line }.flatMap { l -> l.glyphs.filter { it.c > 32 } }.map { g -> listOf(g.quad.ul, g.quad.ur, g.quad.ll, g.quad.lr) }
        val drawn = PageContent(session.pdfPage(page)).pieces { true }.filter { it.kind != PageContent.Kind.TEXT }.map { p -> p.box.let { listOf(PPoint(it.x0, it.y0), PPoint(it.x1, it.y0), PPoint(it.x0, it.y1), PPoint(it.x1, it.y1)) } }
        return (letters + drawn).filter { all -> all.minOf(::above) < line.size * 0.6f && all.maxOf(::above) > 0f }.map { it.minOf(::along) }.filter { it >= end }.minOrNull() ?: Float.MAX_VALUE
    }

    /** @param entire lay out all lines again, also those above the change */
    private fun replaceParagraph(page: Int, block: List<Line>, newText: String, override: StyleOverride, entire: Boolean = false, whole: List<Line> = block) {
        if (!block[0].isHorizontal) return replaceLine(page, block, 0, newText.replace('\n', ' '), override)
        if (block.size == 1 && '\n' !in newText && !followers(page, block[0]).isEmpty) {
            // When it cannot get longer beside what follows, it gets more lines.
            try { return squeeze(page, block, mapOf(0 to newText), override) } catch (_: NoRoomException) { }
        }
        val joined = join(page, block)
        val old = joined.glyphs
        val new = composed(newText, old)
        val prefix = commonPrefix(old, new)
        if (override.isEmpty && prefix == old.size && prefix == new.size) return
        // Lines above the change stay as they are. A change in the first word of a line can move that
        // word up, so then the line above is laid out again too.
        val from = if (entire || !override.isEmpty) 0 else joined.starts.indexOfLast { start ->
            start == 0 || start <= prefix && (start until minOf(prefix, old.size)).any { old[it].c <= 32 }
        }
        if (block.size > 1 && isCrossed(page, block, from)) return aroundFormulas(page, block, byLines(block, joined, new, all = !override.isEmpty), override)
        val lines = block.drop(from)
        val area = columnOf(page, whole)
        fun styled() = restyle(old, new, override, PPoint(1f, 0f), spaces = false, tabs = area.align != Align.JUSTIFY).drop(joined.starts[from])
        // Lines move apart for a tall formula. Where they cannot, the formula gets smaller.
        spreads = if (new.any(TextFormula::isCode)) 1f else 0f
        var chars = styled()
        val room = Room(page, block)
        val align = area.align
        val bodyLeft = area.left
        val firstLeft = if (from == 0 && align != Align.CENTER && align != Align.RIGHT) block.first().left else bodyLeft
        val right = room.reflow.rightLimit(area.right, area.isCell)
        val oldSize = dominant(old).style.size
        val steps = block.map { it.baseline }.zipWithNext { a, b -> b - a }.sorted()
        // Lines around a formula may stand further apart than the others.
        val step = steps.getOrNull(if (block.any { l -> l.glyphs.any { it.isFormula } }) 0 else steps.size / 2) ?: usualStep(page, oldSize)
        val newSize = override.size ?: oldSize
        // Lines that stand far apart already have room for bigger letters.
        val leading = if (newSize > oldSize && step > oldSize * 1.4f) maxOf(step, newSize * 1.25f) else step * (newSize / oldSize)
        val kept = block.take(from).flatMap { it.glyphs }.lastOrNull { it.isReal && !it.isMark }
        val others = others(page, block)
        val rights = lines.map { room.reflow.rightLimit(it.right, it.baseline, roomRightOf(it, others, right)) }
        /** Whether the page may get longer. */
        var stretches = false
        fun leftOf(row: Int) = if (row == 0) firstLeft else bodyLeft
        // One line on its own can be the cell of a table, which ends where the next one begins.
        fun rightOf(row: Int) = rights.getOrElse(row) { if (block.size == 1) rights[0] else right }
        // Bigger letters need more room above them, too.
        val start = lines[0].baseline + if (newSize <= oldSize) 0f else (newSize * 0.8f - (lines[0].baseline - (others.filter { it.y1 < lines[0].baseline && it.x0 < right && it.x1 > bodyLeft }.maxOfOrNull { it.y1 } ?: session.pageSize(page).y0))).coerceIn(0f, newSize - oldSize)
        fun regular(row: Int) = if (override.size != null) start + row * leading else if (row < lines.size) lines[row].baseline else lines.last().baseline + (row - lines.lastIndex) * leading
        fun rows(fonts: Shapes, scale: Float) = wrap(chars, fonts, scale) { rightOf(it) - leftOf(it) }
        fun tallest(row: Row, of: (TextFormula) -> Float) = row.chars.maxOfOrNull { ch -> formulas[ch.c]?.let { of(it) * ch.look.style.size } ?: 0f } ?: 0f
        fun baselines(rows: List<Row>): List<Float> {
            if (spreads == 0f) return rows.indices.map(::regular)
            val above = if (from > 0) block[from - 1].baseline + oldSize * 0.3f else others.filter { it.y1 < lines[0].baseline - oldSize * 0.3f && it.x0 < right && it.x1 > bodyLeft }.maxOfOrNull { it.y1 } ?: 0f
            val result = ArrayList<Float>()
            for ((i, row) in rows.withIndex()) {
                val up = tallest(row, TextFormula::ascent)
                result += if (i == 0) maxOf(lines[0].baseline, if (up == 0f) 0f else above + up)
                else result.last() + maxOf(leading, if (up == 0f) 0f else up + oldSize * 0.3f, tallest(rows[i - 1], TextFormula::descent).let { if (it == 0f) 0f else it + maxOf(up, oldSize * 0.8f) })
            }
            return result
        }
        fun makesRoom(rows: List<Row>): Boolean {
            val all = baselines(rows)
            val bottom = rows.indices.maxOfOrNull { i -> all[i] + maxOf(newSize * 0.22f, if (spreads > 0) tallest(rows[i], TextFormula::descent) else 0f) } ?: return true
            return room.reaches(bottom, rows.indices.minOf { leftOf(it) }, rows.indices.maxOf { leftOf(it) + rows[it].width }, stretches)
        }
        /** Whether no word is too long for its row, and the rows that were not there before stay clear of everything else. */
        fun fits(rows: List<Row>) = rows.withIndex().all { (i, row) ->
            row.chars.any { it.c == 32 } || row.width <= (rightOf(i) - leftOf(i)) * 1.05f + 0.5f
        } && makesRoom(rows)
        /**
         * What stands below moves down. Where the page is full, the text gets a little smaller instead, like in a full
         * text box. When that is not enough the page gets longer.
         */
        fun scaleFor(fonts: Shapes): Float? {
            stretches = false
            SCALES.firstOrNull { it >= READABLE && fits(rows(fonts, it)) }?.let { return it }
            stretches = true
            if (fits(rows(fonts, 1f))) return 1f
            stretches = false
            return SCALES.firstOrNull { it < READABLE && fits(rows(fonts, it)) }
        }
        var letters = lettersFor(page, chars, old)
        while (spreads > 0 && !fits(rows(letters.measures, 1f))) {
            spreads = if (spreads > 0.75f && new.any { it in formulas && formulas.getValue(it).reference == null }) spreads - 0.15f else 0f
            chars = styled()
            letters = lettersFor(page, chars, old)
        }
        val measured = scaleFor(letters.measures)
        // Then all of its lines do, or it would look patched.
        if (from > 0 && measured != 1f) return replaceParagraph(page, block, newText, override, entire = true, whole = whole)
        // Nothing has been touched yet, so the text can still be made shorter.
        if (measured == null) throw NoRoomException()
        rewrite(page, lines.flatMap { it.glyphs }, old, kept, chars, letters, room = room) { fonts ->
            val scale = scaleFor(fonts) ?: throw NoRoomException()
            val rows = rows(fonts, scale)
            if (!makesRoom(rows)) throw NoRoomException()
            val levels = baselines(rows)
            rows.flatMapIndexed { i, row ->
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
                place(fonts, row.chars, PPoint(x, levels[i]), PPoint(1f, 0f), gap, scale)
            }
        }
    }

    /** How far apart lines of this size mostly are on the page. */
    private fun usualStep(page: Int, size: Float): Float = paragraphs(page).filter { it.size > 1 && it[0].isHorizontal && abs(it[0].size - size) < size * 0.06f }
        .flatMap { b -> b.zipWithNext { x, y -> y.baseline - x.baseline } }.sorted().let { it.getOrNull(it.size / 2) } ?: (size * 1.2f)

    /** The place for a paragraph that changes, and what has to move for it. */
    private inner class Room(private val page: Int, block: List<Line>) {
        private val lines = paragraphs(page).flatMapIndexed { unit, own ->
            val from = own.indexOfFirst { it === block[0] }
            // When only one line changes, the rest of its paragraph is in the way like any other.
            own.mapIndexed { i, it ->
                val number = if (from < 0) unit else if (i < from) REST + unit else if (i < from + block.size) -1 else 2 * REST + unit
                Reflow.TextLine(it.rect, it.left, it.right, it.baseline, number, it.glyphs.map { g -> g.origin })
            }
        }
        private val paragraph = Reflow.Paragraph(block.minOf { it.left }, block.maxOf { it.right }, block.minOf { it.rect.y0 }, block.maxOf { it.baseline }, dominant(block.flatMap { it.glyphs }).style.size, block.map { it.baseline }.zipWithNext { a, b -> b - a }.minOrNull() ?: usualStep(page, block[0].size))
        val reflow by lazy(::read)
        private var asked: ((Reflow) -> Reflow.Plan?)? = null

        private fun read() = Reflow(session.pdfPage(page), session.pageSize(page), lines, paragraph)

        /** Whether the paragraph can reach that far. The last answer is what [make] does. */
        fun reaches(bottom: Float, x0: Float, x1: Float, stretches: Boolean): Boolean {
            val ask = { on: Reflow -> on.plan(bottom, x0, x1, stretches) }
            asked = ask
            return ask(reflow) != null
        }

        /** Moves what is in the way, after the old text is gone. @return how far a letter at some place has moved */
        fun make(pdf: PDFDocument): (PPoint) -> Float {
            val ask = asked ?: return { 0f }
            session.reloadPage(page)
            val now = read()
            val plan = ask(now) ?: throw NoRoomException()
            if (plan.isEmpty) return { 0f }
            now.apply(pdf, plan)
            session.reloadPage(page)
            return { now.moves(plan, it) }
        }
    }

    /** How many letters at the start are the same. An accent is never parted from its letter, nor letters below one line from each other. */
    private fun commonPrefix(old: List<Glyph>, new: IntArray): Int {
        var size = (0 until minOf(old.size, new.size)).takeWhile { old[it].c == new[it] }.size
        fun joins(at: Int) = old.getOrNull(at)?.let { it.isMark || it.isJoined } == true || at < new.size && isMark(new[at]) || at < old.size && at > 0 && old[at].bar.let { it != null && it === old[at - 1].bar }
        // A line over letters ends with the last of them, so a change right behind it can be one below it.
        while (size > 0 && (joins(size) || size == old.size && size < new.size && old[size - 1].bar != null)) size--
        return size
    }

    /** The letters of a new text. Accents become part of their letters, unless the page prints them on their own. */
    private fun composed(text: String, old: List<Glyph>): IntArray {
        val own = old.filter { it.isMark }.map { it.c }.toSet()
        val whole = old.map { it.c }.toSet()
        val result = ArrayList<Int>()
        for (c in text.codePoints()) {
            val parts = if (own.isEmpty() || c < 0xC0 || c in whole) null else Normalizer.normalize(String(Character.toChars(c)), Normalizer.Form.NFD).codePoints().toArray()
            val joined = if (!isMark(c) || c in own || result.isEmpty()) null else
                Normalizer.normalize(String(Character.toChars(result.last())) + String(Character.toChars(c)), Normalizer.Form.NFC).takeIf { it.codePointCount(0, it.length) == 1 }
            when {
                parts != null && parts.size == 2 && parts[1] in own -> parts.forEach(result::add)
                joined != null -> result[result.lastIndex] = joined.codePointAt(0)
                else -> result += c
            }
        }
        return result.toIntArray()
    }

    private fun alignment(block: List<Line>): Align {
        if (block.size < 2) return Align.LEFT
        val tolerance = block.first().size * 0.15f
        fun List<Float>.agree() = max() - min() <= tolerance
        val left = block.drop(1).map { it.left }.agree() && abs(block[0].left - block[1].left) < block[0].size * 4
        val right = block.map { it.right }
        return when {
            // Two lines can end at almost the same place by chance.
            left && block.size > 2 && right.dropLast(1).agree() && (block.size > 3 || abs(right[0] - right[1]) < tolerance / 5) && block.dropLast(1).count { ' ' !in it.text.trim() } * 4 < block.size -> Align.JUSTIFY
            block.map { it.left }.agree() -> Align.LEFT
            block.map { (it.left + it.right) / 2 }.agree() -> Align.CENTER
            right.agree() -> Align.RIGHT
            else -> Align.LEFT
        }
    }

    /** @property isCell whether the lines around the cell of a table say how the text stands in it */
    private class Column(val left: Float, val right: Float, val align: Align, val isCell: Boolean = false)

    /** The strip a paragraph may fill when it is laid out again. */
    private fun columnOf(page: Int, block: List<Line>): Column {
        val lines = blocks(page).flatten().filter { it.isHorizontal && it.text.isNotBlank() }
        val first = block.first()
        val own = block.maxOf { it.right }
        if (block.size == 1) {
            // One line tells nothing about its column, so it may grow to where the page's text ends.
            val left = lines.minOfOrNull { it.left } ?: first.left
            val right = lines.maxOfOrNull { it.right } ?: own
            // The cells of a table can be in the middle by chance, but they are not alone at their height.
            val alone = lines.none { it !== first && it.rect.y0 < first.baseline && it.rect.y1 > first.baseline - first.size * 0.5f }
            val centered = alone && abs((first.left + own) - (left + right)) < first.size && first.left - left > first.size * 2
            if (!centered) cellOf(first, lines)?.let { return it }
            val beside = lines.filter { it !== first && it.right <= first.left && it.rect.y0 < first.baseline && it.rect.y1 > first.baseline - first.size * 0.5f }.maxByOrNull { it.right }
            // Numbers under each other that end together, but do not begin together. A line that comes from the column beside them can end there by chance.
            val under = lines.filter { it !== first && it.left < own && it.right > first.left && abs(it.size - first.size) < first.size * 0.06f && (beside == null || it.left > beside.left + first.size) && !isParted(first, it.left, first.left) }
            if (!centered && under.count { abs(it.right - own) < 0.5f } >= 2 && under.none { abs(it.left - first.left) < 0.5f && abs(it.right - own) >= 0.5f } && under.any { abs(it.right - own) < 0.5f && abs(it.left - first.left) > first.size * 0.3f }) {
                val cell = uprights.filter { it.x1 < first.left && it.y0 < first.baseline - first.size * 0.6f && it.y1 > first.baseline }.maxOfOrNull { it.x1 + first.size * 0.4f }
                return Column(minOf(first.left, maxOf(left, beside?.let { it.right + first.size * 0.5f } ?: left, cell ?: left)), own, Align.RIGHT)
            }
            return if (centered) Column(left, right, Align.CENTER) else Column(first.left, maxOf(own, right, session.pageSize(page).run { x1 - (left - x0) }), Align.LEFT)
        }
        val align = alignment(block)
        if (align == Align.CENTER || align == Align.RIGHT) return Column(block.minOf { it.left }, own, align)
        val left = block.drop(1).minOf { it.left }
        val right = lines.filter { abs(it.left - left) < first.size }.maxOfOrNull { it.right } ?: own
        return Column(left, maxOf(own, right), align)
    }

    /** The upright lines at both sides of [line] when it stands in the cell of a table. */
    private fun wallsOf(line: Line): Pair<PRect, PRect>? {
        val walls = uprights.filter { it.y0 < line.baseline - line.size * 0.6f && it.y1 > line.baseline }
        val left = walls.filter { it.x1 < line.left + line.size * 0.1f }.maxByOrNull { it.x1 } ?: return null
        val right = walls.filter { it.x0 > line.right - line.size * 0.1f }.minByOrNull { it.x0 } ?: return null
        return left to right
    }

    /** The strip for a text in the middle or at the right end of a cell. Null when it is somewhere else. */
    private fun cellOf(line: Line, lines: List<Line>): Column? {
        val size = line.size
        val top = line.baseline - size * 0.6f
        val (left, right) = wallsOf(line) ?: return null
        val across = levels.filter { it.x0 < left.x1 + 1.5f && it.x1 > right.x0 - 1.5f && it.y1 > maxOf(left.y0, right.y0) - 1.5f && it.y0 < minOf(left.y1, right.y1) + 1.5f }
        if (across.none { it.y1 < top } || across.none { it.y0 > line.baseline - size * 0.05f }) return null
        // Not when there is something beside it, or when others in this column begin with it and end elsewhere.
        if (lines.any { it !== line && it.right > left.x1 && it.left < right.x0 && (it.rect.y0 < line.baseline && it.rect.y1 > top || abs(it.left - line.left) < 0.5f && abs(it.right - line.right) >= 0.5f) }) return null
        val before = line.left - left.x1
        val behind = right.x0 - line.right
        return when {
            behind <= size && before >= maxOf(size * 1.5f, behind * 3) -> Column(minOf(line.left, left.x1 + maxOf(behind, size * 0.2f)), line.right, Align.RIGHT, isCell = true)
            abs(before - behind) <= maxOf(1f, size * 0.1f) && behind >= size * 0.8f -> Column(left.x1 + size * 0.3f, right.x0 - size * 0.3f, Align.CENTER, isCell = true)
            else -> null
        }
    }

    // ---- Reading ------------------------------------------------------------------------------

    private var read: Pair<StructuredText, List<List<Line>>>? = null
    /** The upright lines on the page that was [read], as between the cells of a table, and the upright sides of frames. */
    private var uprights = emptyList<PRect>()
    /** The level lines there. */
    private var levels = emptyList<PRect>()

    /** The upright lines between [left] and [right] that are as high as [line]. */
    private fun parting(line: Line, left: Float, right: Float): List<PRect> {
        val slack = line.size * 0.2f
        return uprights.filter { it.x0 > left - slack && it.x1 < right + slack && it.y0 < line.baseline - line.size * 0.6f && it.y1 > line.baseline }
    }
    private fun isParted(line: Line, left: Float, right: Float) = parting(line, left, right).isNotEmpty()
    private val shapes = PrintedInk.Shapes()

    private fun blocks(page: Int): List<List<Line>> {
        val text = session.structuredText(page)
        read?.let { (of, blocks) -> if (of === text) return blocks }
        return read(page, text).also { read = text to it }
    }

    private fun read(page: Int, text: StructuredText): List<List<Line>> {
        val blocks = ArrayList<List<Line>>()
        val printed = PrintedInk(shapes, withRules = true)
        try {
            // The marks on the page are not a part of its text, like a line through words that someone has drawn over them.
            session.page(page).runPageContents(printed, Matrix(), null)
            printed.close()
        } finally {
            printed.destroy()
        }
        val inText by lazy { (session.page(page) as? PDFPage)?.let { TextFormula.on(it.`object`) }.orEmpty() }
        val names by lazy { GlyphNames().also { n -> (session.page(page) as? PDFPage)?.let { n.read(it.`object`, MathSigns::isLarge) } } }
        /** Accents that were listed at the end of a line but stand over the first letter of the next one. */
        val early = ArrayList<Glyph>()
        fun name(g: Glyph, number: Int) = names.of(g.font.name.orEmpty(), number)
        text.walk(object : StructuredTextWalker {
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
            override fun endLine() { if (glyphs.isNotEmpty()) lines.add(Line(direction, vertical, known(glyphs, direction, printed, early, ::name))) }
            override fun onChar(c: Int, origin: Point, font: Font, size: Float, q: Quad, argb: Int, flags: Int, bidi: Int) {
                // Right-to-left text needs reordering and shaping; it is left alone rather than damaged.
                if (bidi and 1 != 0) vertical = true
                val formula = if (TextFormula.isCode(c)) inText[c] else null
                val at = origin.toPPoint()
                if (formula == null) glyphs.add(Glyph(if (Character.isSpaceChar(c)) 32 else c, at, q.toPQuad(), font, size, argb and 0xFFFFFF, flags, isHidden = argb ushr 24 == 0, edge = printed.edge(at.x, at.y)))
                else {
                    fun corner(along: Float, up: Float) = PPoint(at.x + (direction.x * along + direction.y * up) * size, at.y + (direction.y * along - direction.x * up) * size)
                    val box = PQuad(corner(0f, 0.8f), corner(formula.width, 0.8f), corner(0f, -0.2f), corner(formula.width, -0.2f))
                    val ink = PRect.bounding(listOf(corner(0f, formula.ascent), corner(formula.width, formula.ascent), corner(0f, -formula.descent), corner(formula.width, -formula.descent)))
                    glyphs.add(Glyph(c, at, box, font, size, argb and 0xFFFFFF, flags, ink = ink))
                }
            }
            override fun onImageBlock(bbox: Rect?, transform: Matrix?, image: Image?) = Unit
            override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit
            override fun endStruct() = Unit
            override fun onVector(bbox: Rect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
        })
        uprights = printed.uprights
        levels = printed.rules + printed.sides
        return withRules(withTitles(woven(blocks.map { it.flatMap(::cells) })), printed)
    }

    /** Parts a line that is made of the texts of several cells, which stand so close to each other that they look like one. */
    private fun cells(line: Line): List<Line> {
        if (!line.isHorizontal || uprights.none { it.x0 > line.left && it.x1 < line.right && it.y0 < line.baseline && it.y1 > line.baseline }) return listOf(line)
        /** Whether the lines between two cells meet there. The frame around a word has lines on one side only. */
        fun isWall(wall: PRect): Boolean {
            val ends = levels.filter { it.y1 > wall.y0 - 1.5f && it.y0 < wall.y1 + 1.5f && it.x0 < wall.x1 + 1.5f && it.x1 > wall.x0 - 1.5f }
            return ends.any { it.x0 < wall.x0 - line.size } && ends.any { it.x1 > wall.x1 + line.size }
        }
        val parts = arrayListOf(ArrayList<Glyph>())
        for (g in line.glyphs) {
            val own = parts.last()
            // Between the words of one text there is a blank, and nothing more. What is behind them may well be a line.
            val end = own.lastOrNull { it.isReal && !it.isMark }?.quad?.ur?.x
            if (g.c > 32 && !g.isMark && end != null && g.origin.x - end > line.size * 0.36f && parting(line, end, g.origin.x).any(::isWall)) {
                while (!own.last().isReal) own.removeAt(own.lastIndex)
                parts += ArrayList<Glyph>()
            }
            parts.last().add(g)
        }
        return if (parts.size == 1) listOf(line) else parts.map { Line(line.direction, line.vertical, it) }
    }

    /** Joins the parts of a line with a wide gap in it, as in "**Method.** We take…", when the paragraph goes on below all of them. */
    private fun withTitles(blocks: List<List<Line>>): List<List<Line>> {
        val rows = ArrayList<ArrayList<Line>>()
        for (next in blocks.flatten()) {
            val last = rows.lastOrNull()?.last()
            val isBeside = last != null && last.isHorizontal && next.isHorizontal && abs(last.baseline - next.baseline) <= last.size * 0.02f &&
                abs(last.size - next.size) <= last.size * 0.06f && next.left - last.right in last.size * 0.1f..last.size * 2.5f && !isParted(last, last.right, next.left)
            if (isBeside) rows.last() += next else rows += arrayListOf(next)
        }
        // The whole line stands in for its last part, in the paragraph of that.
        val whole = HashMap<Line, Line?>()
        for ((i, row) in rows.withIndex()) {
            if (row.size < 2) continue
            val title = row[0]
            val size = title.size
            /** Whether [other] is a line of the same paragraph: it comes back to the beginning of this one, and has no gap where this has, unlike the rows of a table. */
            fun goesOn(other: List<Line>, step: Float) = other[0].isHorizontal && abs(other[0].left - title.left) <= size * 0.3f && abs(other[0].size - size) <= size * 0.06f && step in size * 0.8f..size * 1.6f && other.last().right >= row.last().left &&
                other.drop(1).none { o -> row.drop(1).any { abs(o.left - it.left) <= size * 0.3f } }
            val below = rows.getOrNull(i + 1)
            val above = rows.getOrNull(i - 1)?.takeIf { it[0] in whole }
            if ((below == null || !goesOn(below, below[0].baseline - title.baseline)) && (above == null || !goesOn(above, title.baseline - above[0].baseline))) continue
            val glyphs = ArrayList(title.glyphs.dropLastWhile { it.c <= 32 })
            for ((last, next) in row.zipWithNext()) {
                val end = glyphs.last()
                glyphs += Glyph(32, PPoint(last.right, title.baseline), PQuad(PPoint(last.right, end.quad.ur.y), PPoint(next.left, end.quad.ur.y), PPoint(last.right, end.quad.lr.y), PPoint(next.left, end.quad.lr.y)), end.font, end.size, end.color, SYNTHETIC)
                glyphs += next.glyphs.dropWhile { it.c <= 32 }.dropLastWhile { it.c <= 32 }
            }
            row.forEach { whole[it] = null }
            whole[row.last()] = Line(title.direction, title.vertical, glyphs)
        }
        if (whole.isEmpty()) return blocks
        return blocks.map { block -> block.mapNotNull { if (it in whole) whole[it] else it } }.filter { it.isNotEmpty() }
    }

    /**
     * Letters that a font does not have come from another one, and some programs print those after the rest of the line.
     * Here they return to the gaps they were left.
     */
    private fun woven(blocks: List<List<Line>>): List<List<Line>> {
        val result = blocks.map { ArrayList(it) }
        val rows = HashMap<Int, ArrayList<Pair<ArrayList<Line>, Line>>>()
        for (block in result) for (line in block.toList()) {
            if (!line.isHorizontal || line.size == 0f) continue
            val row = line.baseline.roundToInt()
            val into = (row - 1..row + 1).firstNotNullOfOrNull { r -> rows[r]?.firstOrNull { (_, other) -> other.takes(line) } }
            if (into == null) {
                rows.getOrPut(row) { ArrayList(1) } += block to line
                continue
            }
            val (home, other) = into
            val whole = Line(other.direction, other.vertical, other.with(line))
            home[home.indexOf(other)] = whole
            block.remove(line)
            rows.values.forEach { all -> all.replaceAll { if (it.second === other) home to whole else it } }
        }
        return result.filter { it.isNotEmpty() }
    }

    /** Whether all letters of [line] stand in gaps between letters of this one. */
    private fun Line.takes(line: Line): Boolean {
        if (abs(baseline - line.baseline) > size * 0.02f || abs(size - line.size) > size * 0.02f || line.left > right || line.right < left) return false
        val own = glyphs.filter { it.c > 32 }
        return line.glyphs.all { g -> g.c <= 32 || own.none { it.origin.x < g.quad.ur.x - size * 0.12f && it.quad.ur.x > g.origin.x + size * 0.12f } }
    }

    private fun Line.with(line: Line): List<Glyph> {
        val all = (glyphs + line.glyphs).sortedBy { it.origin.x }
        val result = ArrayList<Glyph>(all.size)
        for ((i, g) in all.withIndex()) {
            if (g.c <= 32 && !g.isReal) {
                // Most of these gaps are filled now.
                val end = result.lastOrNull()?.quad?.ur?.x ?: continue
                val next = all.drop(i + 1).firstOrNull { it.isReal } ?: continue
                if (result.last().c <= 32 || next.c <= 32 || next.origin.x - end < size * 0.15f) continue
            }
            result += g
        }
        return result
    }

    /** Parts fractions from the text beside them, which can move while they cannot, and finds the lines over letters. */
    private fun withRules(blocks: List<List<Line>>, printed: PrintedInk): List<List<Line>> {
        if (printed.rules.isEmpty()) return blocks
        val lines = blocks.flatten().filter { it.isHorizontal }
        val halves = HashMap<Glyph, PRect>()
        val rules = printed.rules.distinct()
        for (rule in rules) {
            fun under(g: Glyph) = g.c > 32 && g.middle in rule.x0..rule.x1
            /** Whether these letters are only a piece of a line of text that goes on beside the rule. */
            fun goesOn(line: Line, all: Set<Glyph>): Boolean {
                val visible = line.glyphs.filter { it.c > 32 && !it.isMark }
                return visible.zipWithNext().any { (a, b) ->
                    val out = if (a in all && b !in all) b else if (b in all && a !in all) a else return@any false
                    abs(a.origin.y - b.origin.y) < a.size * 0.05f && b.origin.x - a.quad.ur.x < a.size * 0.45f && rules.none { it !== rule && abs(it.y0 - rule.y0) < 0.5f && out.middle in it.x0..it.x1 }
                }
            }
            val near = lines.filter { it.rect.x0 < rule.x1 && it.rect.x1 > rule.x0 && it.rect.y0 < rule.y1 + it.size * 1.5f && it.rect.y1 > rule.y0 - it.size * 1.5f }
            val above = near.flatMap { l -> l.glyphs.filter { under(it) && rule.y0 - it.origin.y in -it.size * 0.05f..it.size * 0.75f } }
            val below = near.flatMap { l -> l.glyphs.filter { under(it) && it.origin.y - rule.y1 in it.size * 0.45f..it.size * 1.2f } }
            fun hugs(all: List<Glyph>) = all.maxOf { it.size }.let { size -> abs(all.minOf { it.origin.x } - rule.x0) < size * 0.4f && abs(all.maxOf { it.quad.ur.x } - rule.x1) < size * 0.4f }
            // What stands right behind the sign of a root has the line of that root over it.
            val isRoot = lines.any { l -> l.rect.y0 < rule.y1 + l.size && l.rect.y1 > rule.y0 - l.size && l.glyphs.any { it.c == ROOT && abs((it.ink?.x1 ?: it.quad.ur.x) - rule.x0) < it.size * 0.3f && it.rect.y0 < rule.y1 + it.size } }
            if (!isRoot && above.isNotEmpty() && isUnderline(rule, above, below, near.filter { l -> l.glyphs.any(above::contains) }, { all -> all.maxOf { it.size }.let { size -> abs(all.minOf { it.origin.x } - rule.x0) < size * 0.2f && all.maxOf { it.quad.ur.x } - rule.x1 in -size * 0.4f..size * 0.2f } }) { all -> near.any { goesOn(it, all.toSet()) } }) continue
            if (!isRoot && struck(rule, near)) continue
            if (below.isEmpty()) continue
            val halvesOf = (above + below).toSet()
            if (above.isNotEmpty() && (hugs(above) || hugs(below)) && near.none { goesOn(it, halvesOf) }) {
                halvesOf.forEach { halves[it] = rule }
                continue
            }
            for (line in near) {
                // The lowered letters in a root stand further below its line.
                val covered = line.glyphs.filter { (it in below || isRoot && under(it) && it.origin.y - rule.y1 in 0f..line.size * 1.4f) && !it.isMark }
                if (covered.isEmpty() || !hugs(covered)) continue
                val first = covered.first()
                val top = covered.mapNotNull { printed.at(it.origin.x, it.origin.y, it.font.name.orEmpty(), it.print)?.ink?.y0 }.minOrNull() ?: continue
                if (top - rule.y1 !in -line.size * 0.08f..line.size * 0.5f) continue
                val bar = Bar(rule, first, covered.last(), line.baseline - rule.y1)
                val from = line.glyphs.indexOf(first)
                for (g in line.glyphs.subList(from, line.glyphs.indexOf(bar.last) + 1)) g.bar = bar
            }
        }
        fun parted(line: Line): List<Line> {
            if (line.glyphs.none { it in halves }) return listOf(Line(line.direction, line.vertical, line.glyphs))
            // Raised letters between those of one half belong to it too.
            for (own in line.glyphs.mapNotNull(halves::get).distinct()) {
                for (i in line.glyphs.indexOfFirst { halves[it] === own }..line.glyphs.indexOfLast { halves[it] === own }) halves.putIfAbsent(line.glyphs[i], own)
            }
            val parts = ArrayList<ArrayList<Glyph>>()
            var rule: PRect? = null
            for (g in line.glyphs) {
                val own = halves[g] ?: g.over?.let(halves::get)
                if (parts.isEmpty() || own !== rule && g.c > 32) parts += ArrayList<Glyph>()
                parts.last() += g
                if (g.c > 32) rule = own
            }
            for (part in parts) part.forEach { g -> if (g.bar?.let { it.first in part && it.last in part } == false) g.bar = null }
            return parts.map { part -> Line(line.direction, line.vertical, part, part.firstNotNullOfOrNull(halves::get)) }.filter { it.text.isNotBlank() }
        }
        return blocks.map { block -> block.flatMap { if (it.isHorizontal) parted(it) else listOf(it) } }
    }

    /** Notes [rule] for the letters [above] it when it is there to underline them. The rule of a fraction is not. */
    private fun isUnderline(rule: PRect, above: List<Glyph>, below: List<Glyph>, lines: List<Line>, hugs: (List<Glyph>) -> Boolean, goesOn: (List<Glyph>) -> Boolean): Boolean {
        val line = lines.singleOrNull { l -> rule.y0 - l.baseline in l.size * 0.02f..l.size * 0.28f } ?: return false
        val own = line.glyphs.filter { it in above && !it.isMark }
        if (own.isEmpty() || rule.height > line.size * 0.12f || !hugs(own)) return false
        // The halves of a fraction stand in the middle of it, lines of text begin together.
        fun end(all: List<Glyph>) = all.maxOf { it.quad.ur.x }
        val isText = below.isNotEmpty() && abs(own.minOf { it.origin.x } - below.minOf { it.origin.x }) < line.size * 0.1f && abs(end(own) - end(below)) > line.size * 0.5f
        if (below.isNotEmpty() && !isText && !goesOn(above) && !goesOn(below) && below.minOf { (it.origin.y - rule.y1) / it.size } < 0.97f) return false
        mark(line, own, rule)
        return true
    }

    /** The same for a line through the letters. */
    private fun struck(rule: PRect, near: List<Line>): Boolean {
        for (line in near) {
            if (line.baseline - rule.y1 !in line.size * 0.15f..line.size * 0.42f || rule.height > line.size * 0.12f) continue
            val own = line.glyphs.filter { it.c > 32 && !it.isMark && it.middle in rule.x0..rule.x1 }
            // A dash or a minus stands alone, and the bar of a fraction beside the line has nothing on its height.
            if (own.size < 2 || abs(own.first().origin.x - rule.x0) > line.size * 0.4f || abs(own.last().quad.ur.x - rule.x1) > line.size * 0.4f) continue
            mark(line, own, rule)
            return true
        }
        return false
    }

    private fun mark(line: Line, own: List<Glyph>, rule: PRect) {
        val bar = Bar(rule, own.first(), own.last(), line.baseline - rule.y1)
        for (g in line.glyphs.subList(line.glyphs.indexOf(bar.first), line.glyphs.indexOf(bar.last) + 1)) if (g.bar == null) g.bar = bar
    }

    /**
     * Formulas print an accent as a sign of its own over its letter. Here it follows that letter, the way Unicode has
     * it. Signs that no letter is known for are looked up in the font.
     */
    private fun known(line: List<Glyph>, direction: PPoint, printed: PrintedInk, early: ArrayList<Glyph>, name: (Glyph, Int) -> String?): List<Glyph> {
        fun isAccent(g: Glyph) = MathSigns.accent(g.c) != 0 && g.c > 127
        /** Signs that hang from their line instead of standing on it. */
        fun hangs(g: Glyph) = g.c == ROOT || g.c > 127 && MathSigns.isLarge(g.font.name.orEmpty())
        if (line.none { isAccent(it) || it.c == UNKNOWN || hangs(it) || it.isJoined } && early.isEmpty()) return line
        fun ink(g: Glyph) = if (isMark(g.c)) printed.accent(g.c, g.origin.x, g.origin.y, g.font.name.orEmpty(), g.size) else printed.at(g.origin.x, g.origin.y, g.font.name.orEmpty(), g.c)
        val marks = HashMap<Glyph, Glyph>()
        val used = HashSet<Glyph>()
        val signs = HashMap<Glyph, Glyph>()
        val waiting = early.toList()
        early.clear()
        (waiting + line).forEachIndexed { n, a ->
            val i = maxOf(0, n - waiting.size)
            var accent = if (isAccent(a)) MathSigns.accent(a.c) else 0
            var print = a.c
            var glyph = 0
            if (a.c == UNKNOWN) {
                val drawn = ink(a) ?: return@forEachIndexed
                val number = drawn.number
                val sign = name(a, number)?.let(MathSigns::ofName)?.takeIf { it != 0 } ?: a.c
                signs[a] = Glyph(sign, a.origin, a.quad, a.font, a.size, a.color, a.flags, OWN_SIGNS + number, number, ink = drawn.ink)
                // Wide hats come from the font of the big signs.
                accent = if (sign > 127) MathSigns.accent(sign) else 0
                print = OWN_SIGNS + number
                glyph = number
            }
            else if (hangs(a)) signs[a] = Glyph(a.c, a.origin, a.quad, a.font, a.size, a.color, a.flags, ink = ink(a)?.ink)
            else if (!a.isJoined && line.getOrNull(i + 1)?.isJoined == true) {
                val rest = line.drop(i + 1).takeWhile { it.isJoined }.size
                ink(a)?.let { signs[a] = Glyph(a.c, a.origin, a.quad, a.font, a.size, a.color, a.flags, OWN_SIGNS + it.number, it.number, rest = rest) }
            }
            if (accent == 0) return@forEachIndexed
            val own = ink(a) ?: return@forEachIndexed
            val inkA = own.ink ?: return@forEachIndexed
            val letter = (maxOf(0, i - 2)..minOf(line.lastIndex, i + 2)).map { line[it] }.filter { it !== a && Character.isLetterOrDigit(it.c) && it !in marks }
                .mapNotNull { l -> ink(l)?.ink?.let { l to abs(it.centerX - inkA.centerX) / maxOf(it.width * 0.5f, l.size * 0.2f) } }.minByOrNull { it.second }?.takeIf { it.second < 1f }?.first
            if (letter == null) {
                if (isMark(a.c) && n >= waiting.size && i > line.size - 3) { early += a; used += a }
                return@forEachIndexed
            }
            val width = a.font.advanceGlyph(own.number) * a.size
            val origin = PPoint(own.x, own.y)
            fun at(u: Float, v: Float) = PPoint(origin.x + direction.x * u + direction.y * v, origin.y + direction.y * u - direction.x * v)
            val quad = if (isMark(a.c)) PQuad(at(0f, a.size * 0.8f), at(width, a.size * 0.8f), at(0f, -a.size * 0.2f), at(width, -a.size * 0.2f)) else a.quad
            // Below an accent i and j have no dot. That is a matter of looks and not of letters.
            val plain = DOTTED[letter.c]?.let { Glyph(it, letter.origin, letter.quad, letter.font, letter.size, letter.color, letter.flags, letter.c) }?.also { signs[letter] = it }
            marks[letter] = Glyph(accent, origin, quad, a.font, a.size, a.color, a.flags, print, glyph, over = plain ?: letter)
            used += a
        }
        return line.filter { it !in used }.flatMap { g -> listOfNotNull(signs[g] ?: g, marks[g]) }
    }

    /**
     * Lines grouped into paragraphs by how they stand on the page. MuPDF's own blocks are not used
     * because they break wherever a font or a word gap changes.
     */
    private fun paragraphs(page: Int): List<List<Line>> {
        val runs = ArrayList<ArrayList<Line>>()
        val lines = blocks(page).flatten().filter { it.text.isNotBlank() }
        // The sign or the number of an item, which stands in front of its text, is no part of the paragraph above. Some pages have it after the text.
        val signs = HashSet<Line>()
        val items = HashSet<Line>()
        for ((i, sign) in lines.withIndex()) if (sign.isHorizontal && sign.isListSign) {
            val item = lines.filter { it.left - sign.right in 0f..sign.size * 6 && abs(it.baseline - sign.baseline) < sign.size * 0.1f }.minByOrNull { it.left } ?: continue
            signs += sign
            // Numbers without a dot can count the lines of a text beside it, too. Those are not printed together with their line.
            if (sign.text.any { !it.isDigit() && !it.isWhitespace() } || lines.getOrNull(i + 1) === item) items += item
        }
        for (line in lines) {
            val run = runs.lastOrNull { it[0] !in signs }
            when {
                run == null || line in signs || line in items -> runs.add(arrayListOf(line))
                continues(run, line) -> run.add(line)
                // Of three lines the two that stand closer belong together: the first one ended the paragraph above.
                run.size == 2 && line.baseline - run[1].baseline < run[1].baseline - run[0].baseline && continues(listOf(run[1]), line) -> runs.add(arrayListOf(run.removeAt(1), line))
                else -> runs.add(arrayListOf(line))
            }
        }
        return runs.flatMap { splitAtShortLines(it, lines) }
    }

    private fun continues(run: List<Line>, next: Line): Boolean {
        val last = run.last()
        if (!last.isHorizontal || !next.isHorizontal || next.startsListItem) return false
        val size = last.size
        if (abs(next.size - size) > size * 0.06f) return false
        val step = next.baseline - last.baseline
        // Around formulas the lines stand further apart.
        val isApart = last.glyphs.any { it.isFormula } || next.glyphs.any { it.isFormula }
        if (step < size * 0.8f || step > size * if (isApart) 4.5f else 2f) return false
        if (run.size > 1 && !isApart && (run.size < 3 || run[run.size - 2].glyphs.none { it.isFormula }) && abs(step - (last.baseline - run[run.size - 2].baseline)) > step * 0.12f) return false
        if (run.size == 1 && last.uniformLook != null && next.uniformLook != null && last.uniformLook != next.uniformLook) return false
        if (next.left >= last.right || next.right <= last.left) return false
        // Lines of a table between them, which are longer than the text, make them two cells.
        if (levels.any { it.x0 < minOf(last.left, next.left) - 1f && it.x1 > maxOf(last.right, next.right) + 1f && it.y0 > last.baseline && it.y1 < next.baseline - size * 0.6f }) return false
        val sameLeft = if (run.size == 1) abs(next.left - last.left) < size * 4 else abs(next.left - last.left) < size * 0.6f
        return sameLeft || abs(next.left + next.right - last.left - last.right) < size || abs(next.right - last.right) < size * 0.2f
    }

    /** A line that had room for the next word was ended on purpose, so a new paragraph starts there. */
    private fun splitAtShortLines(run: List<Line>, all: List<Line>): List<List<Line>> {
        if (run.size < 2) return listOf(run)
        val centered = alignment(run) == Align.CENTER || alignment(run) == Align.RIGHT
        val own = if (centered) run.maxOf { it.right - it.left } else run.maxOf { it.right }
        /** Which lines had room for the word that begins the next one, when there is as much as up to [limit]. */
        fun short(limit: Float) = run.zipWithNext { line, next -> (if (centered) line.right - line.left else line.right) + next.firstWordWidth + line.size * 0.55f <= limit }
        var ends = short(own)
        if (!centered) short(maxOf(own, endOfCells(run, all))).let { wide ->
            // When all of them had, and look like one text for themselves, there is something else beside them.
            if (run.size < 3 || !wide.all { it } || ends.any { it }) ends = wide
        }
        val result = arrayListOf(arrayListOf(run.first()))
        ends.forEachIndexed { i, isEnd -> if (isEnd) result.add(arrayListOf(run[i + 1])) else result.last().add(run[i + 1]) }
        return result
    }

    /** How far the texts go in the cells above and below that of [run]: all of them are equally wide. Nothing when it is in no cell. */
    private fun endOfCells(run: List<Line>, all: List<Line>): Float {
        val first = run.first()
        val (left, right) = wallsOf(first) ?: return 0f
        val across = levels.filter { it.x0 < left.x1 + 1.5f && it.x1 > right.x0 - 1.5f }
        val top = across.filter { it.y1 < first.baseline - first.size * 0.6f }.maxOfOrNull { it.y1 } ?: return 0f
        val end = across.filter { it.y0 > run.last().baseline - first.size * 0.05f }.minOfOrNull { it.y0 } ?: return 0f
        return all.filter { (it.baseline < top || it.baseline > end) && abs(it.left - first.left) < 0.5f && it.right < right.x0 && abs(it.size - first.size) < first.size * 0.06f && it.isHorizontal }
            .sortedByDescending { it.right }.firstOrNull { line -> wallsOf(line)?.let { (l, r) -> abs(l.x1 - left.x1) < 1f && abs(r.x0 - right.x0) < 1f } == true }?.right ?: 0f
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
                // Numbers like "COVID-19" stay in one piece, too.
                } else if (!flows || last.c != '-'.code || !Character.isLetterOrDigit(result.getOrNull(result.size - 2)?.c ?: 32) || !Character.isLetterOrDigit(glyphs.first().c)) result += Glyph(if (flows) 32 else '\n'.code, last.origin, last.quad, last.font, last.size, last.color, last.flags)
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
        if (g.isFormula || g.font.name == TextFormula.NAME) {
            val near = g.beside?.let(::lookOf) ?: return RunStyle(g.font, TextStyle("", FontFamily.SERIF, false, false, g.size, g.color))
            return if (g.isFormula) near.copy(style = near.style.copy(size = g.size, color = g.color)) else near
        }
        val own = styleOf(g.font)
        val edge = g.edge?.takeIf { it.width > 0 }?.let { it.width / g.size to it.color.takeIf { color -> color != g.color } }
        // A line of the same colour makes letters bold.
        return RunStyle(g.font, own.copy(bold = own.bold || edge != null && edge.second == null, size = g.size, color = g.color), edge)
    }

    /** What a font tells about itself. */
    private data class FontMarks(val name: String, val isMono: Boolean, val isSerif: Boolean, val isBold: Boolean, val isItalic: Boolean)

    /** Every letter is asked for its look several times, and all of them have the same few fonts. */
    private val styles = HashMap<FontMarks, TextStyle>()

    /** The look of the letters of [font], without their size and colour. */
    private fun styleOf(font: Font): TextStyle {
        val marks = FontMarks(font.name.orEmpty(), font.isMono, font.isSerif, font.isBold, font.isItalic)
        return styles.getOrPut(marks) {
            val plain = marks.name.substringAfter('+').lowercase()
            val family = when {
                marks.isMono || MONO_NAMES.any(plain::contains) -> FontFamily.MONO
                // Names come first: many files mark every embedded font as a serif one.
                SANS_NAMES.any(plain::contains) -> FontFamily.SANS
                SERIF_NAMES.any(plain::contains) || marks.isSerif -> FontFamily.SERIF
                else -> FontFamily.SANS
            }
            val bold = marks.isBold || listOf("bold", "black", "heavy", "cmbx").any(plain::contains)
            val italic = marks.isItalic || listOf("italic", "oblique", "cmti").any(plain::contains)
            TextStyle(marks.name, family, bold, italic, 0f, 0, OFFICE_NAMES.any(plain::contains))
        }
    }

    private fun dominant(glyphs: List<Glyph>): RunStyle =
        glyphs.filter { it.c > 32 }.ifEmpty { glyphs }.groupBy { lookOf(it).style }.maxBy { it.value.size }.value.first().let(::lookOf)

    // ---- Styling and layout -------------------------------------------------------------------

    /** For every letter of the new text the place of the same one in the old text, or -1 when it is new. */
    private fun matches(old: List<Glyph>, new: IntArray): IntArray {
        val result = IntArray(new.size) { -1 }
        fun ends(o: IntRange, n: IntRange): Pair<IntRange, IntRange> {
            var from = 0
            while (o.first + from <= o.last && n.first + from <= n.last && old[o.first + from].c == new[n.first + from]) { result[n.first + from] = o.first + from; from++ }
            var end = 0
            while (o.last - end >= o.first + from && n.last - end >= n.first + from && old[o.last - end].c == new[n.last - end]) { result[n.last - end] = o.last - end; end++ }
            return o.first + from..o.last - end to n.first + from..n.last - end
        }
        val (o, n) = ends(old.indices, new.indices)
        if (o.isEmpty() || n.isEmpty()) return result
        // Several changes at once: the words between them are found again.
        fun words(range: IntRange, c: (Int) -> Int): List<IntRange> {
            val words = ArrayList<IntRange>()
            for (i in range) if (words.isNotEmpty() && Character.isLetterOrDigit(c(i)) && Character.isLetterOrDigit(c(i - 1))) words[words.lastIndex] = words.last().first..i else words += i..i
            return words
        }
        val a = words(o) { old[it].c }
        val b = words(n) { new[it] }
        if (a.size.toLong() * b.size > 4_000_000) return result
        fun same(x: IntRange, y: IntRange) = x.last - x.first == y.last - y.first && x.withIndex().all { (i, k) -> old[k].c == new[y.first + i] }
        val longest = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (k in b.indices.reversed()) longest[i][k] = if (same(a[i], b[k])) longest[i + 1][k + 1] + (a[i].last - a[i].first + 1) else maxOf(longest[i + 1][k], longest[i][k + 1])
        var i = 0
        var k = 0
        var lastO = o.first
        var lastN = n.first
        while (i < a.size && k < b.size) when {
            same(a[i], b[k]) && longest[i][k] == longest[i + 1][k + 1] + (a[i].last - a[i].first + 1) -> {
                ends(lastO until a[i].first, lastN until b[k].first)
                b[k].forEachIndexed { at, t -> result[t] = a[i].first + at }
                lastO = a[i].last + 1
                lastN = b[k].last + 1
                i++
                k++
            }
            longest[i + 1][k] >= longest[i][k + 1] -> i++
            else -> k++
        }
        ends(lastO..o.last, lastN..n.last)
        return result
    }

    /**
     * Gives every letter of the new text a look: letters kept from the old text keep theirs, new ones look
     * like the letters they replace, and inserted ones like the letter before them.
     * @param spaces whether kept spaces stay as wide as they are
     * @param tabs whether only those do that are much wider than one between words, as behind the number of a list
     */
    private fun restyle(old: List<Glyph>, new: IntArray, override: StyleOverride, direction: PPoint, spaces: Boolean, tabs: Boolean = false): List<StyledChar> {
        val same = matches(old, new)
        val size = dominant(old).style.size
        val scale = (override.size ?: size) / size
        val result = ArrayList<StyledChar>(new.size)
        fun add(c: Int, source: Glyph, from: Glyph?, print: Int? = null) {
            val look = lookOf(source)
            val formula = if (from == null) formulas[c] else null
            if (formula != null) {
                val base = if (source.isFormula) source.beside ?: source else source
                val style = lookOf(base).style.with(override)
                result += StyledChar(c, RunStyle(look.font, style.copy(size = style.size * shareOf(formula, style.size))), 0f)
                return
            }
            // A formula may be smaller than its text, but what is written behind it is not.
            if (from == null && source.beside != null) return add(c, source.beside!!, null, print)
            val own = if ((source.rise != 0f || source.isFormula) && override.size != null) override.copy(size = look.style.size * scale) else override
            result += if (override.isEmpty) StyledChar(c, look, source.rise, from, print) else StyledChar(c, look.copy(style = look.style.with(own)), source.rise * scale, from, print)
        }
        var i = 0
        while (i < new.size) {
            if (same[i] >= 0) { add(new[i], old[same[i]], old[same[i]]); i++; continue }
            var end = i
            while (end < new.size && same[end] < 0) end++
            // What stood between the kept letters is replaced by this.
            val from = if (i == 0) 0 else same[i - 1] + 1
            val to = if (end == new.size) old.size else same[end]
            val replaced = old.subList(from, maxOf(from, to)).filter { it.c > 32 && !it.isMark }
            val before = old.take(from).lastOrNull { !it.isMark } ?: old[0]
            fun isFlat(g: Glyph) = g.rise == 0f && g.c > 32 && !g.isMark
            val flat = old.take(from).lastOrNull(::isFlat) ?: old.drop(from).firstOrNull(::isFlat) ?: before
            val model = when {
                replaced.isNotEmpty() -> replaced.first()
                // Text written behind a square metre does not go on up there.
                before.rise != 0f && old.drop(from).firstOrNull { !it.isMark }?.rise != before.rise -> flat
                else -> before
            }
            // A raised number may become another one, but not a whole sentence.
            val space = (i until end).firstOrNull { new[it] <= 32 } ?: new.size
            for (n in i until end) {
                // A new accent looks like the ones that are there.
                val alike = if (isMark(new[n])) old.filter { it.isMark && it.c == new[n] }.minByOrNull { abs(it.size - model.size) } else elsewhere(new[n], model, old)
                val dotless = if (n < new.lastIndex && isMark(new[n + 1])) DOTLESS[new[n]] else null
                add(new[n], alike ?: if (model.rise != 0f && n >= space) flat else model, null, alike?.print?.takeIf { alike.isMark } ?: dotless)
            }
            i = end
        }
        spread(result, old, same, direction, scale, spaces, tabs)
        return result
    }

    /** A letter that the font of [model] does not have, as the text around prints it with another one. */
    private fun elsewhere(c: Int, model: Glyph, old: List<Glyph>): Glyph? {
        if (c < 128 || !Character.isLetter(c) || model.rise != 0f) return null
        val all = old.filter { it.c == c && it.size == model.size && it.rise == 0f && it.font.isBold == model.font.isBold && it.font.isItalic == model.font.isItalic }
        return if (all.any { it.font.name == model.font.name }) null else all.firstOrNull()
    }

    /** Notes the gaps between letters that stay neighbours, and which letter every accent stands over. */
    private fun spread(chars: List<StyledChar>, old: List<Glyph>, same: IntArray, direction: PPoint, scale: Float, spaces: Boolean, tabs: Boolean) {
        fun next(at: Int) = (at + 1..old.lastIndex).firstOrNull { !old[it].isMark } ?: -1
        /** From one old letter to the next, along the line. */
        fun way(at: Int): Float {
            val k = next(at)
            if (k < 0) return Float.NaN
            val a = old[at].origin
            val b = old[k].origin
            return ((b.x - a.x) * direction.x + (b.y - a.y) * direction.y).takeIf { abs((b.x - a.x) * direction.y - (b.y - a.y) * direction.x) < maxOf(old[at].size, old[k].size) * 2 } ?: Float.NaN
        }
        fun gap(at: Int): Float {
            val g = old[at]
            if (next(at).let { it < 0 || !spaces && old[it].c <= 32 }) return 0f
            return (way(at) - g.quad.ul.distanceTo(g.quad.ur)).takeIf { abs(it) > g.size * 0.0008f && it > -maxOf(g.size, old[next(at)].size) && it < g.size * 0.6f } ?: 0f
        }
        fun isTab(at: Int): Boolean {
            val a = old[at]
            val b = old.getOrNull(next(at)) ?: return false
            // A line that ends there goes on below.
            return abs((b.origin.x - a.origin.x) * direction.y - (b.origin.y - a.origin.y) * direction.x) < a.size * 0.5f && way(at) > a.size * if (lookOf(a).style.family == FontFamily.MONO) 1.1f else 0.55f
        }
        for ((i, ch) in chars.withIndex()) {
            val rest = ch.from?.rest ?: continue
            if (rest == 0 || i + rest > chars.lastIndex || (1..rest).any { same[i + it] != same[i] + it }) continue
            ch.rest = chars.subList(i + 1, i + 1 + rest).onEach { it.isShown = true }
        }
        var letter = -1
        for (i in chars.indices) {
            val ch = chars[i]
            if (ch.isMark) { ch.under = chars.getOrNull(letter); continue }
            letter = i
            val at = same[i]
            val n = (i + 1..chars.lastIndex).firstOrNull { !chars[it].isMark } ?: continue
            if (ch.c <= 32) {
                if (at >= 0 && ch.c == 32 && (spaces || tabs && isTab(at))) ch.step = way(at).takeIf { it > -ch.look.style.size * 0.5f && it < ch.look.style.size * 40 }?.times(scale) ?: Float.NaN
                continue
            }
            if (chars[n].c <= 32) {
                if (at >= 0 && same[n] == next(at)) ch.extra = scale * gap(at)
                continue
            }
            ch.extra = scale * when {
                at >= 0 && same[n] == next(at) -> gap(at)
                // Other letters in the place of old ones keep the room the old ones had around them.
                at >= 0 && same[n] < 0 -> if ((n..chars.lastIndex).firstOrNull { same[it] >= 0 }.let { if (it == null) old.size else same[it] } > next(at) && next(at) > 0) maxOf(0f, gap(at)) else 0f
                at < 0 && same[n] > 0 -> {
                    val last = (same[n] - 1 downTo 0).firstOrNull { !old[it].isMark } ?: -1
                    val before = (i downTo 0).firstOrNull { same[it] >= 0 }?.let { same[it] } ?: -1
                    if (last > before) maxOf(0f, gap(last)) else 0f
                }
                else -> 0f
            }
        }
    }

    private fun TextStyle.with(o: StyleOverride) = copy(
        // A changed face can no longer come from the embedded font.
        fontName = if (o.family != null || o.bold != null || o.italic != null) "" else fontName,
        family = o.family ?: family, bold = o.bold ?: bold, italic = o.italic ?: italic,
        size = o.size ?: size, color = o.color ?: color, office = office && o.family == null,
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
        if (ch.under != null || ch.isShown) return if (ch.isShown) ch.extra else 0f
        if (!ch.step.isNaN()) return ch.step
        val shape = fonts[ch]
        val old = ch.from
        if (TextFormula.isCode(ch.c)) return shape.advance * ch.look.style.size + ch.extra
        // What is written a little narrower than the font says, as LaTeX does to fill lines, stays like that.
        if (old != null && ch.c > 32 && shape.font !in fileNames && ch.rest.size == old.rest) {
            val width = old.quad.ul.distanceTo(old.quad.ur) * ch.look.style.size / old.size
            if (abs(width - shape.font.advanceGlyph(shape.glyph) * ch.look.style.size) < ch.look.style.size * 0.05f) return width + ch.extra
        }
        return (if (shape.glyph == 0) SPACE else shape.advance) * ch.look.style.size + ch.extra
    }

    /** Where an accent stands: how far behind the beginning of its letter and how far above the line. */
    private fun over(ch: StyledChar, letter: StyledChar, fonts: Shapes, dir: PPoint): Pair<Float, Float> {
        val old = ch.from
        val size = ch.look.style.size
        if (old?.over != null && old.over === letter.from) {
            val k = size / old.size
            return ((old.origin.x - old.over.origin.x) * dir.x + (old.origin.y - old.over.origin.y) * dir.y) * k to ch.rise
        }
        fun ink(s: Shape) = shapes.of(s.font, s.font.name.orEmpty(), s.glyph)
        val sign = ink(fonts[ch])
        val below = ink(fonts[letter])
        if (sign == null || below == null) return 0f to letter.rise
        // The boxes are a thousand units high, with the line of writing at 0 and up being positive.
        return (below.centerX * letter.look.style.size - sign.centerX * size) / 1000 to letter.rise + ((below.y1 + ABOVE) * letter.look.style.size - sign.y0 * size) / 1000
    }

    /** Where a letter was written last. */
    private class Spot(val at: PPoint, val width: Float, val dir: PPoint, val size: Float)

    private val spots = IdentityHashMap<StyledChar, Spot>()

    /** The rows that [chars] were written in, each from its first letter to its last. */
    private fun rowsOf(chars: List<StyledChar>): List<Marks.Row> {
        val rows = ArrayList<ArrayList<Spot>>()
        for (spot in chars.filter { it.c > 32 }.mapNotNull(spots::get)) {
            val first = rows.lastOrNull()?.first()
            val isSame = first != null && abs((spot.at.x - first.at.x) * first.dir.y - (spot.at.y - first.at.y) * first.dir.x) < first.size * 0.3f
            if (isSame) rows.last() += spot else rows += arrayListOf(spot)
        }
        return rows.map { row -> row.last().let { Marks.Row(row[0].at, PPoint(it.at.x + it.dir.x * it.width, it.at.y + it.dir.y * it.width), it.dir, row.maxOf { s -> s.size }) } }
    }

    /** Lays out one row from [start]; [gap] is added to the width of every space. */
    private fun place(
        fonts: Shapes, chars: List<StyledChar>, start: PPoint, dir: PPoint, gap: Float = 0f, scale: Float = 1f,
    ): List<Drawn> {
        val result = ArrayList<Drawn>()
        val accents = chars.filter { it.under != null }.groupBy { it.under }
        var pen = start
        var at = pen
        val glyphs = ArrayList<Int>()
        val gaps = ArrayList<Float>()
        var first: StyledChar? = null
        fun raised(p: PPoint, rise: Float) = PPoint(p.x + dir.y * rise * scale, p.y - dir.x * rise * scale)
        fun emit() {
            val ch = first
            if (ch != null && glyphs.isNotEmpty()) {
                val style = ch.look.style
                result += Placement(fonts[ch], glyphs.toIntArray(), gaps.toFloatArray(), style.size * scale, raised(at, ch.rise), dir, style.color, at.distanceTo(pen), ch.look.edge.takeIf { fonts[ch].font.name == ch.look.font.name })
            }
            glyphs.clear()
            gaps.clear()
            at = pen
        }
        val begins = IdentityHashMap<StyledChar, PPoint>()
        val ends = IdentityHashMap<StyledChar, Float>()
        for (ch in chars) {
            val shape = fonts[ch]
            if (ch.under != null) continue
            if (ch.isShown) {
                // Its room is behind the glyph it is a part of.
                begins[ch] = pen
                ends[ch] = 0f
                val step = ch.extra * scale
                pen = PPoint(pen.x + dir.x * step, pen.y + dir.y * step)
                if (gaps.isNotEmpty()) gaps[gaps.lastIndex] += step
                continue
            }
            val marks = accents[ch]
            if (marks != null) {
                // Accents come right before their letter, as other programs print them too. So the two are found together.
                emit()
                for (mark in marks) {
                    val sign = fonts[mark]
                    val (dx, rise) = over(mark, ch, fonts, dir)
                    val size = mark.look.style.size * scale
                    result += Placement(sign, intArrayOf(sign.code), floatArrayOf(0f), size, raised(PPoint(pen.x + dir.x * dx * scale, pen.y + dir.y * dx * scale), rise), dir, mark.look.style.color, sign.font.advanceGlyph(sign.glyph) * size)
                }
            }
            val run = first
            if (run != null && (run.look.style != ch.look.style || run.rise != ch.rise || shape.glyph != 0 && fonts[run].resource != shape.resource)) emit()
            // Fonts without a space glyph get a gap instead.
            if (shape.glyph == 0) emit()
            val step = advance(ch, fonts) * scale + if (ch.c == 32) gap else 0f
            begins[ch] = pen
            ends[ch] = step - ch.extra * scale
            pen = PPoint(pen.x + dir.x * step, pen.y + dir.y * step)
            if (shape.glyph == 0) {
                at = pen
            } else {
                if (glyphs.isEmpty()) first = ch
                glyphs += shape.code
                gaps += step - shape.advance * ch.look.style.size * scale
                if (marks != null) emit()
            }
        }
        emit()
        for ((ch, p) in begins) spots[ch] = Spot(p, ends[ch] ?: 0f, dir, ch.look.style.size * scale)
        // Lines over letters reach from the first to the last one of those that are left.
        for (bar in chars.mapNotNull { it.from?.bar }.distinct()) {
            val below = chars.filter { it.from?.bar === bar && it.under == null && it.c > 32 }
            if (below.isEmpty()) continue
            val from = begins.getValue(below.first())
            val to = begins.getValue(below.last())
            val x0 = bar.before * scale
            val x1 = ends.getValue(below.last()) + bar.after * scale
            val low = bar.rise * scale
            val high = low + bar.rect.height
            fun at(p: PPoint, along: Float, up: Float) = PPoint(p.x + dir.x * along + dir.y * up, p.y + dir.y * along - dir.x * up)
            result += Stripe(listOf(at(from, x0, low), at(to, x1, low), at(to, x1, high), at(from, x0, high)), below.first().look.style.color)
        }
        return result
    }

    // ---- Writing ------------------------------------------------------------------------------

    /** What the fonts of a page can print. */
    private inner class PageFonts(page: Int, val of: StructuredText) {
        val printed = PrintedGlyphs().also {
            try {
                session.pdfPage(page).runPageContents(it, Matrix(), null)
                it.close()
            } finally {
                it.destroy()
            }
        }
        private val simple = SimpleFonts(session.pdfPage(page).`object`)
        private val faces = HashMap<String, SimpleFonts.Face?>()
        fun isSimple(font: Font) = simple.has(font)
        fun face(font: Font) = faces.remembered(font.name.orEmpty()) { simple.face(font) }
    }

    private var pageFonts: PageFonts? = null

    /** Where the letters of a new text come from. */
    private inner class Letters(val chars: List<StyledChar>, val own: Map<TextStyle, OwnFont>) {
        val choices = choose(chars, own)
        /** For trying a layout out: a font that is once added to the document cannot be taken back. */
        val measures = Shapes(choices.mapValuesTo(IdentityHashMap()) { (_, it) -> Shape(it.font, "", it.glyph, formula = it.formula) })
    }

    /**
     * @param sample text around the change, to judge whether the document's fonts can be used again
     * @throws UnsupportedGlyphException when no available font has a needed letter, if [check] is set
     */
    private fun lettersFor(page: Int, chars: List<StyledChar>, sample: List<Glyph>, check: Boolean = true): Letters {
        val looks = chars.associate { it.look.style to it.look }
        val text = session.structuredText(page)
        val fonts = pageFonts?.takeIf { it.of === text } ?: PageFonts(page, text).also { pageFonts = it }
        val own = looks.mapNotNull { (style, look) -> OwnFont.of(look, sample, fonts)?.let { style to it } }.toMap()
        // Check before touching the document, so a missing letter never costs the user their text.
        val letters = Letters(chars, own)
        val missing = chars.filter { it.c > 32 && !it.isShown && (letters.choices.getValue(it).let { choice -> choice.glyph == 0 || it.c == UNKNOWN && choice.font in fileNames } || it.from == null && isFromTheRight(it.c)) }.map { it.c }.distinct()
        if (check && missing.isNotEmpty()) throw UnsupportedGlyphException(missing.joinToString("") { String(Character.toChars(it)) })
        return letters
    }

    /** @param kept the letter in front of the change when it is on the same line or paragraph */
    private fun rewrite(
        page: Int, remove: List<Glyph>, sample: List<Glyph>, kept: Glyph?, chars: List<StyledChar>, letters: Letters,
        rules: List<PRect> = emptyList(), room: Room? = null, layout: (Shapes) -> List<Drawn>,
    ) {
        session.edit("Edit text") { pdf ->
            val before = if (kept?.isReal == true) kept.origin else glyphBefore(page, remove.firstOrNull() ?: sample.last())
            val removal = removal(page, remove)
            val marks = Marks(session.pdfPage(page), blocks(page).flatMap { b -> b.flatMap { it.glyphs } }.filter { it.c > 32 }, remove, { it.quad }) { it.origin to it.size }
            var moves: (PPoint) -> Float = { 0f }
            var new = emptyList<Drawn>()
            spots.clear()
            // Those are put back at once, just as they were.
            val back = removal.hit.map { (line, hit) -> Triple(line.direction, hit, restyle(hit, IntArray(hit.size) { hit[it].c }, StyleOverride(), line.direction, spaces = true)) }
            val backLetters = if (back.isEmpty()) null else lettersFor(page, back.flatMap { it.third }, removal.hit.flatMap { it.second })
            if (removal.quads.isNotEmpty()) redact(page, removal.quads, PDFPage.REDACT_LINE_ART_NONE, PDFPage.REDACT_TEXT_REMOVE)
            removeRules(page, (remove.mapNotNull { it.bar?.rect } + rules).distinct())
            if (back.isNotEmpty()) session.reloadPage(page)
            if (chars.isNotEmpty() || back.isNotEmpty()) {
                val pdfPage = session.pdfPage(page)
                val writer = ContentWriter(pdf, pdfPage.`object`)
                val toPdf = Affine.from(pdfPage.transform).inverted()
                fun shapes(letters: Letters): Shapes {
                    val usable = letters.own.filterValues { f -> f.face != null || writer.tryFont(f.font, letters = f.letters) != null }
                    val drawn = HashMap<TextFormula, PDFObject>()
                    val choices = if (usable.size == letters.own.size) letters.choices else choose(letters.chars, usable)
                    return Shapes(choices.mapValuesTo(IdentityHashMap()) { (ch, choice) ->
                        val (f, glyph, face, formula) = choice
                        if (glyph == 0 && ch.c > 32 && !ch.isShown) throw UnsupportedGlyphException(String(Character.toChars(ch.c)))
                        when {
                            glyph == 0 -> Shape(f, "", 0)
                            formula != null -> Shape(f, writer.share(formula.reference ?: drawn.getOrPut(formula) { formula.write(pdf) }), glyph, TextFormula.BYTE, narrow = true, formula = formula)
                            face != null -> face.codes.getValue(glyph).let { Shape(f, writer.share(it.reference), glyph, it.code, narrow = true) }
                            else -> {
                                val name = checkNotNull(writer.tryFont(f, called = fileNames[f])) { "Bundled font could not be embedded" }
                                if (ch.rest.isEmpty() && !ch.isShown) writer.means(name, glyph, String(Character.toChars(if (ch.print >= OWN_SIGNS) ch.c else ch.print)))
                                Shape(f, name, glyph)
                            }
                        }
                    })
                }
                val spared = if (back.isEmpty()) emptySet() else blocks(page).flatMap { b -> b.flatMap { it.glyphs } }.map { it.origin }.toHashSet()
                if (chars.isNotEmpty()) new = layout(shapes(letters))
                moves = room?.make(pdf) ?: moves
                val placed = new + (if (backLetters == null) emptyList() else shapes(backLetters).let { fonts -> back.filter { it.second[0].origin !in spared }.flatMap { (dir, hit, chars) -> place(fonts, chars, onLine(hit[0], dir).let { PPoint(it.x, it.y + moves(it)) }, dir) } })
                val slot = findSlot(session.pdfPage(page), before?.let { PPoint(it.x, it.y + moves(it)) }?.let(toPdf::apply), placed.flatMap { it.corners }.map(toPdf::apply))
                val transform = if (slot == null) toPdf else toPdf.then(slot.ctm.inverted())
                placed.forEach {
                    when (it) {
                        is Placement -> writer.text(it.shape.resource, it.glyphs, it.size, it.at, it.dir, transform, it.color, gaps = it.gaps, narrow = it.shape.narrow, continues = true, edge = it.edge)
                        is Stripe -> writer.area(it.corners, transform, it.color)
                    }
                }
                if (slot == null) writer.commit() else writer.commitAt(slot)
            }
            session.reloadPage(page)
            val gone = remove.toHashSet()
            written = (target.filter { it !in gone }.map { g -> g.rect.offset(0f, moves(g.origin)) } + new.map { PRect.bounding(it.corners) }).reduceOrNull(PRect::union)
            if (!marks.isEmpty) {
                marks.follow(pdf, session.pdfPage(page), chars.map { it.from }, { range -> rowsOf(chars.slice(range)) }) { moves(it.origin) }
                session.reloadPage(page)
            }
        }
    }

    /** Start of the last letter that comes before [glyph] in the file, or null when it is the first. */
    private fun glyphBefore(page: Int, glyph: Glyph): PPoint? {
        var last: PPoint? = null
        for (g in blocks(page).flatMap { b -> b.flatMap { it.glyphs } }) {
            if (g.origin == glyph.origin) return last
            if (g.isReal && !g.isMark) last = g.origin
        }
        return last
    }

    /** Where in the page's operators the new text goes; null when that is unclear or would cut off [corners]. */
    private fun findSlot(page: PDFPage, before: PPoint?, corners: List<PPoint>): ContentStream.Slot? {
        val contents = page.`object`.get("Contents")
        // The operators can be spread over several streams. They are one text all the same, and become one here.
        val parts = if (contents.isArray) List(contents.size()) { contents.get(it) } else listOf(contents)
        if (parts.isEmpty() || parts.any { !it.isStream }) return null
        val bytes = parts.map { it.readStream() }.reduce { all, next -> all + '\n'.code.toByte() + next }
        val resources = page.`object`.getInheritable("Resources")
        val slot = ContentStream(bytes).slotAfter(before, PRect.bounding(corners), forms(resources), names(page.`object`, resources), order(page)) ?: return null
        val clip = slot.clip?.inset(-1f) ?: return slot
        return slot.takeIf { corners.all(clip::contains) }
    }

    /** The drawings named in [resources]. One without resources of its own is left alone, for it is not clear what its names mean. */
    private fun forms(resources: PDFObject?): (String) -> ContentStream.Form? = { name ->
        val form = resources?.get("XObject")?.get(name)
        if (form == null || !form.isStream || !form.isIndirect || form.get("Subtype").asName() != "Form" || !form.get("Resources").isDictionary) null
        else {
            fun numbers(key: String, count: Int) = form.get(key).takeIf { it.isArray && it.size() == count }?.let { a -> List(count) { a.get(it).asFloat() } }
            ContentStream.Form(
                form.readStream(),
                numbers("Matrix", 6)?.let { (a, b, c, d) -> form.get("Matrix").let { m -> Affine(a, b, c, d, m.get(4).asFloat(), m.get(5).asFloat()) } } ?: Affine(1f, 0f, 0f, 1f, 0f, 0f),
                numbers("BBox", 4)?.let { (x0, y0, x1, y1) -> PRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1)) },
                forms(form.get("Resources")),
                names(form, form.get("Resources")),
            )
        }
    }

    /** Where the letters of a page begin, in default user space and in the order they are drawn in. */
    private fun order(page: PDFPage): List<PPoint> {
        val drawn = PrintedOrder()
        try {
            page.runPageContents(drawn, Matrix(), null)
            drawn.close()
        } finally {
            drawn.destroy()
        }
        val toPdf = Affine.from(page.transform).inverted()
        return drawn.origins.map(toPdf::apply)
    }

    /** What the names in the operators of the page or drawing [owner] mean. */
    private fun names(owner: PDFObject, resources: PDFObject?): ContentStream.Names {
        val parts = owner.get("StructParents").takeIf { it.isInteger }?.let { session.pdf!!.trailer.get("Root").get("StructTreeRoot").get("ParentTree").numbered(it.asInteger()) }
        fun isReplaced(number: Int) = parts != null && parts.isArray && number < parts.size() && parts.get(number).get("ActualText").isString
        return ContentStream.Names(
            { name -> resources?.get("Properties")?.get(name).let { it != null && it.isDictionary && (it.get("ActualText").isString || it.get("MCID").isInteger && isReplaced(it.get("MCID").asInteger())) } },
            ::isReplaced,
            { name -> resources?.get("Font")?.get(name).codeSize },
        )
    }

    /** The entry [number] of a number tree. */
    private fun PDFObject.numbered(number: Int, depth: Int = 0): PDFObject? {
        val entries = get("Nums")
        if (entries.isArray) for (i in 0 until entries.size() - 1 step 2) if (entries.get(i).asInteger() == number) return entries.get(i + 1)
        val kids = get("Kids")
        if (!kids.isArray || depth > 16) return null
        return (0 until kids.size()).asSequence().map(kids::get).filter { kid ->
            kid.get("Limits").let { !it.isArray || number in it.get(0).asInteger()..it.get(1).asInteger() }
        }.firstNotNullOfOrNull { it.numbered(number, depth + 1) }
    }

    private val bundledFonts = HashMap<String, Font>()
    private val fileNames = HashMap<Font, String>()

    private fun bundled(style: TextStyle): Font = session.fonts.fontPath(style.family, style.bold, style.italic, style.office).let { path ->
        bundledFonts.getOrPut(path) { Font(path).also { fileNames[it] = File(path).nameWithoutExtension } }
    }

    private data class Choice(val font: Font, val glyph: Int, val face: SimpleFonts.Face? = null, val formula: TextFormula? = null)

    /**
     * Decides which font draws which letter. Words keep to one font: the document's own if it has all their letters,
     * else a bundled one. Signs that ordinary fonts do not have are looked for on their own.
     */
    private fun choose(chars: List<StyledChar>, own: Map<TextStyle, OwnFont>): Map<StyledChar, Choice> {
        val result = IdentityHashMap<StyledChar, Choice>()
        // The integral of ordinary fonts is wider than its place and runs into what stands beside it.
        fun isSign(ch: StyledChar) = ch.print == INTEGRAL || bundled(ch.look.style.copy(office = false)).encodeCharacter(ch.print) == 0
        var i = 0
        while (i < chars.size) {
            var end = i + 1
            while (end < chars.size && chars[i].c > 32 && chars[end].c > 32 && chars[end].look.style == chars[i].look.style) end++
            val word = chars.subList(i, end)
            val style = word[0].look.style
            val bundled = bundled(style).takeIf { f -> !style.office || word.all { it.c <= 32 || isSign(it) || f.encodeCharacter(it.print) != 0 } } ?: bundled(style.copy(office = false))
            val font = own[style]
            fun mine(ch: StyledChar) = (font?.glyph(ch.print) ?: 0).let { if (it == 0) null else Choice(font!!.font, it, font.face) }
            val keeps = font != null && word.all { it.isShown || it.rest.isNotEmpty() && mine(it) != null || it.rest.isEmpty() && isSign(it) || it.c <= 32 || mine(it) != null }
            if (!keeps) word.forEach { it.part() }
            for (ch in word) result[ch] = when {
                ch.c in formulas -> Choice(ch.look.font, 1, formula = formulas[ch.c])
                ch.isShown -> mine(ch) ?: Choice(bundled, bundled.encodeCharacter(ch.c))
                ch.c > 32 && isSign(ch) -> mine(ch) ?: bundled(style.copy(family = FontFamily.MATH)).let { Choice(it, it.encodeCharacter(ch.print)) }
                keeps -> mine(ch) ?: Choice(bundled, bundled.encodeCharacter(ch.print))
                else -> Choice(bundled, bundled.encodeCharacter(ch.print))
            }
            i = end
        }
        // Fonts of formulas often have no space. A whole font only for that would be too much; a gap does it too.
        if (result.none { (ch, choice) -> ch.c > 32 && choice.font in fileNames }) {
            result.entries.filter { (ch, choice) -> ch.c <= 32 && choice.font in fileNames && own[ch.look.style]?.face != null }.forEach { it.setValue(Choice(it.value.font, 0)) }
        }
        return result
    }

    /** A font of the document that can draw more text. [face] is there when it can only be used the way the page does. */
    private class OwnFont(val font: Font, private val printed: Map<Int, Int>, private val hasTable: Boolean, val face: SimpleFonts.Face?, private val means: Map<Int, String>) {
        val letters get() = printed.entries.associate { (c, glyph) -> glyph to (means[c] ?: String(Character.toChars(c))) }

        fun glyph(c: Int) = (printed[c] ?: if (hasTable && c < OWN_SIGNS) font.encodeCharacter(c) else 0).takeIf { face == null || it in face.codes } ?: 0

        companion object {
            /**
             * Null when the font cannot be used again. What it says is checked against the widths of letters
             * already on the page, because fonts cut down to a few letters sometimes carry a wrong table.
             */
            fun of(look: RunStyle, sample: List<Glyph>, fonts: PageFonts): OwnFont? {
                if (look.style.fontName.isEmpty()) return null
                val font = look.font
                // In a ligature only the first letter has a width, and that is the one of all of them.
                val known = sample.filterIndexed { i, g -> g.c > 32 && g.font.name == font.name && !g.isJoined && (g.rest > 0 || sample.getOrNull(i + 1)?.isJoined != true) }
                if (known.isEmpty()) return null
                fun fits(g: Glyph, glyph: Int) = glyph != 0 && abs(font.advanceGlyph(glyph) * g.size - g.quad.ul.distanceTo(g.quad.ur)) < g.size * 0.05f
                val (signs, letters) = known.partition { it.number != 0 }
                val seen = fonts.printed.of(font.name.orEmpty()).takeIf { all -> letters.all { g -> all[g.print]?.let { fits(g, it) } != false } }.orEmpty() + signs.associate { it.print to it.number }
                val hasTable = letters.isNotEmpty() && letters.all { fits(it, font.encodeCharacter(it.print)) }
                if (!hasTable && seen.isEmpty()) return null
                val face = if (fonts.isSimple(font)) fonts.face(font) ?: return null else null
                fun meaning(g: Glyph) = if (g.rest == 0) String(Character.toChars(g.c)) else sample.indexOf(g).let { i -> List(g.rest + 1) { sample.getOrNull(i + it)?.c ?: 0 } }.takeIf { all -> all.all { it > 32 } }?.joinToString("") { String(Character.toChars(it)) }
                // In fonts of two bytes a glyph has one meaning everywhere, so one that is not clear is left alone.
                val clear = if (face != null) seen else seen - signs.filter { meaning(it) == null }.map { it.print }.toSet()
                return OwnFont(font, clear, hasTable, face, signs.associate { it.print to (meaning(it) ?: String(Character.toChars(it.c))) })
            }
        }
    }

    /** @property hit letters that cannot be spared because they reach into the place of those that are removed */
    private class Removal(val quads: List<PQuad>, val hit: List<Pair<Line, List<Glyph>>>)

    private fun removal(page: Int, glyphs: List<Glyph>): Removal {
        val gone = glyphs.map { it.origin }.toHashSet()
        val lines = blocks(page).flatten()
        // Line by line, for looking at every letter of the page for each of those that go takes long.
        val stays = lines.map { line -> line.glyphs.filter { it.isReal && it.c > 32 && !it.isJoined && it.origin !in gone } }.filter { it.isNotEmpty() }.map { all -> all.map { it.rect }.reduce(PRect::union) to all }
        val hit = LinkedHashSet<Glyph>()
        // Spaces MuPDF made up from a gap have no glyph that could be removed.
        val quads = glyphs.filter { it.isReal }.map { g ->
            // A sliver through the middle of each letter: enough to hit it, too small to touch its neighbours.
            val ul = g.quad.ul
            val ll = g.quad.ll
            val along = g.quad.ur - ul
            val down = ll - ul
            fun at(u: Float, v: Float) = PPoint(ul.x + along.x * u + down.x * v, ul.y + along.y * u + down.y * v)
            fun sliver(u: Float, v: Float) = PQuad(at(u - 0.15f, v - 0.02f), at(u + 0.15f, v - 0.02f), at(u - 0.15f, v + 0.02f), at(u + 0.15f, v + 0.02f))
            // The box of a big sign can reach into the lines below, so another place may be better.
            val near = stays.filter { it.first.intersects(g.rect) }.flatMap { (_, all) -> all.filter { it.rect.intersects(g.rect) } }
            fun touched(q: PQuad) = q.bounds.let { box -> near.filter { n -> n.rect.let { PRect(it.x0 + it.width * 0.08f, it.y0 + it.height * 0.08f, it.x1 - it.width * 0.08f, it.y1 - it.height * 0.08f) }.intersects(box) } }
            val places = PLACES.map { (u, v) -> sliver(u, v) }
            val free = places.firstOrNull { touched(it).isEmpty() }
            if (free == null) hit += touched(places.first())
            free ?: places.first()
        }
        return Removal(quads, if (hit.isEmpty()) emptyList() else lines.flatMap { line ->
            line.glyphs.withIndex().filter { it.value in hit }.map { (i, g) -> line to line.glyphs.subList(i, i + 1 + g.rest) }
        })
    }

    private fun removeRules(page: Int, rules: List<PRect>) {
        val quads = rules.map { it.inset(-0.3f) }.map { PQuad(PPoint(it.x0, it.y0), PPoint(it.x1, it.y0), PPoint(it.x0, it.y1), PPoint(it.x1, it.y1)) }
        if (quads.isNotEmpty()) redact(page, quads, PDFPage.REDACT_LINE_ART_REMOVE_IF_COVERED, PDFPage.REDACT_TEXT_NONE)
    }

    private fun redact(page: Int, quads: List<PQuad>, drawings: Int, text: Int) {
        val pdfPage = session.pdfPage(page)
        val before = annotationObjects(pdfPage)
        val sparing = Sparing(session.pdf!!, pdfPage, if (text == PDFPage.REDACT_TEXT_NONE) emptyList() else quads.map { it.bounds })
        sparing.prepare()
        val mark = pdfPage.createAnnotation(PDFAnnotation.TYPE_REDACT)
        MarkPoints(session.pdf!!, pdfPage).setAreas(mark, quads)
        mark.applyRedaction(false, PDFPage.REDACT_IMAGE_NONE, drawings, text)
        sparing.finish()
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
        const val UNKNOWN = 0xFFFD
        const val ROOT = 0x221A
        val DOTTED = mapOf(0x131 to 'i'.code, 0x237 to 'j'.code)
        val DOTLESS = mapOf('i'.code to 0x131, 'j'.code to 0x237)
        /** Glyphs that stand for no letter get a number from here on, in an area Unicode leaves free. */
        const val OWN_SIGNS = 0xF0000
        /** Where a letter can be hit, the best place first. MuPDF leaves out a tenth at every edge. */
        val PLACES = listOf(0.5f, 0.2f, 0.8f).flatMap { u -> listOf(0.5f, 0.4f, 0.6f, 0.3f, 0.7f, 0.2f, 0.8f).map { u to it } }.sortedBy { (_, v) -> abs(v - 0.5f) }
        /** Between a letter and a new accent, in thousandths of the size. */
        const val ABOVE = 80
        /** Signs that look like a combining accent, which only few fonts have. */
        val SPACING = mapOf(0x304 to 0xAF, 0x305 to 0xAF, 0x302 to 0x2C6, 0x303 to 0x2DC, 0x307 to 0x2D9, 0x308 to 0xA8, 0x301 to 0xB4, 0x300 to 0x60, 0x30C to 0x2C7, 0x306 to 0x2D8, 0x30A to 0x2DA, 0x30B to 0x2DD)
        /** Letters of a script that is written from right to left, which is not done here. */
        fun isFromTheRight(c: Int) = Character.getDirectionality(c).let { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }
        fun isMark(c: Int) = c in 0x300..0x36F || c in 0x20D0..0x20F0
        const val SPACE = 0.25f
        val MONO_NAMES = listOf("courier", "mono", "consol", "menlo", "cmtt")
        val SANS_NAMES = listOf(
            "sans", "arial", "helvetica", "inter", "roboto", "calibri", "verdana", "tahoma", "trebuchet", "segoe", "lato",
            "montserrat", "poppins", "ubuntu", "raleway", "oswald", "futura", "gotham", "carlito", "myriad", "aptos", "cmss",
        )
        /** What the numbers of parts of a paragraph begin with. */
        const val REST = 1_000_000
        val OFFICE_NAMES = listOf("calibri", "carlito", "cambria", "caladea")
        val SERIF_NAMES = listOf("times", "serif", "roman", "georgia", "garamond", "cambria", "cmr", "minion", "palatino", "book", "caladea", "math", "stix")
        /** How much smaller text may get to stay in its place. */
        val NOT_IN_WORD = Regex("[^\\p{L}\\p{N}-]+")
        /** With one of these in front, a hyphen at the end of a line most likely belongs to the word. */
        val COMPOUNDS = setOf("well", "self", "half", "high", "long", "short", "full", "hard", "open", "real", "low", "non", "cross", "two", "three", "four", "five")
        val SCALES = listOf(1f, 0.97f, 0.94f, 0.91f, 0.88f, 0.85f, 0.82f, 0.79f, 0.76f, 0.7f, 0.64f, 0.58f, 0.52f)
        /** Smaller than this, compared to the text around it, looks wrong. */
        const val READABLE = 0.88f
        /** FZ_STEXT_SYNTHETIC: not in the file, added by MuPDF. */
        const val SYNTHETIC = 4
        val LIST_ITEM = Regex("""^\s*(([•◦‣▪■●○–—*-]|\(?(\d{1,3}|\p{L})[.)])\s|(\d{1,3}\.){2,}(?!\d))""")
        val SIGN_FONTS = listOf("ingdings", "Webdings", "OpenSymbol", "StarSymbol")
        val LIST_SIGN = Regex("""\s*([•◦‣▪■●○–—*-]|[\uE000-\uF8FF]|\(?((\d{1,3}\.)*\d{1,3}[.)]?|(\p{L}|[ivxIVX]+)[.)]))\s*""")
    }
}
