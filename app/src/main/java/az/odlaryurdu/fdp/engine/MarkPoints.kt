package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage

/**
 * Writes the points of marks on [page] all at once. MuPDF's own setters add them one by one and keep how the mark was before
 * each of them, for undo. That takes longer the more there are: seconds for a long stroke of the pen or a full page of text.
 */
internal class MarkPoints(private val pdf: PDFDocument, page: PDFPage) {
    private val toPdf = Affine.from(page.transform).inverted()

    fun setAreas(mark: PDFAnnotation, quads: List<PQuad>) = put(mark, "QuadPoints", numbers(quads.flatMap { listOf(it.ul, it.ur, it.ll, it.lr) }))

    fun setStrokes(mark: PDFAnnotation, strokes: List<List<PPoint>>) = put(mark, "InkList", pdf.newArray().also { all -> strokes.forEach { all.append(numbers(it)) } })

    fun setCorners(mark: PDFAnnotation, corners: List<PPoint>) = put(mark, "Vertices", numbers(corners))

    private fun numbers(points: List<PPoint>): PDFObject = pdf.newArray().also { all ->
        for (p in points) toPdf.apply(p).let { all.push(it.x); all.push(it.y) }
    }

    private fun put(mark: PDFAnnotation, key: String, points: PDFObject) {
        mark.`object`.put(key, points)
        mark.requestResynthesis()
    }
}
