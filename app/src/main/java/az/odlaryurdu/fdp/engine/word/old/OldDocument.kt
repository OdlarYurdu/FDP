package az.odlaryurdu.fdp.engine.word.old

import java.io.IOException
import java.nio.charset.Charset

/** The document is protected with a password. */
class OldWordLocked : IOException("The document is protected with a password")

/** From before Word 97. */
class TooOldWord : IOException("The document is from before Word 97")

/** What is in a document of Word 97 to 2003, the way it is stored: one long text, and the looks of its parts in tables beside it. */
internal class OldDocument(private val file: CompoundFile) {
    private val main = file.stream("WordDocument") ?: throw IOException("Not a Word document")
    private val table: Bytes
    val data = file.stream("Data") ?: Bytes(ByteArray(0))
    /** The whole text: that of the document, then of the footnotes, the headers and so on. */
    val text: CharArray
    private val pieces: List<Piece>
    private val letters: Runs
    private val paragraphs: Runs
    val fonts: List<String>
    val styles: List<Style?>
    val standardFonts: List<Int>
    val twoSided: Boolean
    val tabWidth: Int

    private class Piece(val from: Int, val to: Int, val place: Int, val wide: Boolean, val changes: Bytes?)

    /** Looks by the places in the file where they begin. */
    private class Runs(val from: IntArray, val to: IntArray, val looks: Array<Bytes?>) {
        fun at(place: Int): Int {
            val i = from.binarySearch(place).let { if (it < 0) -it - 2 else it }
            return if (i >= 0 && place < to[i]) i else -1
        }
        fun next(place: Int): Int {
            val i = from.binarySearch(place).let { if (it < 0) -it - 1 else it + 1 }
            return if (i < from.size) from[i] else Int.MAX_VALUE
        }
    }

    class Style(val number: Int, val name: String, val kind: Int, val basedOn: Int, val next: Int, val paragraph: ParagraphProperties, val run: RunProperties)

    init {
        val id = main.u16(0)
        if (id != 0xA5EC || main.u16(2) < 0xC1) throw if (id == 0xA5EC || id == 0xA5DC || id == 0xA59B || id == 0xA59C) TooOldWord() else IOException("Not a Word document")
        val flags = main.u16(10)
        if (flags and 0x100 != 0) throw OldWordLocked()
        table = file.stream(if (flags and 0x200 != 0) "1Table" else "0Table") ?: throw IOException("Damaged document")
        val pieces = ArrayList<Piece>()
        readPieces(pieces)
        this.pieces = pieces
        val length = pieces.last().to
        text = CharArray(length)
        for (p in pieces) {
            val n = p.to - p.from
            val part = main.part(p.place, if (p.wide) n * 2 else n)
            (if (p.wide) part.utf16(0, n) else String(part.data, part.start, n, WESTERN)).toCharArray(text, p.from)
        }
        letters = runs(12) { page, i, count ->
            val at = page.u8((count + 1) * 4 + i) * 2
            if (at == 0) null else page.part(at + 1, page.u8(at))
        }
        paragraphs = runs(13) { page, i, count ->
            val at = page.u8((count + 1) * 4 + i * 13) * 2
            if (at == 0) null else {
                val size = page.u8(at)
                if (size > 0) page.part(at + 1, minOf(size * 2 - 1, 511 - at - 1)) else page.part(at + 2, minOf(page.u8(at + 1) * 2, 511 - at - 2))
            }
        }
        fonts = readFonts()
        val sheet = place(1)
        val head = sheet?.part(2, sheet.u16(0))
        standardFonts = if (head != null && head.size >= 18) listOf(head.u16(12), head.u16(14), head.u16(16)) else listOf(0, 0, 0)
        styles = if (head == null) emptyList() else readStyles(sheet, head)
        val settings = place(31)
        twoSided = settings != null && settings.size > 0 && settings.u8(0) and 1 != 0
        tabWidth = settings?.takeIf { it.size >= 12 }?.u16(10)?.takeIf { it in 60..4000 } ?: 720
    }

