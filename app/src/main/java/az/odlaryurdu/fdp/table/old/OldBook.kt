package az.odlaryurdu.fdp.table.old

import az.odlaryurdu.fdp.engine.word.old.Bytes
import az.odlaryurdu.fdp.engine.word.old.CompoundFile
import az.odlaryurdu.fdp.engine.word.old.Drawings
import az.odlaryurdu.fdp.engine.word.old.OldPicture
import az.odlaryurdu.fdp.table.Book
import az.odlaryurdu.fdp.table.Compute
import az.odlaryurdu.fdp.table.Edge
import az.odlaryurdu.fdp.table.Level
import az.odlaryurdu.fdp.table.Look
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.References
import az.odlaryurdu.fdp.table.Rich
import az.odlaryurdu.fdp.table.Sheet
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.XmlScanner
import az.odlaryurdu.fdp.table.upTo
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.lang.ref.SoftReference
import java.util.Locale
import java.util.zip.ZipInputStream

/** A workbook of Excel 5 to 2003. It is only read: macros never run, and nothing that a file links to is fetched. */
class OldBook(private val file: File, private val locale: Locale = Locale.getDefault()) : Book {
    private class Part(val name: String, val place: Int, val kind: Int)

    /** The file as it is, for as long as there is room for it. */
    private var kept = SoftReference<Bytes>(null)
    private val all: OldGlobals
    /** The sheets that are shown, and all with the hidden ones, from which formulas and charts may take their values. */
    private val parts: List<Part>
    private val everything: List<Part>
    override val tabs: List<Book.Tab>
    override val active: Int

    init {
        try {
            val bytes = bytes()
            val found = ArrayList<Part>()
            val hidden = HashSet<Int>()
            all = OldGlobals(bytes, locale) { b, words ->
                // Modules with macros have no cells.
                if (b.u8(5) == 0 || b.u8(5) == 2) { if (b.u8(4) and 3 != 0) hidden += found.size; found += Part(words.read(b, 6, false).first, b.i32(0), b.u8(5)) } else found += Part("", -1, MODULE)
            }
            val shown = found.indices.filter { found[it].kind != MODULE && it !in hidden }.ifEmpty { found.indices.filter { found[it].kind != MODULE } }.take(MOST_TABS)
            if (shown.isEmpty()) throw IOException("No sheets")
            all.sheets = found.map { it.name }
            all.settle()
            parts = shown.map(found::get)
            everything = found
            active = shown.indexOf(all.front).coerceAtLeast(0)
            tabs = parts.map { Book.Tab(it.name, colour(bytes, it.place)) }
        } catch (e: RuntimeException) {
            throw IOException("Damaged document", e)
        }
    }

    @Synchronized
    private fun bytes(): Bytes = kept.get() ?: Unlocking.open(stream(file)).also { kept = SoftReference(it) }

    /** The colour of the tab stands near the end of its sheet. */
    private fun colour(b: Bytes, place: Int): Int? {
        if (place < 0) return null
        val records = Records(b, place)
        var depth = 0
        var seen = 0
        while (seen++ < MOST_CELLS * 2) {
            val r = records.next() ?: return null
            when (r.id) {
                Records.BOF -> depth++
                Records.EOF -> if (--depth <= 0) return null
                0x862 -> if (r.body.size >= 20) return all.colour(r.body.i32(16) and 0x7F)
            }
        }
        return null
    }

    override fun load(tab: Int): Sheet = try {
        read(parts[tab], true)
    } catch (e: RuntimeException) {
        throw IOException("Damaged document", e)
    } catch (e: StackOverflowError) {
        throw IOException("Damaged document", e)
    }

    /** @param whole also with what lies over the cells */
    private fun read(part: Part, whole: Boolean): Sheet {
        val sheets = sheets(part)
        val compute = Compute(all.byName, all.since1904, sheet = sheets)
        val reader = OldSheet(all, bytes(), part.name, References(all.byName, compute, sheets), compute, whole) { n -> all.picture(bytes(), n) }
        return if (part.kind == 2) reader.chart(part.place) else reader.read(part.place)
    }

