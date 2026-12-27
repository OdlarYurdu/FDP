package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.StructuredText
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The letters of a page in reading order, for fingers and for reading aloud. A range of them is meant by the number of its
 * first letter and the number after its last one.
 *
 * MuPDF has the same, but takes a point a little below the middle of a line for the end of that line. A finger is there half of
 * the time, and then nothing was selected.
 */
class PageText(st: StructuredText) {
    private class Line(val first: Int, val end: Int, val origin: PPoint, val dir: PPoint, val x0: Float, val x1: Float, val y0: Float, val y1: Float) {
        /** How far [p] is along the line, and how far across it. */
        fun along(p: PPoint) = (p.x - origin.x) * dir.x + (p.y - origin.y) * dir.y
        fun across(p: PPoint) = (p.y - origin.y) * dir.x - (p.x - origin.x) * dir.y
        /** [p] moved to the middle of the line. */
        fun onto(p: PPoint): PPoint {
            val d = across(p) - (y0 + y1) / 2
            return PPoint(p.x + dir.y * d, p.y - dir.x * d)
        }
    }

    private val codes: IntArray
    private val quads: Array<PQuad>
    private val lines: List<Line>
    /** The lines that are not only spaces. */
    private val written: List<Line>
    /** The words, with a line break after each line and an empty line after each paragraph. */
    val text: String
    /** The number of the letter for each place in [text], and the place in it for each letter. */
    private val letters: IntArray
    private val places: IntArray

    init {
        val codes = ArrayList<Int>()
        val quads = ArrayList<PQuad>()
        val lines = ArrayList<Line>()
        val letters = ArrayList<Int>()
        val places = ArrayList<Int>()
        text = buildString {
            fun put(s: String) {
                append(s)
                while (letters.size < length) letters += codes.size
            }
            var before: Line? = null
            for (block in st.blocks.orEmpty()) {
                var isFirst = true
                for (line in block.lines.orEmpty()) {
                    val chars = line.chars.orEmpty()
                    if (chars.isEmpty()) continue
                    val first = codes.size
                    // The place of the empty line, which is only written when it is known what comes after it.
                    val gap = length
                    for (ch in chars) {
                        places += length
                        // The letters that stand for formulas mean nothing outside.
                        if (!TextFormula.isCode(ch.c)) {
                            appendCodePoint(if (ch.c < 32) ' '.code else ch.c)
                            while (letters.size < length) letters += codes.size
                        }
                        codes += ch.c
                        quads += ch.quad.toPQuad()
                    }
                    val now = line(first, quads, line.dir.toPPoint())
                    val last = before
                    if (isFirst && last != null && !goesOn(last, now, codes)) {
                        insert(gap, '\n')
                        letters.add(gap, first)
                        for (i in first until places.size) places[i]++
                    }
                    lines += now
                    before = now
                    isFirst = false
                    put("\n")
                }
            }
        }
        this.codes = codes.toIntArray()
        this.quads = quads.toTypedArray()
        this.lines = lines
        this.letters = letters.toIntArray()
        this.places = places.toIntArray()
        written = lines.filter { l -> (l.first until l.end).any { !isSpace(it) } }
    }

    val size get() = codes.size

    private fun line(first: Int, quads: List<PQuad>, d: PPoint): Line {
        val length = hypot(d.x, d.y)
        val dir = if (length > 0.01f) PPoint(d.x / length, d.y / length) else PPoint(1f, 0f)
        val origin = quads[first].ll
        val flat = Line(first, quads.size, origin, dir, 0f, 0f, 0f, 0f)
        var (x0, x1) = Float.MAX_VALUE to -Float.MAX_VALUE
        var (y0, y1) = x0 to x1
        for (q in quads.subList(first, quads.size)) for (p in arrayOf(q.ul, q.ur, q.ll, q.lr)) {
            val x = flat.along(p)
            val y = flat.across(p)
            x0 = min(x0, x)
            x1 = max(x1, x)
            y0 = min(y0, y)
            y1 = max(y1, y)
        }
        return Line(first, quads.size, origin, dir, x0, x1, y0, y1)
    }

