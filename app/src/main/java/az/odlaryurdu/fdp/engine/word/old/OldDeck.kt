package az.odlaryurdu.fdp.engine.word.old

import java.io.IOException

class OldSlidesLocked : IOException("The presentation is protected with a password")

/** What PowerPoint 95 and older wrote has nothing in common with this but the name. */
class TooOldSlides : IOException("The presentation is from before PowerPoint 97")

/** A part of the document, which can have parts of its own. */
internal class Record(val type: Int, val instance: Int, val body: Bytes) {
    val parts: List<Record> by lazy(LazyThreadSafetyMode.NONE) { ArrayList<Record>().also { all -> Drawings.records(body) { type, instance, one -> all += Record(type, instance, one) } } }
    fun first(type: Int, instance: Int? = null) = parts.firstOrNull { it.type == type && (instance == null || it.instance == instance) }
    fun all(type: Int) = parts.filter { it.type == type }
}

/** How a paragraph looks. What is null is as in the level of the master that it follows. */
internal class ParagraphLook {
    var bullet: Boolean? = null
    var bulletHasFont: Boolean? = null
    var bulletHasColour: Boolean? = null
    var bulletHasSize: Boolean? = null
    var sign: Int? = null
    var bulletFont: Int? = null
    var bulletSize: Int? = null
    var bulletColour: Int? = null
    var align: Int? = null
    var line: Int? = null
    var before: Int? = null
    var after: Int? = null
    var left: Int? = null
    var indent: Int? = null
    var tab: Int? = null
    var tabs: List<Pair<Int, Int>>? = null
    var rightToLeft: Boolean? = null

    fun fill(from: ParagraphLook) {
        bullet = bullet ?: from.bullet
        bulletHasFont = bulletHasFont ?: from.bulletHasFont
        bulletHasColour = bulletHasColour ?: from.bulletHasColour
        bulletHasSize = bulletHasSize ?: from.bulletHasSize
        sign = sign ?: from.sign
        bulletFont = bulletFont ?: from.bulletFont
        bulletSize = bulletSize ?: from.bulletSize
        bulletColour = bulletColour ?: from.bulletColour
        align = align ?: from.align
        line = line ?: from.line
        before = before ?: from.before
        after = after ?: from.after
        left = left ?: from.left
        indent = indent ?: from.indent
        tab = tab ?: from.tab
        tabs = tabs ?: from.tabs
        rightToLeft = rightToLeft ?: from.rightToLeft
    }
}

/** How letters look, in the same way. */
internal class LetterLook {
    var bold: Boolean? = null
    var italic: Boolean? = null
    var underline: Boolean? = null
    var shadow: Boolean? = null
    var font: Int? = null
    var eastern: Int? = null
    var signs: Int? = null
    var size: Int? = null
    var colour: Int? = null
    var raised: Int? = null
    /** Which of the further looks belong to it that PowerPoint 2000 keeps elsewhere. */
    var further = 0

    fun fill(from: LetterLook) {
        bold = bold ?: from.bold
        italic = italic ?: from.italic
        underline = underline ?: from.underline
        shadow = shadow ?: from.shadow
        font = font ?: from.font
        eastern = eastern ?: from.eastern
        signs = signs ?: from.signs
        size = size ?: from.size
        colour = colour ?: from.colour
        raised = raised ?: from.raised
    }
}

/** Goes through bytes from the first to the last. */
internal class Reader(private val of: Bytes) {
    private var at = 0
    val hasMore get() = at < of.size
    fun u16() = of.u16(at).also { at += 2 }
    fun s16() = of.s16(at).also { at += 2 }
    fun i32() = of.i32(at).also { at += 4 }

    fun paragraph(): ParagraphLook {
        val mask = i32()
        fun has(bit: Int) = mask shr bit and 1 != 0
        return ParagraphLook().apply {
            if (mask and 0xF != 0) {
                val flags = u16()
                fun flag(bit: Int) = if (has(bit)) flags shr bit and 1 != 0 else null
                bullet = flag(0)
                bulletHasFont = flag(1)
                bulletHasColour = flag(2)
                bulletHasSize = flag(3)
            }
            if (has(7)) sign = u16()
            if (has(4)) bulletFont = u16()
            if (has(6)) bulletSize = s16()
            if (has(5)) bulletColour = i32()
            if (has(11)) align = u16()
            if (has(12)) line = s16()
            if (has(13)) before = s16()
            if (has(14)) after = s16()
            if (has(8)) left = s16()
            if (has(10)) indent = s16()
            if (has(15)) tab = u16()
            if (has(20)) tabs = tabs()
            if (has(16)) u16()
            if (mask shr 17 and 7 != 0) u16()
            if (has(21)) rightToLeft = u16() == 1
        }
    }

