package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.LinkDestination
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Rect
import java.io.File

/** Page-level changes: order, rotation, insertion, merging, and the invisible OCR text layer. */
class PageEditor internal constructor(private val session: PdfSession) {

    fun delete(pages: Collection<Int>) {
        val doomed = pages.toSet()
        require(doomed.size < session.pageCount) { "A document needs at least one page" }
        reorder((0 until session.pageCount).filter { it !in doomed }, "Delete pages")
    }

    fun move(from: Int, to: Int) {
        if (from == to) return
        val order = (0 until session.pageCount).toMutableList()
        order.add(to, order.removeAt(from))
        reorder(order, "Move page")
    }

    private fun reorder(order: List<Int>, label: String) {
        session.dropCaches()
        session.edit(label) { it.rearrangePages(order.toIntArray()) }
    }

    fun rotate(pages: Collection<Int>, degrees: Int) {
        session.edit("Rotate pages") { pdf ->
            pages.forEach { i ->
                val obj = pdf.findPage(i)
                val now = obj.getInheritable("Rotate").let { if (it.isNumber) it.asInteger() else 0 }
                obj.put("Rotate", Math.floorMod(now + degrees, 360))
            }
        }
        session.dropCaches()
    }

    fun insertBlank(at: Int) {
        val like = session.pageSizes().let { it[(at - 1).coerceIn(it.indices)] }
        session.edit("Insert page") { pdf ->
            pdf.insertPage(at, pdf.addPage(Rect(0f, 0f, like.width, like.height), 0, pdf.newDictionary(), ""))
        }
        session.dropCaches()
    }

    fun duplicate(page: Int) {
        session.edit("Duplicate page") { pdf ->
            val source = pdf.findPage(page)
            val copy = pdf.newDictionary()
            listOf("Type", "Contents", "UserUnit").forEach { k -> source.get(k).let { if (!it.isNull) copy.put(k, it) } }
            listOf("Resources", "MediaBox", "CropBox", "Rotate").forEach { k ->
                source.getInheritable(k).let { if (!it.isNull) copy.put(k, it) }
            }
            pdf.insertPage(page + 1, pdf.addIndirect(copy))
        }
        session.dropCaches()
    }

    /** Adds every image (JPEG or PNG file contents) as an A4-sized page of its own. */
    fun insertImages(at: Int, images: List<ByteArray>) {
        session.edit("Insert images") { pdf ->
            images.forEachIndexed { i, bytes -> pdf.insertPage(at + i, imagePage(pdf, bytes)) }
        }
        session.dropCaches()
    }

    /**
     * Inserts all pages of another PDF. Its annotations and form values become part of the page
     * image, since field names of two documents could clash; links keep working.
     */
    fun insertDocument(at: Int, file: File, password: String? = null): Int {
        open(file, password, session.fonts).use { other ->
            val source = checkNotNull(other.pdf) { "Not a PDF" }
            source.bake(true, true)
            val count = other.pageCount
            val links = (0 until count).map(other::links)
            // Copied pages bring their own fonts and pictures, which MuPDF never uses again.
            session.edit("Insert document", reuses = false) { pdf ->
                val map = pdf.newPDFGraftMap()
                repeat(count) { map.graftPage(at + it, source, it) }
                links.forEachIndexed { i, pageLinks ->
                    if (pageLinks.isEmpty()) return@forEachIndexed
                    val page = pdf.loadPage(at + i)
                    pageLinks.forEach { link ->
                        when (val t = link.target) {
                            is LinkTarget.External -> page.createLink(link.rect.toFitz(), t.uri)
                            is LinkTarget.Internal ->
                                page.createLink(link.rect.toFitz(), LinkDestination.XYZ(0, at + t.page, 0f, t.y ?: 0f))
                        }
                    }
                    page.destroy()
                }
            }
            session.dropCaches()
            return count
        }
    }

    /** Adds recognised words as invisible text, which makes a scan searchable and selectable. */
    fun addTextLayer(layers: Map<Int, List<OcrWord>>) {
        val path = session.fonts.fontPath(FontFamily.SANS, bold = false, italic = false)
        val font = Font(path)
        session.edit("Recognise text") { pdf ->
            var shared: PDFObject? = null
            layers.forEach { (index, words) ->
                if (words.isEmpty()) return@forEach
                val fontObject = shared ?: pdf.addFont(font).also { shared = it }
                val page = session.pdfPage(index)
                val writer = ContentWriter(pdf, page.`object`)
                val name = checkNotNull(writer.tryFont(font, fontObject, called = File(path).nameWithoutExtension)) { "Bundled font could not be embedded" }
                val toPdf = Affine.from(page.transform).inverted()
                words.forEach { word ->
                    // A trailing space keeps words apart when the text is copied.
                    val glyphs = "${word.text} ".codePoints().toArray().map(font::encodeCharacter).filter { it != 0 }
                    val size = word.rect.height * 0.85f
                    val natural = font.measure(word.text, size)
                    if (glyphs.size > 1 && natural > 0 && size > 0) {
                        writer.text(
                            name, glyphs.toIntArray(), size, PPoint(word.rect.x0, word.rect.y1 - word.rect.height * 0.2f),
                            PPoint(1f, 0f), toPdf, 0, invisible = true, stretch = word.rect.width / natural,
                        )
                    }
                }
                writer.commit()
                session.reloadPage(index)
            }
        }
    }

    companion object {
        private const val A4_SHORT = 595f
        private const val A4_LONG = 842f

        private fun open(file: File, password: String?, fonts: FontProvider) = PdfSession.open(file, password, fonts)

        private fun imagePage(pdf: PDFDocument, bytes: ByteArray): PDFObject {
            val image = Image(bytes)
            val landscape = image.width > image.height
            val w = if (landscape) A4_LONG else A4_SHORT
            val h = w * image.height / image.width
            val xobjects = pdf.newDictionary().apply { put("Im0", pdf.addImage(image)) }
            val resources = pdf.newDictionary().apply { put("XObject", xobjects) }
            return pdf.addPage(Rect(0f, 0f, w, h), 0, resources, "q $w 0 0 $h 0 0 cm /Im0 Do Q")
        }

        /** Writes a new PDF with one page per image. */
        fun createFromImages(images: List<ByteArray>, destination: File) {
            require(images.isNotEmpty())
            val pdf = PDFDocument()
            try {
                images.forEach { pdf.insertPage(-1, imagePage(pdf, it)) }
                pdf.save(destination.path, "compress")
            } finally {
                pdf.destroy()
            }
        }

        /** Writes a new PDF with [count] empty A4 pages. */
        fun createBlank(destination: File, count: Int = 1) {
            val pdf = PDFDocument()
            try {
                repeat(count) { pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, A4_SHORT, A4_LONG), 0, pdf.newDictionary(), "")) }
                pdf.save(destination.path, "compress")
            } finally {
                pdf.destroy()
            }
        }
    }
}
