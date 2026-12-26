package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import java.util.Locale
import kotlin.math.hypot

/** Adds fonts and drawing operators to a page. Use inside one [PdfSession.edit] step. */
internal class ContentWriter(private val pdf: PDFDocument, private val pageObject: PDFObject) {

    private val ops = StringBuilder()
    private val fontNames = HashMap<Font, String>()
    private val shared = HashMap<String, String>()
    /** What the glyphs written with each font resource stand for. */
    private val meanings = HashMap<String, HashMap<Int, String>>()

    /**
     * Makes [font] available on the page and returns its resource name.
     * Returns null when the font program cannot be embedded in a form other readers accept.
     * @param letters letters by glyph, so that the text can be found and copied even if the font cannot tell
     * @param called name of a bundled font; MuPDF would write the first letters of its path into the document
     */
    fun tryFont(font: Font, sharedObject: PDFObject? = null, letters: Map<Int, String> = emptyMap(), called: String? = null): String? {
        fontNames[font]?.let { return it }
        val fonts = resourceDictionary("Font")
        val ref = sharedObject ?: runCatching { pdf.addFont(font) }.getOrNull() ?: return null
        val descriptor = ref.get("DescendantFonts").get(0).get("FontDescriptor")
        if (called != null) {
            val plain = pdf.newName(called)
            ref.put("BaseFont", plain)
            ref.get("DescendantFonts").get(0).put("BaseFont", plain)
            descriptor.put("FontName", plain)
        }
        // A Type 1 program inside a CID font is not valid PDF.
        if (descriptor.get("FontFile2").isNull && descriptor.get("FontFile3").isNull) return null
        val name = freeNames.next()
        fonts.put(name, ref)
        fontNames[font] = name
        if (letters.isNotEmpty()) meanings[name] = HashMap(letters)
        return name
    }

    /** Makes a font that is already in the document available on the page as it is, and returns its resource name. */
    fun share(reference: PDFObject): String = shared.getOrPut(reference.toString()) {
        freeNames.next().also { resourceDictionary("Font").put(it, reference) }
    }

    /** Notes that [glyph] of the font [name] was written for [letters], which are several in a ligature. */
    fun means(name: String, glyph: Int, letters: String) {
        meanings.getOrPut(name) { HashMap() }[glyph] = letters
    }

    /**
     * Writes glyphs at [origin] (baseline, page space) running along [direction].
     * @param stretch horizontal scale, 1 = natural width
     * @param gaps room to add after each glyph
     * @param continues whether this belongs to the text written just before; readers tell words apart by that
     * @param narrow whether the font has codes of one byte instead of two
     * @param edge the line around the letters: its width for each point of [size], and its colour if that is another one
     */
    fun text(
        fontName: String, glyphs: IntArray, size: Float, origin: PPoint, direction: PPoint,
        toPdf: Affine, color: Int, invisible: Boolean = false, stretch: Float = 1f,
        gaps: FloatArray? = null, narrow: Boolean = false, continues: Boolean = false, edge: Pair<Float, Int?>? = null,
    ) {
        if (glyphs.isEmpty()) return
        // Text space has y up, page space has y down, so "up" is the direction turned by -90 degrees.
        val m = Affine(direction.x, direction.y, direction.y, -direction.x, origin.x, origin.y).then(toPdf)
        if (continues && ops.endsWith(END)) ops.setLength(ops.length - END.length) else ops.append("q BT 0 Tc 0 Tw 0 Ts 100 Tz")
        ops.append(" /").append(fontName).append(' ').num(size).append("Tf ")
        if (invisible) {
            ops.append("3 Tr ")
        } else {
            color.toRgbFloats().forEach { ops.num(it) }
            ops.append("rg ")
            if (edge != null) {
                (edge.second ?: color).toRgbFloats().forEach { ops.num(it) }
                ops.append("RG ").num(edge.first * size * hypot(m.a, m.b)).append("w 2 Tr ")
            } else ops.append("0 Tr ")
        }
        if (stretch != 1f) ops.num(stretch * 100).append("Tz ")
        listOf(m.a, m.b, m.c, m.d, m.e, m.f).forEach { ops.num(it) }
        ops.append("Tm ")
        val spread = gaps != null && gaps.any { it != 0f }
        ops.append(if (spread) "[<" else "<")
        glyphs.forEachIndexed { i, glyph ->
            ops.append(if (narrow) String.format(Locale.ROOT, "%02X", glyph and 0xFF) else String.format(Locale.ROOT, "%04X", glyph and 0xFFFF))
            if (spread && gaps!![i] != 0f && i < glyphs.lastIndex) ops.append("> ").num(-gaps[i] / size * 1000).append('<')
        }
        ops.append(if (spread) ">] TJ" else "> Tj").append(END)
    }