    /** Finds sheets by their names, each of which is read only once. Null stands for [own]. */
    private fun sheets(own: Part?): (String?) -> Sheet? {
        val known = HashMap<String?, Sheet?>()
        return { name -> synchronized(known) { known.getOrPut(name?.lowercase()) { everything.firstOrNull { it.kind == 0 && (name == null && it === own || it.name.equals(name, ignoreCase = true)) }?.let { runCatching { read(it, false) }.getOrNull() } } } }
    }

    companion object {
        private const val MODULE = -1
        private const val MOST_TABS = 500
        internal const val MOST_CELLS = 1_000_000

        /** The extensions, with the type that other apps know them by. */
        val TYPES = mapOf("xls" to "application/vnd.ms-excel", "xlt" to "application/vnd.ms-excel", "xla" to "application/vnd.ms-excel")

        private fun stream(file: File): Bytes {
            val head = ByteArray(4)
            file.inputStream().use { it.read(head) }
            val first = Bytes(head)
            // Some programs write the workbook without the small file system around it.
            if (first.u16(0) == Records.BOF) return Bytes(if (file.length() > 100L * 1024 * 1024) throw IOException("The document is too large") else file.readBytes())
            if (first.u16(0) in OLD) throw OldBookTooOld()
            CompoundFile(file).use { f ->
                val b = f.stream("Workbook") ?: f.stream("Book") ?: throw if (f.stream("EncryptedPackage") != null) OldBookLocked() else IOException("No workbook")
                if (b.size < 8) throw IOException("Damaged document")
                if (b.u16(0) in OLD) throw OldBookTooOld()
                if (b.u16(0) != Records.BOF) throw IOException("No workbook")
                return b
            }
        }

        /** How the books of Excel 2, 3 and 4 begin. */
        private val OLD = setOf(0x009, 0x209, 0x409)

        /** Whether [file] is a workbook of the old Excel. */
        fun isOldBook(file: File): Boolean = try {
            stream(file)
            true
        } catch (_: OldBookLocked) {
            false
        } catch (_: OldBookTooOld) {
            true
        } catch (_: IOException) {
            false
        }
    }
}

/** What holds for all sheets of an old workbook: words, looks, colours and names. */
internal class OldGlobals(b: Bytes, private val locale: Locale, sheet: (Bytes, Words) -> Unit) {
    class Font(val look: Look, val rise: Int, val name: String)
    private class Name(val name: String, val formula: Bytes, val size: Int)
    private class Link(val book: Int, val first: Int, val last: Int)
    /** Another workbook, or this one, with the names that are used of it. */
    private class Other(val isThis: Boolean, val name: String, val sheets: List<String>, val names: ArrayList<String> = ArrayList())

    val isNew: Boolean
    val words: Words
    var since1904 = false
        private set
    /** The sheet that was in front, counted with the hidden ones. */
    var front = 0
        private set
    var sheets: List<String> = emptyList()
    private val fonts = ArrayList<Font>()
    private val formats = HashMap<Int, String>()
    var looks: List<Look> = emptyList()
        private set
    /** Words that cells only name by their number. */
    var texts: List<CharSequence> = emptyList()
        private set
    private var palette = NumberFormats.INDEXED
    var theme = OFFICE_2007
        private set
    private val names = ArrayList<Name>()
    /** Names of cells with the cells, for charts. */
    val byName = HashMap<String, String>()
    private val links = ArrayList<Link>()
    private val others = ArrayList<Other>()
    /** Where in the stream the pictures of all sheets are described. */
    private val pictures = ArrayList<IntRange>()
    val formulas: OldFormulas