    fun letters(): LetterLook {
        val mask = i32()
        fun has(bit: Int) = mask shr bit and 1 != 0
        return LetterLook().apply {
            if (mask and 0xFFFF != 0) {
                val flags = u16()
                fun flag(bit: Int) = if (has(bit)) flags shr bit and 1 != 0 else null
                bold = flag(0)
                italic = flag(1)
                underline = flag(2)
                shadow = flag(4)
                further = flags shr 10 and 15
            }
            if (has(16)) font = u16()
            if (has(21)) eastern = u16()
            if (has(22)) u16()
            if (has(23)) signs = u16()
            if (has(17)) size = u16()
            if (has(18)) colour = i32()
            if (has(19)) raised = s16()
        }
    }

    fun tabs() = List(u16().coerceAtMost(64)) { u16() to u16() }
}

/** A piece of text with all that is said about it. */
internal class OldText(all: List<Record>) {
    class Link(val from: Int, val to: Int, val number: Int)

    val type = all.firstOrNull { it.type == HEAD }?.body?.i32(0) ?: OTHER
    val letters: String = all.firstOrNull { it.type == 4000 || it.type == 4008 }?.let { r ->
        if (r.type == 4000) r.body.utf16(0, r.body.size / 2) else String(r.body.copy(), Charsets.ISO_8859_1)
    }.orEmpty()

    /** Each with the number of the letter after its last one. */
    val paragraphs = ArrayList<Triple<Int, Int, ParagraphLook>>()
    val runs = ArrayList<Pair<Int, LetterLook>>()
    val ruler = arrayOfNulls<ParagraphLook>(5)
    /** Letters that stand for the number of the page, the date and so on. */
    val fields = all.filter { it.type in FIELDS && it.body.size >= 4 }.associate { it.body.i32(0) to it.type }
    val links = ArrayList<Link>()

    init {
        all.firstOrNull { it.type == 4001 }?.let { r ->
            // Some programs write less than they should: what has been read counts.
            runCatching {
                val from = Reader(r.body)
                var at = 0
                // The end of the text counts as a letter.
                while (at <= letters.length && from.hasMore) {
                    at += from.i32().also { if (it <= 0) throw IOException("Damaged document") }
                    val level = from.u16().coerceIn(0, 4)
                    paragraphs += Triple(at, level, from.paragraph())
                }
                at = 0
                while (at <= letters.length && from.hasMore) {
                    at += from.i32().also { if (it <= 0) throw IOException("Damaged document") }
                    runs += at to from.letters()
                }
            }
        }
        all.firstOrNull { it.type == 4006 }?.let { r -> runCatching { readRuler(Reader(r.body)) } }
        var number: Int? = null
        for (r in all) when (r.type) {
            4082 -> number = r.first(4083)?.body?.takeIf { it.size >= 9 && it.u8(8) == LINK }?.i32(4)
            4063 -> number?.takeIf { r.body.size >= 8 }?.let { links += Link(r.body.i32(0), r.body.i32(4), it); number = null }
        }
    }

    private fun readRuler(from: Reader) {
        val mask = from.i32()
        fun has(bit: Int) = mask shr bit and 1 != 0
        if (has(1)) from.u16()
        val tab = if (has(0)) from.u16() else null
        val tabs = if (has(2)) from.tabs() else null
        for (level in 0 until 5) ruler[level] = ParagraphLook().apply {
            this.tab = tab
            this.tabs = tabs
            if (has(3 + level)) left = from.s16()
            if (has(8 + level)) indent = from.s16()
        }
    }