    /** The table with the number [n] of those that the head of the file names. */
    fun place(n: Int): Bytes? {
        val at = 0x9A + 8 * n
        val size = main.i32(at + 4)
        return if (size <= 0) null else table.part(main.i32(at), size)
    }

    /** What stands behind the table with the number [n]. */
    private fun behind(n: Int) = main.i32(0x9A + 8 * n).let { at -> if (main.i32(0x9A + 8 * n + 4) <= 0) null else table.from(at + main.i32(0x9A + 8 * n + 4)) }

    /** How long the parts of the text are: the document, footnotes, headers, macros, comments, endnotes, text boxes, and those in headers. */
    private val lengths = List(8) { main.i32(0x4C + 4 * it).coerceAtLeast(0) }

    /** Where a part of the text begins and ends. */
    fun part(n: Int): IntRange {
        val from = lengths.take(n).sum()
        return from until (from + lengths[n]).coerceIn(from, maxOf(from, text.size))
    }

    /** Places in the text with [size] bytes about each of them. */
    class Places(val at: IntArray, private val infos: Bytes, private val size: Int) {
        val count get() = at.size - 1
        fun info(i: Int) = infos.part(i * size, size)
    }

    fun places(n: Int, size: Int): Places? {
        val t = place(n) ?: return null
        val count = (t.size - 4) / (4 + size)
        if (count < 1) return null
        return Places(IntArray(count + 1) { t.i32(4 * it) }, t.from((count + 1) * 4), size)
    }

    private fun readPieces(to: MutableList<Piece>) {
        val all = place(33) ?: throw IOException("Damaged document")
        val changes = ArrayList<Bytes>()
        var i = 0
        while (all.u8(i) == 1) {
            changes += all.part(i + 3, all.u16(i + 1))
            i += 3 + all.u16(i + 1)
        }
        if (all.u8(i) != 2) throw IOException("Damaged document")
        val t = all.part(i + 5, all.i32(i + 1))
        val count = (t.size - 4) / 12
        for (n in 0 until count) {
            val (from, end) = t.i32(4 * n) to t.i32(4 * n + 4)
            if (from != (to.lastOrNull()?.to ?: 0) || end < from) throw IOException("Damaged document")
            val info = t.part((count + 1) * 4 + 8 * n, 8)
            val place = info.i32(2)
            val change = info.u16(6)
            val wide = place and 0x40000000 == 0
            to += Piece(from, end, if (wide) place else (place and 0x3FFFFFFF) / 2, wide, if (change and 1 != 0) changes.getOrNull(change shr 1) else small(change))
        }
        if (to.isEmpty() || to.last().to > main.size) throw IOException("Damaged document")
    }

    /** A single change that has its place in the piece itself. */
    private fun small(change: Int): Bytes? {
        val code = SMALL[change shr 1 and 0x7F] ?: return null
        return Bytes(byteArrayOf(code.toByte(), (code shr 8).toByte(), (change shr 8).toByte()))
    }

    private fun runs(n: Int, look: (page: Bytes, i: Int, count: Int) -> Bytes?): Runs {
        val pages = places(n, 4) ?: return Runs(IntArray(0), IntArray(0), emptyArray())
        val found = ArrayList<Triple<Int, Int, Bytes?>>()
        for (p in 0 until pages.count) {
            val page = main.part((pages.info(p).i32(0) and 0x3FFFFF) * 512, 512)
            val count = page.u8(511)
            for (i in 0 until count) found += Triple(page.i32(4 * i), page.i32(4 * i + 4), look(page, i, count))
        }
        found.sortBy { it.first }
        return Runs(IntArray(found.size) { found[it].first }, IntArray(found.size) { found[it].second }, Array(found.size) { found[it].third })
    }

    private fun readFonts(): List<String> {
        val t = place(15) ?: return emptyList()
        var i = 4
        return List(minOf(t.u16(0), t.size / 40)) {
            val f = t.part(i + 1, t.u8(i))
            i += 1 + f.size
            if (f.size < 41) "Times New Roman" else (39 until f.size - 1 step 2).map { f.u16(it) }.takeWhile { it != 0 }.map(Int::toChar).joinToString("")
        }
    }