    init {
        val records = Records(b, 0)
        val head = records.next() ?: throw IOException("Damaged document")
        isNew = head.body.u16(0) >= 0x600
        var page = 1252
        val frames = ArrayList<Bytes>()
        val more = HashMap<Int, Bytes>()
        val themes = ArrayList<Bytes>()
        var shared: Record? = null
        val rest = ArrayList<Record>()
        while (true) {
            val r = records.next() ?: break
            if (r.id == Records.EOF) break
            when (r.id) {
                0x42 -> page = r.body.u16(0)
                0x92 -> palette = List(64) { i -> if (i < 8 || 2 + (i - 8) * 4 + 3 > r.body.size || i - 8 >= r.body.u16(0)) NumberFormats.INDEXED[i] else rgb(r.body.i32(2 + (i - 8) * 4)) }
                0x22 -> since1904 = r.body.u16(0) != 0
                0x3D -> front = r.body.u16(10)
                0xE0 -> if (frames.size < 65_536) frames += r.body
                0x87D -> if (r.body.size > 20) more[r.body.u16(14)] = r.body
                0x896 -> r.parts.forEachIndexed { i, p -> if (p.size > 16 || i > 0) themes += if (i == 0) p.from(16) else p }
                0x87F -> if (themes.isNotEmpty() && r.body.size > 12) themes += r.body.from(12)
                0xFC -> shared = r
                0xEB -> r.parts.forEach { pictures += it.start until it.start + it.size }
                0x31, 0x41E, 0x85, 0x18, 0x17, 0x1AE, 0x23 -> rest += r
            }
        }
        words = Words(isNew, Words.letters(page))
        for (r in rest) when (r.id) {
            0x31 -> fonts += font(r.body)
            // Some programs write one of these wrongly, which is no reason to refuse the rest.
            0x41E -> runCatching { formats[r.body.u16(0)] = words.read(r.body, 2, isNew).first }
            0x85 -> sheet(r.body, words)
            0x17 -> link(r.body)
            0x1AE -> others += other(r.body)
            0x23 -> others.lastOrNull()?.names?.add(runCatching { words.read(r.body, 6, false).first }.getOrDefault(""))
            0x18 -> runCatching { name(r.body) }.getOrNull().let { names += it ?: Name("", Bytes(ByteArray(0)), 0) }
        }
        theme(themes)
        looks = frames.mapIndexed { i, f -> runCatching { look(f, more[i]) }.getOrDefault(Look()) }
        texts = shared?.let { runCatching { texts(Pieces(it.parts)) }.getOrNull() }.orEmpty()
        formulas = OldFormulas(words, ::on, ::named)
    }

    /** What can only be known when all sheets have their names. */
    fun settle() {
        for (n in names.take(20_000)) if (n.size > 0 && n.name.isNotEmpty()) formulas.text(n.formula, n.size)?.let { byName.putIfAbsent(n.name.lowercase(), it) }
    }

    private fun rgb(v: Int) = Styles.BLACK or (v and 0xFF shl 16) or (v and 0xFF00) or (v shr 16 and 0xFF)

    /** A colour by its number, or null for the usual one. */
    fun colour(number: Int): Int? = palette.getOrNull(number)

    /** Pixels of a digit in the usual letters. */
    val digit by lazy { fonts.firstOrNull()?.let { Styles.digit(it.name, it.look.size) } ?: 7 }

    /** Letters by the number that records have for them: there is no fourth one. */
    fun font(number: Int): Font? = fonts.getOrNull(if (number > 4) number - 1 else number)

    private fun font(b: Bytes): Font {
        val flags = b.u16(2)
        val name = words.read(b, 14, false).first
        return Font(
            Look(b.u16(6) >= 600, flags and 2 != 0, b.u8(10) != 0, flags and 8 != 0, (b.u16(0) / 20f).coerceIn(4f, 200f), Styles.kind(name), letters(b.u16(4))),
            when (b.u16(8)) { 1 -> 1; 2 -> -1; else -> 0 }, name,
        )
    }

    /** Black letters are written in the usual colour, which is another one on a dark ground. */
    private fun letters(number: Int) = colour(number)?.takeIf { it != Styles.BLACK }