    /**
     * Whether the sentence of [a] continues in [b], the first line of another block. Where lines are far from each other,
     * MuPDF makes a block of each of them.
     */
    private fun goesOn(a: Line, b: Line, codes: List<Int>): Boolean {
        val height = a.y1 - a.y0
        if (abs(b.y1 - b.y0 - height) > height * 0.1f || a.dir.x * b.dir.x + a.dir.y * b.dir.y < 0.99f) return false
        val start = a.along(b.origin)
        val down = a.across(b.origin) - a.across(a.origin)
        // Right below, beginning at the same place, and not longer: then the line before it is full.
        if (down !in height * 0.5f..height * 2.4f || abs(start - a.x0) > height || start + b.x1 - b.x0 > a.x1 + height * 2) return false
        val end = (a.end - 1 downTo a.first).firstOrNull { !Character.isWhitespace(codes[it]) } ?: return false
        val next = (b.first until b.end).firstOrNull { !Character.isWhitespace(codes[it]) } ?: return false
        if (codes[end] < 128 && codes[end].toChar() in ".!?:;" || codes[end] == '…'.code) return false
        // A capital letter may as well begin the next entry of a list, unless the line is as long as those of a text.
        return Character.isLowerCase(codes[next]) || Character.isLetterOrDigit(codes[next]) && a.x1 - a.x0 > height * 15
    }

    // ---- Finding ------------------------------------------------------------------------------

    private fun outside(v: Float, low: Float, high: Float) = max(max(low - v, v - high), 0f)

    /** The line meant by [at]. Beside a line is nearer than above or below another one. */
    private fun lineAt(at: PPoint): Line? = written.minByOrNull { l ->
        val y = l.across(at)
        // Of lines that touch each other the one counts whose middle is nearer.
        outside(l.along(at), l.x0, l.x1) + 3 * outside(y, l.y0, l.y1) + abs(y - (l.y0 + l.y1) / 2) * 0.01f
    }

    private fun isAround(c: Int) = c < 128 && c.toChar() in ",.;:!?\"'" || c == '…'.code || when (Character.getType(c).toByte()) {
        Character.START_PUNCTUATION, Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION -> true
        else -> false
    }

    private fun isSpace(i: Int) = Character.isWhitespace(codes[i]) || Character.isSpaceChar(codes[i])

    private fun Line.middle(i: Int) = along(PPoint((quads[i].ll.x + quads[i].ur.x) / 2, (quads[i].ll.y + quads[i].ur.y) / 2))

    /** How far [x] on the line is from the letter [i]. */
    private fun Line.gap(i: Int, x: Float): Float {
        val a = along(quads[i].ll)
        val b = along(quads[i].lr)
        return outside(x, min(a, b), max(a, b))
    }

    private fun letterAt(line: Line, at: PPoint): Int? {
        val x = line.along(at)
        return (line.first until line.end).filter { !isSpace(it) }.minByOrNull { line.gap(it, x) * 1000 + abs(line.middle(it) - x) }
    }

    private fun wordAround(line: Line, letter: Int): IntRange {
        var a = letter
        var b = letter
        while (a > line.first && !isSpace(a - 1)) a--
        while (b < line.end - 1 && !isSpace(b + 1)) b++
        // The comma or the bracket after a word is not a part of it, unless the finger is just there.
        while (a < letter && isAround(codes[a])) a++
        while (b > letter && isAround(codes[b])) b--
        return a..b
    }

    /** The word nearest to [at], or only its letter, if it is not further away than [reach]. */
    fun wordAt(at: PPoint, reach: Float, whole: Boolean = true): IntRange? {
        val line = lineAt(at) ?: return null
        val letter = letterAt(line, at) ?: return null
        if (hypot(line.gap(letter, line.along(at)), outside(line.across(at), line.y0, line.y1)) > reach) return null
        return if (whole) wordAround(line, letter) else letter..letter
    }