    private fun readStyles(sheet: Bytes, head: Bytes): List<Style?> {
        val fixed = head.u16(2)
        var i = 2 + head.size
        return List(minOf(head.u16(0), 4095)) { n ->
            // The document can be read without the styles that are cut off.
            if (i + 2 > sheet.size || sheet.u16(i) > sheet.size - i - 2) return@List null
            val s = sheet.part(i + 2, sheet.u16(i))
            i += 2 + s.size
            if (s.size < fixed + 4) null else runCatching { readStyle(n, s, fixed) }.getOrNull()
        }
    }

    private fun readStyle(n: Int, s: Bytes, fixed: Int): Style {
        val kind = s.u16(2) and 15
        val letters = s.u16(fixed)
        val own = s.utf16(fixed + 2, letters).substringBefore(',').trim()
        val name = NAMES[s.u16(0) and 0xFFF] ?: own.ifEmpty { "Style $n" }
        val style = Style(n, name, kind, s.u16(2) shr 4, s.u16(4) shr 4, ParagraphProperties(), RunProperties())
        var i = fixed + 2 + letters * 2 + 2
        fun next(): Bytes? {
            i += i and 1
            if (i + 2 > s.size) return null
            return s.part(i + 2, s.u16(i)).also { i += 2 + it.size }
        }
        // The look of table styles stands in the tables themselves, too.
        if (kind == PARAGRAPH) next()?.let { if (it.size > 2) style.paragraph.apply(it.from(2), ::large) }
        if (kind == PARAGRAPH || kind == LETTERS) next()?.let(style.run::apply)
        return style
    }

    /** Whether [switch] is on for letters that have these styles. */
    fun styled(switch: String, paragraph: Int?, letters: Int?): Boolean {
        fun of(first: Int?): Boolean {
            var n = first ?: return false
            var turned = false
            repeat(styles.size) {
                val s = styles.getOrNull(n) ?: return turned
                when (s.run.switches[switch]) { 0 -> return turned; 1 -> return !turned; 0x81 -> turned = !turned }
                n = s.basedOn
            }
            return turned
        }
        return of(paragraph) != of(letters)
    }

    private fun large(at: Int): Bytes? = if (at < 0 || at + 2 > data.size) null else data.part(at + 2, minOf(data.u16(at), data.size - at - 2))

    private fun pieceAt(at: Int): Piece {
        var low = 0
        var high = pieces.lastIndex
        while (low < high) {
            val mid = (low + high) / 2
            if (at < pieces[mid].to) high = mid else low = mid + 1
        }
        return pieces[low]
    }

    private fun Piece.placeOf(at: Int) = place + (at - from) * if (wide) 2 else 1

    /** The look of the letter at [at] and where the next look begins. */
    fun lettersAt(at: Int): Pair<RunProperties, Int> {
        val piece = pieceAt(at)
        val place = piece.placeOf(at)
        val run = letters.at(place)
        val look = RunProperties()
        if (run >= 0) letters.looks[run]?.let(look::apply)
        piece.changes?.let(look::apply)
        val end = if (run >= 0) letters.to[run] else letters.next(place)
        val step = if (piece.wide) 2 else 1
        // Counted in full letters, and at least one of them.
        val to = if (end == Int.MAX_VALUE) piece.to else at + maxOf(1, (end - place + step - 1) / step)
        return look to minOf(to, piece.to)
    }

    private fun paragraphLook(at: Int): Pair<Bytes?, Bytes?> {
        val piece = pieceAt(at)
        val run = paragraphs.at(piece.placeOf(at))
        return (if (run >= 0) paragraphs.looks[run] else null) to piece.changes
    }

    /** The look of the paragraph that ends at [at]. */
    fun paragraphAt(at: Int): ParagraphProperties {
        val (own, change) = paragraphLook(at)
        val look = ParagraphProperties()
        if (own != null && own.size >= 2) {
            look.style = own.u16(0)
            look.apply(own.from(2), ::large)
        }
        change?.let { look.apply(it, ::large) }
        return look
    }