    companion object {
        const val HEAD = 3999
        const val OTHER = 4
        const val NUMBER = 4056
        const val HEADER = 4089
        const val FOOTER = 4090
        val FIELDS = setOf(NUMBER, 4087, 4088, HEADER, FOOTER, 4117)
        /** To an address, and not to a program or a macro. */
        private const val LINK = 4

        /** The texts in a list of records: each begins with its kind. */
        fun split(all: List<Record>): List<List<Record>> {
            val result = ArrayList<ArrayList<Record>>()
            for (r in all) if (r.type == HEAD) result += arrayListOf(r) else result.lastOrNull()?.add(r)
            return result
        }
    }
}

/** A slide or a master. */
internal class OldSlide(val id: Int, val record: Record, val texts: List<List<Record>>) {
    private val atom = record.first(1007)?.body
    val master = atom?.i32(12) ?: 0
    private val flags = atom?.u16(20) ?: 7
    val showsMaster get() = flags and 1 != 0
    val hasColoursOfMaster get() = flags and 2 != 0
    val hasGroundOfMaster get() = flags and 4 != 0
    val isHidden = record.first(1017)?.body?.let { it.size >= 12 && it.u16(10) and 4 != 0 } == true
    val drawing = record.first(1036)?.first(0xF002)
    val colours: IntArray? = record.first(2032, 1)?.body?.takeIf { it.size >= 32 }?.let { b -> IntArray(8) { b.i32(4 * it) } }

    /** The looks of the five levels for each kind of text, only in masters. */
    val styles: Map<Int, List<Pair<ParagraphLook, LetterLook>>> = record.all(4003).associate { it.instance to OldDeck.levels(it) }
}

/** Reads a presentation of PowerPoint 97 to 2003: a list of places says where its slides are, and each save adds to it. */
internal class OldDeck(private val file: CompoundFile) {
    private val data = file.stream("PowerPoint Document") ?: throw if (file.stream("PP40") != null) TooOldSlides() else IOException("No presentation")
    private val pictureData by lazy(LazyThreadSafetyMode.NONE) { file.stream("Pictures") }
    private val places = HashMap<Int, Int>()
    private val document: Record

    init {
        val user = file.stream("Current User") ?: throw IOException("Damaged document")
        if (user.i32(12) == ENCRYPTED) throw OldSlidesLocked()
        var at = user.i32(16)
        var main: Int? = null
        val seen = HashSet<Int>()
        while (at != 0 && seen.add(at)) {
            val edit = recordAt(at, 4085).body
            if (edit.size >= 32 && edit.i32(28) != 0) throw OldSlidesLocked()
            if (main == null) main = edit.i32(16)
            val list = recordAt(edit.i32(12), 6002).body
            var i = 0
            while (i + 4 <= list.size) {
                val head = list.i32(i)
                i += 4
                // What was saved last counts.
                for (n in 0 until (head ushr 20)) {
                    if (i + 4 > list.size) break
                    places.getOrPut((head and 0xFFFFF) + n) { list.i32(i) }
                    i += 4
                }
            }
            at = edit.i32(8)
        }
        document = recordAt(places[main] ?: throw IOException("Damaged document"), 1000)
    }

    private fun recordAt(at: Int, type: Int): Record {
        val body = data.part(at + 8, data.i32(at + 4))
        if (data.u16(at + 2) != type && type != 0) throw IOException("Damaged document")
        return Record(data.u16(at + 2), data.u16(at) shr 4, body)
    }

    private val atom = document.first(1001)?.body ?: throw IOException("Damaged document")
    val width = atom.i32(0)
    val height = atom.i32(4)
    val firstNumber = atom.u16(32)

    private val environment = document.first(1010)
    val fonts: List<String> = environment?.first(2005)?.all(4023).orEmpty().map { it.body.utf16(0, minOf(32, it.body.size / 2)).substringBefore('\u0000') }
    /** For text that belongs to no master. */
    val usual: List<Pair<ParagraphLook, LetterLook>> = environment?.first(4003, OldText.OTHER)?.let(::levels).orEmpty()

    private val drawings = document.first(1035)
    /** What shapes have that say nothing else. */
    val shape: Shape? = drawings?.first(0xF000)?.let { all ->
        // Read as if it were a shape without a number.
        all.first(0xF00B)?.let { Shape(0, 0, 0, HashMap<Int, Int>().also { values -> for (n in 0 until minOf(it.instance, it.body.size / 6)) values[it.body.u16(6 * n) and 0x3FFF] = it.body.i32(6 * n + 2) }, emptyMap(), emptyMap()) }
    }
    val pictures by lazy(LazyThreadSafetyMode.NONE) {
        drawings?.let { d -> Drawings.pictures(d.body) { at -> pictureData?.takeIf { at in 0 until it.size }?.from(at) } }.orEmpty()
    }