    /**
     * What a finger selects that began at the letters [from] and is at [at] now, in whole words if [words]. On a phone lines are
     * close together, so it may stray from its own by [stray] and stays there.
     */
    fun between(from: IntRange, at: PPoint, stray: Float, words: Boolean): IntRange? {
        val own = lines.firstOrNull { from.first >= it.first && from.first < it.end } ?: return null
        val point = if (outside(own.across(at), own.y0, own.y1) <= stray) own.onto(at) else at
        val line = lineAt(point) ?: return null
        val letter = letterAt(line, point) ?: return null
        val to = if (words) wordAround(line, letter) else letter..letter
        return min(from.first, to.first)..max(from.last, to.last)
    }

    /** What is selected when the letter [fixed] stays and the other end is moved to [at]: that end is before or behind the letter there. */
    fun upTo(fixed: Int, at: PPoint): IntRange? {
        val line = lineAt(at) ?: return null
        val letter = letterAt(line, at) ?: return null
        val isBehind = line.along(at) > line.middle(letter)
        return if (letter >= fixed) fixed..max(fixed, if (isBehind) letter else letter - 1) else min(fixed, if (isBehind) letter + 1 else letter)..fixed
    }

    fun heightOf(letter: Int) = quads[letter].let { hypot(it.ul.x - it.ll.x, it.ul.y - it.ll.y) }

    // ---- Taking -------------------------------------------------------------------------------

    /** The areas of these letters, joined as far as they lie beside each other. */
    fun areas(range: IntRange): List<PQuad> {
        val result = ArrayList<PQuad>()
        for (line in lines) {
            if (line.end <= range.first) continue
            if (line.first > range.last) break
            // Nothing is joined across lines.
            var joins = false
            for (i in max(line.first, range.first)..min(line.end - 1, range.last)) {
                val q = quads[i]
                if (abs(q.ll.x - q.lr.x) < 0.1f && abs(q.ll.y - q.lr.y) < 0.1f) continue
                val fuzz = hypot(q.ul.x - q.ll.x, q.ul.y - q.ll.y)
                fun isNear(a: PPoint, b: PPoint) = abs(line.across(a) - line.across(b)) < fuzz * 0.1f && abs(line.along(a) - line.along(b)) < fuzz * 0.5f
                val last = result.lastOrNull().takeIf { joins }
                when {
                    last != null && isNear(last.lr, q.ll) && isNear(last.ur, q.ul) -> result[result.lastIndex] = PQuad(last.ul, q.ur, last.ll, q.lr)
                    // From right to left.
                    last != null && isNear(last.ll, q.lr) && isNear(last.ul, q.ur) -> result[result.lastIndex] = PQuad(q.ul, last.ur, q.ll, last.lr)
                    else -> result += q
                }
                joins = true
            }
        }
        return result
    }

    /** These letters as they are copied, with a line break between lines. */
    fun copy(range: IntRange): String = lines.filter { it.end > range.first && it.first <= range.last }.joinToString("\n") { line ->
        buildString {
            for (i in max(line.first, range.first)..min(line.end - 1, range.last)) if (!TextFormula.isCode(codes[i])) appendCodePoint(if (codes[i] < 32) 0xFFFD else codes[i])
        }
    }

    /** The part of [text] that these letters are, without the line breaks after them. */
    fun placesOf(range: IntRange): IntRange {
        var end = places.getOrNull(range.last + 1) ?: text.length
        while (end > places[range.first] && text[end - 1] == '\n') end--
        return places[range.first] until end
    }

    /** The areas of a part of [text]. */
    fun areasOfText(part: IntRange): List<PQuad> {
        if (part.isEmpty() || part.last >= letters.size) return emptyList()
        return areas(letters[part.first]..min(letters[part.last], size - 1))
    }

    /** Where in [text] the first line begins that is not above [y]. */
    fun placeBelow(y: Float): Int = lines.firstOrNull { l -> (l.first until l.end).any { (quads[it].ul.y + quads[it].ll.y) / 2 >= y } }?.let { places[it.first] } ?: 0
}
