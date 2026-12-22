package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import java.util.Locale

/** Adds fonts and drawing operators to a page. Use inside one [PdfSession.edit] step. */
internal class ContentWriter(private val pdf: PDFDocument, private val pageObject: PDFObject) {

    private val ops = StringBuilder()
    private val fontNames = HashMap<Font, String>()

    /**
     * Makes [font] available on the page and returns its resource name.
     * Returns null when the font program cannot be embedded in a form other readers accept.
     */
    fun tryFont(font: Font, sharedObject: PDFObject? = null): String? {
        fontNames[font]?.let { return it }
        val fonts = resourceDictionary("Font")
        val ref = sharedObject ?: runCatching { pdf.addFont(font) }.getOrNull() ?: return null
        val descriptor = ref.get("DescendantFonts").get(0).get("FontDescriptor")
        // A Type 1 program inside a CID font is not valid PDF.
        if (descriptor.get("FontFile2").isNull && descriptor.get("FontFile3").isNull) return null
        val name = generateSequence(1) { it + 1 }.map { "FDP$it" }.first { fonts.get(it).isNull }
        fonts.put(name, ref)
        fontNames[font] = name
        return name
    }

    /**
     * Writes glyphs at [origin] (baseline, page space) running along [direction].
     * @param stretch horizontal scale, 1 = natural width
     */
    fun text(
        fontName: String, glyphs: IntArray, size: Float, origin: PPoint, direction: PPoint,
        toPdf: Affine, color: Int, invisible: Boolean = false, stretch: Float = 1f,
    ) {
        if (glyphs.isEmpty()) return
        // Text space has y up, page space has y down, so "up" is the direction turned by -90 degrees.
        val m = Affine(direction.x, direction.y, direction.y, -direction.x, origin.x, origin.y).then(toPdf)
        ops.append("q BT /").append(fontName).append(' ').num(size).append("Tf ")
        if (invisible) {
            ops.append("3 Tr ")
        } else {
            color.toRgbFloats().forEach { ops.num(it) }
            ops.append("rg 0 Tr ")
        }
        if (stretch != 1f) ops.num(stretch * 100).append("Tz ")
        listOf(m.a, m.b, m.c, m.d, m.e, m.f).forEach { ops.num(it) }
        ops.append("Tm <")
        glyphs.forEach { ops.append(String.format(Locale.ROOT, "%04X", it and 0xFFFF)) }
        ops.append("> Tj ET Q\n")
    }

    /** Puts everything written so far at [slot] of the page's single content stream. */
    fun commitAt(slot: ContentStream.Slot, stream: ByteArray) {
        if (ops.isEmpty()) return
        val body = StringBuilder()
        if (slot.resume != null) {
            // Leave the running text object, draw, and enter a new one where the old one stood.
            body.append("\nET\n").append(ops).append("BT ")
            slot.resume.run { listOf(a, b, c, d, e, f) }.forEach { body.num(it) }
            body.append("Tm\n")
        } else {
            body.append('\n').append(ops)
        }
        val out = Buffer()
        out.writeBytesFrom(stream, 0, slot.offset)
        out.writeBytes(body.toString().toByteArray(Charsets.ISO_8859_1))
        out.writeBytesFrom(stream, slot.offset, stream.size - slot.offset)
        pageObject.put("Contents", pdf.addStream(out))
        ops.clear()
    }

    /** Appends everything written so far to the page. */
    fun commit() {
        if (ops.isEmpty()) return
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

    private fun StringBuilder.num(v: Float): StringBuilder {
        val s = String.format(Locale.ROOT, "%.4f", v).trimEnd('0').trimEnd('.')
        return append(if (s == "-0" || s.isEmpty()) "0" else s).append(' ')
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
