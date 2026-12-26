package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * What a page shows can be told a second time elsewhere in the file: in the texts for screen readers, in the address of a
 * link, in a field that several pages share, in a form that is described twice. After a black-out none of that may stay.
 */
internal class Traces(private val pdf: PDFDocument, private val page: PDFObject) {
    private val root = pdf.trailer.get("Root")
    private val links = annotations().filter { it.get("Subtype").asName() == "Link" }
    private val silent = HashSet<Int>()
    /** The drawings and pictures on the page, and under which numbers the tree has what they and the page itself show. */
    private val drawings = HashSet<Int>()
    private val numbers = LinkedHashSet<Int>()

    init { collect(page, page.getInheritable("Resources"), drawings, numbers, 0) }

    private fun collect(shown: PDFObject, resources: PDFObject, drawings: MutableSet<Int>, numbers: MutableSet<Int>, depth: Int) {
        for (key in NUMBERS) shown.get(key).takeIf { it.isNumber }?.let { numbers += it.asInteger() }
        val all = resources.get("XObject")
        if (all.isDictionary && depth < DEEPEST) for (name in all.keys()) all.get(name).let {
            if (it.isIndirect && drawings.add(it.asIndirect())) collect(it, it.get("Resources"), drawings, numbers, depth + 1)
        }
    }

    private fun annotations() = page.get("Annots").let { all -> if (all.isArray) List(all.size()) { all.get(it) } else emptyList() }

    /** Empties what was taken off the page, for others can still refer to it, and the fields above it that no page shows any more. */
    fun forget(annotation: PDFObject) {
        var at = annotation
        repeat(DEEPEST) {
            val above = at.get("Parent")
            root.get("StructTreeRoot").get("ParentTree").let { tree -> at.get("StructParent").takeIf { it.isNumber }?.let { find(tree, it.asInteger(), 0) } }?.let(::silence)
            for (key in at.keys()) if (key !in PLAIN) at.delete(key)
            if (!above.isDictionary || above.get("Kids").let { it.isArray && it.size() > 0 }) return
            val beside = above.get("Parent").get("Kids").takeIf { it.isArray } ?: root.get("AcroForm").get("Fields")
            if (beside.isArray) for (i in beside.size() - 1 downTo 0) if (beside.get(i).asIndirect() == above.asIndirect()) beside.delete(i)
            at = above
        }
    }

    /** Call after the page was blacked out. */
    fun erase() {
        // Small pictures of the page and what the program that made it keeps for itself still show everything.
        for (key in listOf("Thumb", "PieceInfo", "AF", "Metadata")) page.delete(key)
        root.get("AcroForm").takeIf { !it.get("XFA").isNull }?.delete("XFA")
        val left = annotations().map { it.asIndirect() }.toSet()
        links.filter { it.isIndirect && it.asIndirect() !in left }.forEach(::forget)
        // The tree refers to the drawings as they were before, which would keep them in the file.
        val gone = drawings - HashSet<Int>().also { collect(page, page.getInheritable("Resources"), it, HashSet(), 0) }
        fun isGone(part: PDFObject) = part.isDictionary && SHOWN.any { key -> part.get(key).let { it.isIndirect && it.asIndirect() in gone } }
        val tree = root.get("StructTreeRoot").get("ParentTree")
        val seen = HashSet<Int>()
        for (told in numbers.mapNotNull { find(tree, it, 0) }) for (element in if (told.isArray) List(told.size()) { told.get(it) } else listOf(told)) {
            if (!element.isDictionary || element.isIndirect && !seen.add(element.asIndirect())) continue
            silence(element)
            if (gone.isEmpty()) continue
            val parts = element.get("K")
            if (parts.isArray) { for (i in parts.size() - 1 downTo 0) if (isGone(parts.get(i))) parts.delete(i) } else if (isGone(parts)) element.delete("K")
        }
    }

    /** Takes the texts away that stand for what [element] shows, and for what the elements around it do. */
    private fun silence(element: PDFObject) {
        var at = element
        while (at.isDictionary && (!at.isIndirect && at === element || silent.add(at.asIndirect()))) {
            for (key in TOLD) if (!at.get(key).isNull) at.delete(key)
            at = at.get("P")
        }
    }

    /** What the tree has for [number]. */
    private fun find(tree: PDFObject, number: Int, depth: Int): PDFObject? {
        val own = tree.get("Nums")
        if (own.isArray) for (i in 0 until own.size() - 1 step 2) if (own.get(i).asInteger() == number) return own.get(i + 1)
        val kids = tree.get("Kids")
        if (kids.isArray && depth < DEEPEST) for (i in 0 until kids.size()) {
            val limits = kids.get(i).get("Limits")
            if (!limits.isArray || number in limits.get(0).asInteger()..limits.get(1).asInteger()) find(kids.get(i), number, depth + 1)?.let { return it }
        }
        return null
    }

    companion object {
        private const val DEEPEST = 20
        private val NUMBERS = listOf("StructParents", "StructParent")
        /** How a part of the tree refers to the drawing it is in, or to the one it stands for. */
        private val SHOWN = listOf("Stm", "Obj")
        /** What an annotation has to have, and what tells nothing. */
        private val PLAIN = setOf("Type", "Subtype", "Rect", "P", "F")
        /** The words that something stands for. */
        val TOLD = listOf("ActualText", "Alt", "E", "T", "AF")
    }
}