    /** Fills the area between [corners], given in page space. */
    fun area(corners: List<PPoint>, toPdf: Affine, color: Int) {
        ops.append("q ")
        color.toRgbFloats().forEach { ops.num(it) }
        ops.append("rg ")
        corners.map(toPdf::apply).forEachIndexed { i, p -> ops.num(p.x).num(p.y).append(if (i == 0) "m " else "l ") }
        ops.append("h f Q\n")
    }

    /** Puts everything written so far at [slot], in the page's content stream or in that of a drawing within it. */
    fun commitAt(slot: ContentStream.Slot) {
        val stream = slot.bytes
        if (ops.isEmpty()) return
        explainFonts()
        val body = StringBuilder()
        if (slot.resume != null) {
            // Leave the running text object, draw, and enter a new one where the old one stood.
            body.append("\nET\n").append(ops).append("BT ")
            slot.resume.run { listOf(a, b, c, d, e, f) }.forEach { body.num(it) }
            body.append("Tm\n")
            // The next text goes on where the last one ended, which only this can tell without moving the line.
            if (slot.step != 0f) body.append('[').num(slot.step).append("] TJ\n")
        } else {
            body.append('\n').append(ops)
        }
        val out = Buffer()
        out.writeBytesFrom(stream, 0, slot.offset)
        out.writeBytes(body.toString().toByteArray(Charsets.ISO_8859_1))
        out.writeBytesFrom(stream, slot.offset, stream.size - slot.offset)
        if (slot.path.isEmpty()) pageObject.put("Contents", pdf.addStream(out))
        else {
            // The drawing may stand on other pages too, so this page gets one of its own.
            val old = pageObject.getInheritable("Resources")
            pageObject.put("Resources", changed(old, slot.path, out, old.get("Font")))
        }
        ops.clear()
    }

    /** A copy of [resources] in which the drawing at the end of [path] has the content [stream] and knows the new [fonts]. */
    private fun changed(resources: PDFObject, path: List<String>, stream: Buffer, fonts: PDFObject): PDFObject {
        val drawings = pdf.copy(resources.get("XObject"))
        val old = drawings.get(path[0])
        val form = pdf.addStream(if (path.size == 1) stream else Buffer().also { it.writeBytes(old.readStream()) })
        for (key in old.keys()) if (key !in PACKING) form.put(key, old.get(key))
        form.put("Resources", if (path.size > 1) changed(old.get("Resources"), path.drop(1), stream, fonts) else pdf.copy(old.get("Resources")).also { own ->
            val known = pdf.copy(own.get("Font"))
            for (name in fontNames.values + shared.values) known.put(name, fonts.get(name))
            own.put("Font", known)
        })
        drawings.put(path[0], form)
        return pdf.copy(resources).also { it.put("XObject", drawings) }
    }

    /** Names no font has yet, neither on the page nor in a drawing within it. */
    private val freeNames by lazy {
        val taken = pageObject.getInheritable("Resources").withForms().flatMapTo(HashSet()) { it.get("Font").keys() }
        generateSequence(1) { it + 1 }.map { "FDP$it" }.filter { it !in taken }.iterator()
    }

    /** Appends everything written so far to the page. */
    fun commit() {
        if (ops.isEmpty()) return
        explainFonts()
        val old = pageObject.get("Contents")
        val contents = pdf.newArray()
        // Old content may leave its graphics state changed; q/Q shields what is added after it.
        contents.append(pdf.addStream("q\n"))
        when {
            old.isArray -> for (i in 0 until old.size()) contents.append(old.get(i))
            !old.isNull -> contents.append(old)
        }
        contents.append(pdf.addStream("\nQ\n$ops"))
        pageObject.put("Contents", contents)
        ops.clear()
    }

