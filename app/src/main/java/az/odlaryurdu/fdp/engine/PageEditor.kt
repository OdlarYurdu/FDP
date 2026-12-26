package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.Font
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
            val home = pdf.addIndirect(copy)
            // Fields of a form stay out: two with the same name would always have the same value.
            val notes = source.get("Annots").let { all -> if (all.isArray) List(all.size()) { all.get(it) } else emptyList() }
                .filter { it.isDictionary && it.get("Subtype").asName() !in setOf("Widget", "Popup") }
            if (notes.isNotEmpty()) home.put("Annots", pdf.newArray().also { all -> notes.forEach { all.append(copyOf(pdf, it, home)) } })
            pdf.insertPage(page + 1, home)
        }
        session.dropCaches()
    }

    /** An annotation like [note] for [page], which can be changed without changing [note]. */
    private fun copyOf(pdf: PDFDocument, note: PDFObject, page: PDFObject): PDFObject {
        val copy = pdf.newDictionary()
        for (key in note.keys()) if (key !in setOf("P", "Popup", "IRT", "NM", "StructParent", "AP")) copy.put(key, note.get(key))
        copy.put("P", page)
        val look = note.get("AP").get("N")
        if (look.isStream) {
            val stream = pdf.addStream(Buffer().also { it.writeBytes(look.readStream()) })
            for (key in look.keys()) if (key !in ContentWriter.PACKING) stream.put(key, look.get(key))
            copy.put("AP", pdf.newDictionary().also { it.put("N", stream) })
        }
        return pdf.addIndirect(copy)
    }

    /**
     * Inserts all pages of another PDF. Its annotations and form values become part of the page
     * image, since field names of two documents could clash; links and the table of contents keep working.
     */
    fun insertDocument(at: Int, file: File, password: String? = null): Int {
        open(file, password, session.fonts).use { other ->
            val source = checkNotNull(other.pdf) { "Not a PDF" }
            source.bake(true, true)
            val count = other.pageCount
            val links = (0 until count).map(other::links)
            val contents = runCatching { other.outline() }.getOrDefault(emptyList())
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
                addContents(pdf, contents, at, count)
            }
            session.dropCaches()
            return count
        }
    }

    /** Adds the table of [contents] of the [count] pages that are new at [at], in front of what comes after them. */
    private fun addContents(pdf: PDFDocument, contents: List<OutlineNode>, at: Int, count: Int) {
        if (contents.isEmpty()) return
        val all = pdf.outlineIterator()
        try {
            var item = all.item()
            while (item != null) {
                val page = item.uri?.let(pdf::resolveLink)?.let(pdf::pageNumberFromLocation) ?: -1
                if (page >= at + count) break
                all.next()
                item = all.item()
            }
            var depth = 0
            for (node in contents.take(MOST_CONTENTS)) {
                // Into the entry before this one, or out of as many as have come to their end.
                if (node.depth > depth) { all.prev(); all.down(); depth++ }
                while (node.depth < depth) { all.up(); all.next(); depth-- }
                all.insert(node.title, if (node.page < 0) null else pdf.formatLinkURI(LinkDestination.XYZ(0, at + node.page, 0f, node.y ?: 0f)), false)
            }
        } finally {
            all.destroy()
        }
    }

    /** Adds recognised words as invisible text, which makes a scan searchable and selectable. */
    fun addTextLayer(layers: Map<Int, List<OcrWord>>) {
        val path = session.fonts.fontPath(FontFamily.SANS, bold = false, italic = false, office = false)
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
        /** More entries than anybody reads would only take long. */
        private const val MOST_CONTENTS = 5000

        private fun open(file: File, password: String?, fonts: FontProvider) = PdfSession.open(file, password, fonts)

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