    /** The look of the row of a table whose end stands at [at]. */
    fun rowAt(at: Int): RowProperties {
        val (own, change) = paragraphLook(at)
        val row = RowProperties()
        if (own != null && own.size >= 2) {
            val list = own.from(2)
            changes(list) { code, v -> if (code == 0x6645 || code == 0x6646) large(v.i32(0))?.let(row::apply) }
            row.apply(list)
        }
        change?.let(row::apply)
        return row
    }

    /** The parts of the document with one kind of paper, by where they end. */
    fun sections(): List<Pair<Int, SectionProperties>> {
        val end = part(0).last + 1
        val all = places(6, 12) ?: return listOf(end to SectionProperties())
        return List(all.count) { i ->
            val look = SectionProperties()
            val at = all.info(i).i32(2)
            if (at >= 0 && at + 2 <= main.size) look.apply(main.part(at + 2, minOf(main.u16(at), main.size - at - 2)))
            (if (i == all.count - 1) end else all.at[i + 1].coerceIn(0, end)) to look
        }
    }

    /** The lists and the ways they are used, as they stand in the file. */
    fun lists(): Bytes? = place(73)
    fun levels(): Bytes? = behind(73)
    fun usedLists(): Bytes? = place(74)

    fun embedded(number: Int, name: String): Bytes? = runCatching { file.stream("ObjectPool", "_" + (number.toLong() and 0xFFFFFFFFL), name) }.getOrNull()

    /** Pictures of drawings stand beside the text. */
    fun picture(at: Int): Bytes? = if (at in 0 until main.size) main.from(at) else null

    companion object {
        const val PARAGRAPH = 1
        const val LETTERS = 2
        private val WESTERN: Charset = Charset.forName("windows-1252")

        /** Changes that are short enough to stand in the text's own table. */
        private val SMALL = mapOf(
            0x05 to 0x2403, 0x07 to 0x2405, 0x08 to 0x2406, 0x09 to 0x2407, 0x0C to 0x260A, 0x18 to 0x2416, 0x19 to 0x2417, 0x33 to 0x2431,
            0x41 to 0x0800, 0x49 to 0x0806, 0x4D to 0x2A0C, 0x53 to 0x2A33, 0x55 to 0x0835, 0x56 to 0x0836, 0x57 to 0x0837, 0x58 to 0x0838, 0x59 to 0x0839,
            0x5A to 0x083A, 0x5B to 0x083B, 0x5C to 0x083C, 0x5E to 0x2A3E, 0x62 to 0x2A42, 0x68 to 0x2A48, 0x73 to 0x2A53, 0x75 to 0x0855,
        )

        /** Styles that every Word has, by the names it looks for. The file may call them in the language of its writer. */
        private val NAMES = buildMap {
            put(0, "Normal")
            for (i in 1..9) { put(i, "heading $i"); put(9 + i, "index $i"); put(18 + i, "toc $i") }
            putAll(mapOf(
                28 to "Normal Indent", 29 to "footnote text", 30 to "annotation text", 31 to "header", 32 to "footer", 33 to "index heading", 34 to "caption",
                35 to "table of figures", 38 to "footnote reference", 39 to "annotation reference", 40 to "line number", 41 to "page number", 42 to "endnote reference",
                43 to "endnote text", 47 to "List", 48 to "List Bullet", 49 to "List Number", 62 to "Title", 65 to "Default Paragraph Font", 66 to "Body Text",
                67 to "Body Text Indent", 74 to "Subtitle", 77 to "Body Text First Indent", 80 to "Body Text 2", 81 to "Body Text 3", 82 to "Body Text Indent 2",
                83 to "Body Text Indent 3", 84 to "Block Text", 85 to "Hyperlink", 86 to "FollowedHyperlink", 87 to "Strong", 88 to "Emphasis", 94 to "Normal (Web)",
            ))
        }
    }
}