    /**
     * Completes the table that turns glyphs back into letters. MuPDF takes it from the font program, which may
     * not have one, and cuts off the codes of letters above U+FFFF, which is where the letters of formulas are.
     */
    private fun explainFonts() {
        val fonts = resourceDictionary("Font")
        for ((name, letters) in meanings) {
            val old = fonts.get(name)
            val text = old.get("ToUnicode").let { if (it.isStream) String(it.readStream(), Charsets.ISO_8859_1) else "" }
            val table = UnicodeTable.read(text)
            if (UnicodeTable.isSound(text) && letters.all { (glyph, c) -> table[glyph] == c }) continue
            // A new object, because MuPDF goes on using what it has read from the old one.
            val font = pdf.newDictionary()
            listOf("Type", "Subtype", "BaseFont", "Encoding", "DescendantFonts").forEach { font.put(it, old.get(it)) }
            font.put("ToUnicode", pdf.addStream(UnicodeTable.write(table + letters)))
            fonts.put(name, pdf.addIndirect(font))
        }
        meanings.clear()
    }

    private fun resourceDictionary(kind: String): PDFObject {
        var resources = pageObject.getInheritable("Resources")
        if (!resources.isDictionary) {
            resources = pdf.newDictionary()
            pageObject.put("Resources", resources)
            resources = pageObject.get("Resources")
        }
        if (!resources.get(kind).isDictionary) resources.put(kind, pdf.newDictionary())
        return resources.get(kind)
    }

    companion object {
        private const val END = " ET Q\n"
        /** How a stream is stored, which is not the same for a new one. */
        val PACKING = setOf("Length", "Filter", "DecodeParms")
    }

    private fun StringBuilder.num(v: Float): StringBuilder {
        val s = String.format(Locale.ROOT, "%.4f", v).trimEnd('0').trimEnd('.')
        return append(if (s == "-0" || s.isEmpty()) "0" else s).append(' ')
    }
}

/** The ToUnicode table of a font that is written with glyph numbers. */
internal object UnicodeTable {
    private val RANGE = Regex("""<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>""")
    private val SINGLE = Regex("""<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>""")
    private val BLOCK = Regex("""beginbf(char|range)(.*?)endbf""", RegexOption.DOT_MATCHES_ALL)

    /** False when letters are written the way only MuPDF does, which other readers take for something else. */
    fun isSound(table: String) = !Regex("<[0-9a-fA-F]{5}>").containsMatchIn(table)

    /** Reads what MuPDF and [write] produce; letters by glyph. */
    fun read(table: String): Map<Int, String> {
        val result = HashMap<Int, String>()
        for (block in BLOCK.findAll(table)) {
            val body = block.groupValues[2]
            if (block.groupValues[1] == "char") {
                SINGLE.findAll(body).forEach { m -> letter(m.groupValues[2])?.let { result[m.groupValues[1].toInt(16)] = it } }
            } else {
                RANGE.findAll(body).forEach { m ->
                    val first = m.groupValues[1].toInt(16)
                    val c = letter(m.groupValues[3]) ?: return@forEach
                    val last = c.codePointBefore(c.length)
                    val before = c.dropLast(Character.charCount(last))
                    for (glyph in first..m.groupValues[2].toInt(16)) result[glyph] = before + String(Character.toChars(last + glyph - first))
                }
            }
        }
        return result
    }

    /** MuPDF writes letters above U+FFFF with five digits, the standard wants two times four. */
    private fun letter(hex: String): String? = when {
        hex.length <= 5 -> String(Character.toChars(hex.toInt(16)))
        hex.length % 4 == 0 -> hex.chunked(4).map { it.toInt(16).toChar() }.joinToString("")
        else -> null
    }

    fun write(letters: Map<Int, String>): String = buildString {
        append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n")
        append("/CIDSystemInfo <</Registry(Adobe)/Ordering(UCS)/Supplement 0>> def\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n")
        append("1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n")
        letters.entries.filter { it.key in 0..0xFFFF && it.value.any { c -> c.code > 0 } }.sortedBy { it.key }.chunked(100).forEach { part ->
            append(part.size).append(" beginbfchar\n")
            for ((glyph, c) in part) {
                append(String.format(Locale.ROOT, "<%04X> <", glyph))
                c.forEach { append(String.format(Locale.ROOT, "%04X", it.code)) }
                append(">\n")
            }
            append("endbfchar\n")
        }
        append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
    }
}

/**
 * Stores [value] as an object of its own and returns the reference to it. Use this instead of
 * PDFDocument.addObject, whose Java binding returns the wrong object and corrupts memory (MuPDF 1.28).
 */
internal fun PDFDocument.addIndirect(value: PDFObject): PDFObject = createObject().also { it.writeObject(value) }

/**
 * Adds [item] to the end of an array. Use this instead of PDFObject.push(PDFObject), whose Java
 * binding releases the item once too often and corrupts memory (MuPDF 1.28).
 */
internal fun PDFObject.append(item: PDFObject) = put(size(), item)
