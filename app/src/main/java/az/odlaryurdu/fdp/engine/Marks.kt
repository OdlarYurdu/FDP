package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage

/**
 * Links, highlights and the like that lie over text which is about to be written again. They have a place on the page and
 * know nothing of the words below them, so they are told where those have gone.
 *
 * @param L a letter
 * @param letters all letters of the page
 * @param gone those that are written again
 * @param originOf where a letter begins on the line of writing, and its size
 */
internal class Marks<L : Any>(page: PDFPage, letters: List<L>, gone: List<L>, private val placeOf: (L) -> PQuad, private val originOf: (L) -> Pair<PPoint, Float>) {

    /** Letters in a row at their new place. */
    class Row(val from: PPoint, val to: PPoint, val dir: PPoint, val size: Float)

    /** @property left what the mark covers besides the letters that go, and by which of its areas */
    private class Mark<L>(val annotation: PDFObject, val type: String, val quads: List<PQuad>, val own: Set<L>, val left: List<Pair<PQuad, List<L>>>)

    private val order = gone
    private val marks: List<Mark<L>>

    val isEmpty get() = marks.isEmpty()

    init {
        val all = page.`object`.get("Annots")
        val toPage = Affine.from(page.transform)
        val going = gone.toHashSet()
        marks = if (!all.isArray) emptyList() else (0 until all.size()).map(all::get).mapNotNull { a ->
            val type = if (a.isDictionary) a.get("Subtype").asName() else return@mapNotNull null
            if (type !in FLOWING_NOTES) return@mapNotNull null
            val quads = quadsOf(a).map { it.map(toPage::apply) }.map { (ul, ur, ll, lr) -> PQuad(ul, ur, ll, lr) }
            val under = quads.map { q -> val box = q.bounds; q to letters.filter { l -> box.contains(placeOf(l).let { p -> PPoint((p.ul.x + p.lr.x) / 2, (p.ul.y + p.lr.y) / 2) }) } }
            val own = under.flatMap { it.second }.filterTo(HashSet()) { it in going }
            if (own.isEmpty()) null else Mark(a, type, quads, own, under.map { (q, l) -> q to l.filter { it !in going } }.filter { it.second.isNotEmpty() })
        }
    }

    private fun quadsOf(a: PDFObject): List<List<PPoint>> {
        val points = a.get("QuadPoints")
        if (points.isArray && points.size() >= 8) return (0..points.size() - 8 step 8).map { i -> List(4) { PPoint(points.get(i + it * 2).asFloat(), points.get(i + it * 2 + 1).asFloat()) } }
        val r = a.get("Rect")
        if (!r.isArray || r.size() != 4) return emptyList()
        val (x0, y0, x1, y1) = List(4) { r.get(it).asFloat() }
        return listOf(listOf(PPoint(x0, y1), PPoint(x1, y1), PPoint(x0, y0), PPoint(x1, y0)))
    }

    /**
     * Puts the marks over their words again. A mark whose words are gone goes with them.
     * @param new where every letter of the new text comes from; null for new ones
     * @param rows where the letters of the new text from one to another stand
     * @param moves how far down something at a place has moved
     */
    fun follow(pdf: PDFDocument, page: PDFPage, new: List<L?>, rows: (IntRange) -> List<Row>, moves: (L) -> Float) {
        val toPdf = Affine.from(page.transform).inverted()
        for (mark in marks) {
            val at = new.indices.filter { new[it]?.let(mark.own::contains) == true }
            val range = if (at.isNotEmpty()) at.first()..at.last() else between(new, mark.own)
            val (up, down) = heights(mark)
            val quads = mark.left.map { (q, letters) ->
                val step = moves(letters.first())
                val first = placeOf(letters.first())
                val last = placeOf(letters.last())
                fun down(p: PPoint) = PPoint(p.x, p.y + step)
                PQuad(down(first.ul), down(last.ur), down(first.ll), down(last.lr))
            } + rows(range).map { r ->
                fun at(p: PPoint, h: Float) = PPoint(p.x + r.dir.y * h * r.size, p.y - r.dir.x * h * r.size)
                PQuad(at(r.from, up), at(r.to, up), at(r.from, down), at(r.to, down))
            }
            if (mark.type == "Link") link(pdf, page, mark, quads, toPdf)
            else (page.annotations ?: emptyArray()).firstOrNull { it.`object`.toString() == mark.annotation.toString() }?.let { a ->
                if (quads.isEmpty()) page.deleteAnnotation(a) else {
                    a.setQuadPoints(quads.map { it.toFitz() }.toTypedArray())
                    if (a.type != PDFAnnotation.TYPE_REDACT) a.update()
                }
            }
        }
    }

    /** The place of words that others have taken: behind the last letter before them that is left, up to the next one. */
    private fun between(new: List<L?>, own: Set<L>): IntRange {
        val before = order.take(order.indexOfFirst { it in own }).toHashSet()
        val after = order.drop(order.indexOfLast { it in own } + 1).toHashSet()
        val from = new.indexOfLast { it != null && it in before } + 1
        val to = (from until new.size).firstOrNull { new[it]?.let(after::contains) == true } ?: new.size
        return from until to
    }

    /** How far the mark reaches above the line and below it, for letters of size 1. */
    private fun heights(mark: Mark<L>): Pair<Float, Float> {
        val letter = placeOf(mark.own.first())
        val (origin, size) = originOf(mark.own.first())
        val quad = mark.quads.first { q -> q.bounds.contains(PPoint((letter.ul.x + letter.lr.x) / 2, (letter.ul.y + letter.lr.y) / 2)) }
        val high = letter.ul.distanceTo(letter.ll).coerceAtLeast(0.01f)
        val x = (letter.ul.x - letter.ll.x) / high
        val y = (letter.ul.y - letter.ll.y) / high
        fun height(p: PPoint) = ((p.x - origin.x) * x + (p.y - origin.y) * y) / size.coerceAtLeast(0.01f)
        val all = listOf(quad.ul, quad.ur, quad.ll, quad.lr).map(::height)
        return all.max().coerceIn(0.5f, 1.4f) to all.min().coerceIn(-0.6f, 0f)
    }

    private fun link(pdf: PDFDocument, page: PDFPage, mark: Mark<L>, quads: List<PQuad>, toPdf: Affine) {
        val annots = page.`object`.get("Annots")
        val at = (0 until annots.size()).firstOrNull { annots.get(it).toString() == mark.annotation.toString() } ?: return
        if (quads.isEmpty()) return annots.delete(at)
        val boxes = quads.map { q -> PRect.bounding(listOf(q.ul, q.ur, q.ll, q.lr).map(toPdf::apply)) }
        // One link has one box. Words on two lines need two, or it would lie over their neighbours.
        for (box in boxes.drop(1)) annots.append(pdf.addIndirect(pdf.newDictionary().also { copy ->
            for (key in LINK) mark.annotation.get(key).takeIf { !it.isNull }?.let { copy.put(key, it) }
            copy.put("Rect", box.toFitz())
        }))
        mark.annotation.delete("QuadPoints")
        mark.annotation.put("Rect", boxes[0].toFitz())
    }

    private companion object { val LINK = listOf("Type", "Subtype", "A", "Dest", "Border", "BS", "C", "H", "F") }
}

/** Notes of these kinds lie over the text and not beside it. */
internal val FLOWING_NOTES = setOf("Link", "Highlight", "Underline", "StrikeOut", "Squiggly", "Redact")