    fun format(id: Int) = (if (id == 14 || id == 22) null else formats[id]) ?: NumberFormats.builtIn(id, locale) ?: NumberFormats.GENERAL

    fun edge(kind: Int, colour: Int) = Styles.edge(LINES.getOrNull(kind), colour(colour)?.takeIf { it != Styles.BLACK })
    fun ground(pattern: Int, front: Int, back: Int) = Styles.pattern(PATTERNS.getOrNull(pattern), colour(front) ?: Styles.BLACK.takeIf { pattern == 1 && front == 64 }, colour(back))

    private fun look(b: Bytes, more: Bytes?): Look {
        val font = font(b.u16(0))?.look ?: Look()
        val align = b.u8(6)
        val across = align and 7
        var l = font.copy(
            format = format(b.u16(2)), wrap = align and 8 != 0 || across == 5 || across == 7,
            side = when (across) { 1, 4, 5, 7 -> Side.LEFT; 2, 6 -> Side.CENTRE; 3 -> Side.RIGHT; else -> Side.USUAL }, across = across == 6,
            level = when (align shr 4 and 7) { 0, 3, 4 -> Level.TOP; 1 -> Level.MIDDLE; else -> Level.BOTTOM },
        )
        if (isNew) {
            val a = b.i32(10)
            val c = b.i32(14)
            val g = b.u16(18)
            val slanted = edge(c shr 21 and 0xF, c shr 14 and 0x7F)
            l = l.copy(
                turn = Styles.turn(b.u8(7)), indent = b.u8(8) and 0xF, shrink = b.u8(8) and 0x10 != 0,
                left = edge(a and 0xF, a shr 16 and 0x7F), right = edge(a shr 4 and 0xF, a shr 23 and 0x7F), top = edge(a shr 8 and 0xF, c and 0x7F), bottom = edge(a shr 12 and 0xF, c shr 7 and 0x7F),
                falling = slanted.takeIf { a shr 30 and 1 != 0 }, rising = slanted.takeIf { a shr 31 and 1 != 0 }, fill = ground(c ushr 26, g and 0x7F, g shr 7 and 0x7F),
            )
            if (more != null) l = runCatching { change(l, more) }.getOrDefault(l)
        } else {
            val g = b.i32(8)
            val e = b.i32(12)
            l = l.copy(
                turn = when (b.u8(7) and 3) { 1 -> Look.STACKED; 2 -> 90; 3 -> -90; else -> 0 }, fill = ground(g shr 16 and 0x3F, g and 0x7F, g shr 7 and 0x7F),
                bottom = edge(g shr 22 and 7, g ushr 25), top = edge(e and 7, e shr 9 and 0x7F), left = edge(e shr 3 and 7, e shr 16 and 0x7F), right = edge(e shr 6 and 7, e shr 23 and 0x7F),
            )
        }
        return l
    }

    /** What Excel since 2007 has added, above all colours that the old ones do not have. */
    private fun change(look: Look, b: Bytes): Look {
        var l = look
        var at = 20
        repeat(b.u16(18).coerceAtMost(30)) {
            val type = b.u16(at)
            val size = b.u16(at + 2)
            val p = b.part(at + 4, size - 4)
            fun line(e: Edge?) = full(p).let { c -> if (c == null) e else e?.copy(colour = c.takeIf { it != Styles.BLACK }) }
            when (type) {
                4 -> full(p)?.let { l = l.copy(fill = if (l.fill == null) null else it) }
                6 -> { val n = p.i32(44); if (n in 1..64) { val stops = List(n) { i -> full(p.from(48 + i * 22), true) }; val a = stops.first(); val z = stops.last(); if (a != null && z != null) l = l.copy(fill = Styles.mix(a, z, 0.5f)) } }
                7 -> l = l.copy(top = line(l.top)); 8 -> l = l.copy(bottom = line(l.bottom)); 9 -> l = l.copy(left = line(l.left)); 10 -> l = l.copy(right = line(l.right))
                11 -> l = l.copy(rising = line(l.rising), falling = line(l.falling))
                13 -> full(p)?.let { l = l.copy(colour = it.takeIf { c -> c != Styles.BLACK }) }
                15 -> l = l.copy(indent = p.u16(0).coerceIn(0, 50))
            }
            at += size.coerceAtLeast(4)
        }
        return l
    }