    private fun slides(list: Int): List<OldSlide> {
        val all = document.first(4080, list)?.parts.orEmpty()
        val result = ArrayList<OldSlide>()
        var i = 0
        while (i < all.size) {
            val head = all[i++]
            if (head.type != 1011) continue
            val from = i
            while (i < all.size && all[i].type != 1011) i++
            // One slide that cannot be read must not keep the others back.
            val record = places[head.body.i32(0)]?.let { runCatching { recordAt(it, 0) }.getOrNull() }?.takeIf { it.type == 1006 || it.type == 1016 } ?: continue
            result += OldSlide(head.body.i32(12), record, OldText.split(all.subList(from, i)))
        }
        return result
    }

    val slides = slides(0)
    val masters = slides(1)

    /** Addresses by the numbers that texts name. */
    val links: Map<Int, String> = document.first(1033)?.all(4055).orEmpty().mapNotNull { r ->
        val number = r.first(4051)?.body?.i32(0) ?: return@mapNotNull null
        val address = r.first(4026, 1)?.body ?: return@mapNotNull null
        number to address.utf16(0, address.size / 2)
    }.toMap()

    /** What the feet of slides say, unless a slide has its own. */
    val foot: Record? = document.first(4057, 3)

    /** The numbers of lists that belong to the texts in the outline, by slide and kind of text. */
    val listLooks: Map<Pair<Int, Int>, Record> = document.first(2000)?.let(::newer)?.firstOrNull { it.type == 4014 }?.parts.orEmpty().let { all ->
        val result = HashMap<Pair<Int, Int>, Record>()
        for ((head, look) in all.zipWithNext()) if (head.type == 4015 && look.type == 4012 && head.body.size >= 8) result[head.body.i32(0) to head.body.i32(4)] = look
        result
    }

    companion object {
        private const val ENCRYPTED = 0xF3D1C4DF.toInt()

        /** What PowerPoint 2000 added is kept where older ones do not look. */
        fun newer(of: Record): List<Record> = of.all(5000).flatMap { it.all(5002) }
            .firstOrNull { tag -> tag.first(4026)?.body?.let { it.utf16(0, it.size / 2) } == "___PPT9" }?.first(5003)?.parts.orEmpty()

        fun levels(of: Record): List<Pair<ParagraphLook, LetterLook>> {
            val from = Reader(of.body)
            val all = ArrayList<Pair<ParagraphLook, LetterLook>>()
            runCatching {
                repeat(from.u16().coerceAtMost(5)) {
                    if (of.instance >= 5) from.u16()
                    all += from.paragraph() to from.letters()
                }
            }
            return all
        }

        /** The kinds of numbers in a text of the kind 4012, by the number that letters give: its name and where it begins. */
        fun numbers(of: Record): List<Pair<Int, Int>?> {
            val from = Reader(of.body)
            val all = ArrayList<Pair<Int, Int>?>()
            runCatching {
                while (from.hasMore && all.size < 10_000) {
                    val mask = from.i32()
                    if (mask shr 23 and 1 != 0) from.u16()
                    val has = if (mask shr 25 and 1 != 0) from.u16() != 0 else mask shr 24 and 1 != 0
                    val kind = if (mask shr 24 and 1 != 0) from.u16() to from.u16() else 3 to 1
                    val letters = from.i32()
                    if (letters shr 20 and 1 != 0) from.i32()
                    val other = from.i32()
                    for (bit in 0..2) if (other shr bit and 1 != 0) from.u16()
                    if (other shr 5 and 1 != 0) from.i32()
                    if (other shr 6 and 1 != 0) from.u16()
                    all += if (has) kind else null
                    // Texts with smart tags have a list of any length here.
                    if (other shr 9 and 1 != 0) from.i32().let { n -> repeat(n.coerceIn(0, 1000)) { from.i32() } }
                }
            }
            return all
        }
    }
}