    /** A colour that may be one of the theme. In [stops] it is written a little otherwise. */
    fun full(b: Bytes, stops: Boolean = false): Int? {
        val tint = if (stops) b.f64(14).toFloat() else b.s16(2) / 32767f
        val value = if (stops) 2 else 4
        val c = when (b.u16(0)) {
            1 -> colour(b.i32(value) and 0x7F)
            2 -> rgb(b.i32(value))
            3 -> b.i32(value).let { theme.getOrNull(if (it in 0..3) it xor 1 else it) }
            else -> null
        } ?: return null
        return Styles.tinted(c, if (tint.isFinite()) tint.coerceIn(-1f, 1f) else 0f)
    }

    /** The colours of the theme are in a small file of the new kind. */
    private fun theme(parts: List<Bytes>) {
        if (parts.isEmpty()) return
        runCatching {
            val whole = ByteArrayOutputStream().also { out -> parts.forEach { out.write(it.data, it.start, it.size) } }.toByteArray()
            ZipInputStream(whole.inputStream()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name.endsWith("theme1.xml")) { theme = Styles.theme(XmlScanner(zip.upTo(5 * 1024 * 1024)?.inputStream() ?: break)); break }
                }
            }
        }
    }

    private fun texts(p: Pieces): List<CharSequence> {
        p.i32()
        val count = p.i32()
        val all = ArrayList<CharSequence>()
        try {
            while (all.size < count && p.hasMore) all += text(p, p.u16())
        } catch (_: IOException) {
            // A list that is cut off still has words for the first cells.
        }
        return all
    }

    /** A text with runs of other letters. */
    fun text(p: Pieces, length: Int): CharSequence {
        val flags = p.u8()
        val runs = if (flags and 8 != 0) p.u16() else 0
        val extra = if (flags and 4 != 0) p.i32() else 0
        val s = p.letters(length, flags and 1 != 0)
        val found = List(runs) { p.u16() to p.u16() }
        if (extra != 0) p.skip(extra)
        return rich(s, found)
    }

    fun rich(s: String, runs: List<Pair<Int, Int>>): CharSequence {
        val made = runs.filter { it.first < s.length }.mapNotNull { (at, n) -> font(n)?.let { f -> f.look.run { Rich.Run(at, bold, italic, underline, strike, size, font, colour, f.rise) } } }
        return if (made.isEmpty()) s else Rich(s, made)
    }

    // ---- Names --------------------------------------------------------------------------------

    private fun name(b: Bytes): Name {
        val length = b.u8(3)
        val (name, next) = words.plain(b, 14, length)
        val own = if (b.u16(0) and 0x20 != 0) BUILT_IN.getOrNull(name.firstOrNull()?.code ?: -1)?.let { "_xlnm.$it" } ?: name else name
        return Name(own, Bytes(b.from(next).copy()), minOf(b.u16(4), b.size - next))
    }

    private fun link(b: Bytes) {
        if (isNew) for (i in 0 until minOf(b.u16(0), (b.size - 2) / 6)) links += Link(b.u16(2 + i * 6), b.s16(4 + i * 6), b.s16(6 + i * 6))
        else {
            // One record for each sheet: the letter before the name says whether it is of this workbook.
            val name = runCatching { words.plain(b, 1, minOf(b.u8(0) + if (b.size > 1 && b.u8(1) == 3) 1 else 0, b.size - 1)).first }.getOrDefault("")
            others += Other(name.startsWith('\u0003') || name.startsWith('\u0002'), "", listOf(name.dropWhile { it < ' ' }.substringAfterLast('\u0003')))
        }
    }

    private fun other(b: Bytes): Other {
        val sign = b.u16(2)
        if (sign == 0x401 || sign == 0x3A01) return Other(sign == 0x401, "", emptyList())
        return runCatching {
            var (name, at) = words.read(b, 2, true)
            val sheets = List(minOf(b.u16(0), 256)) { words.read(b, at, true).let { (s, next) -> at = next; s } }
            Other(false, name.dropWhile { it < ' ' }.substringAfterLast('\u0003').substringAfterLast('/').substringAfterLast('\\'), sheets)
        }.getOrDefault(Other(false, "", emptyList()))
    }

    /** The sheets that a place in a formula is on. */
    private fun on(b: Bytes, at: Int): String? {
        val first: String?
        val last: String?
        var book = ""
        if (isNew) {
            val link = links.getOrNull(b.u16(at)) ?: return null
            val o = others.getOrNull(link.book)
            if (o != null && !o.isThis) { book = "[${o.name}]"; first = o.sheets.getOrNull(link.first); last = o.sheets.getOrNull(link.last) } else { first = sheets.getOrNull(link.first); last = sheets.getOrNull(link.last) }
        } else {
            val n = b.s16(at)
            if (n < 0) { first = sheets.getOrNull(b.s16(at + 10)); last = sheets.getOrNull(b.s16(at + 12)) } else { first = others.getOrNull(n - 1)?.sheets?.firstOrNull(); last = first }
        }
        if (first == null) return "#REF!"
        val name = book + first + if (last != null && last != first) ":$last" else ""
        return (if (PLAIN.matches(name)) name else "'" + name.replace("'", "''") + "'") + "!"
    }

    private fun named(link: Int?, number: Int): String? {
        if (link == null) return names.getOrNull(number - 1)?.name?.ifEmpty { null }
        val o = if (isNew) links.getOrNull(link)?.let { others.getOrNull(it.book) } else others.getOrNull(Math.abs(link) - 1)
        return if (o == null || o.isThis) names.getOrNull(number - 1)?.name?.ifEmpty { null } else o.names.getOrNull(number - 1)?.ifEmpty { null }
    }

    // ---- Pictures -----------------------------------------------------------------------------

    /** The bytes of the picture that shapes call [n], counted from 1. [b] is the file, which the places in this one are in. */
    fun picture(b: Bytes, n: Int): OldPicture? {
        val whole = ByteArrayOutputStream()
        for (p in pictures) whole.write(b.data, p.first, p.last - p.first + 1)
        return Drawings.pictures(Bytes(whole.toByteArray())) { null }.getOrNull(n - 1)?.invoke()
    }

    companion object {
        private val PLAIN = Regex("""[\p{L}_][\p{L}\d_.]*""")
        private val LINES = listOf("none", "thin", "medium", "dashed", "dotted", "thick", "double", "hair", "mediumDashed", "dashDot", "mediumDashDot", "dashDotDot", "mediumDashDotDot", "slantDashDot")
        private val PATTERNS = listOf("none", "solid", "mediumGray", "darkGray", "lightGray", "darkHorizontal", "darkVertical", "darkDown", "darkUp", "darkGrid", "darkTrellis", "lightHorizontal", "lightVertical", "lightDown", "lightUp", "lightGrid", "lightTrellis", "gray125", "gray0625")
        private val BUILT_IN = listOf("Consolidate_Area", "Auto_Open", "Auto_Close", "Extract", "Database", "Criteria", "Print_Area", "Print_Titles", "Recorder", "Data_Form", "Auto_Activate", "Auto_Deactivate", "Sheet_Title", "_FilterDatabase")
        /** The colours of the theme that a workbook has if it does not bring its own. */
        private val OFFICE_2007 = listOf(0x000000, 0xFFFFFF, 0x1F497D, 0xEEECE1, 0x4F81BD, 0xC0504D, 0x9BBB59, 0x8064A2, 0x4BACC6, 0xF79646, 0x0000FF, 0x800080).map { it or Styles.BLACK }
    }
}
