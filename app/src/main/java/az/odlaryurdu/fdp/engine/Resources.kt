package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import java.util.BitSet

/**
 * Keeps fonts and pictures that an undo takes out of the document.
 *
 * MuPDF remembers every font, picture and colour space it has added, and when the same one is needed again it uses
 * the one from before. It does not notice when that one is gone after an undo: the text or picture added next would
 * then stay invisible. So what is taken out is put back in its place before the next change. What nobody uses is left
 * out when the document is saved; [drop] does that where the file is only appended to.
 */
internal class Resources(private val pdf: PDFDocument) {

    private class Lost(val content: PDFObject, val stream: Buffer?)

    private val lost = HashMap<Int, Lost>()

    /** Call before the objects with the numbers [created] go. */
    fun keep(created: IntRange) {
        val found = HashSet<Int>()
        fun collect(o: PDFObject) {
            if (o.isIndirect) {
                val number = o.asIndirect()
                if (number !in created || !found.add(number)) return
            }
            for (i in 0 until if (o.isArray) o.size() else 0) collect(o.get(i))
            if (o.isDictionary) o.forEach { key -> collect(o.get(key)) }
        }
        created.map { pdf.newIndirect(it, 0) }.filter(::isResource).forEach(::collect)
        for (number in found) {
            val o = pdf.newIndirect(number, 0)
            if (o.exists) lost[number] = Lost(o.resolve(), if (o.isStream) o.readRawStreamBuffer() else null)
        }
    }

    /** Call at the start of a change. */
    fun restore() {
        for ((number, was) in lost) {
            val o = pdf.newIndirect(number, 0)
            if (o.exists && (was.stream == null || o.isStream)) continue
            o.writeObject(was.content)
            was.stream?.let(o::writeRawStream)
        }
    }

    val mayBeUnused get() = lost.isNotEmpty()

    /** Deletes what was put back and is used by nothing. */
    fun drop() {
        val unused = lost.keys.toHashSet()
        val seen = BitSet()
        val open = ArrayDeque(listOf(pdf.trailer))
        while (unused.isNotEmpty() && open.isNotEmpty()) {
            val o = open.removeLast()
            if (o.isIndirect) {
                val number = o.asIndirect()
                if (seen[number]) continue
                seen.set(number)
                unused -= number
            }
            for (i in 0 until if (o.isArray) o.size() else 0) o.get(i).let { if (it.isIndirect || it.exists) open.addLast(it) }
            if (o.isDictionary) o.forEach { key -> o.get(key).let { if (it.isIndirect || it.exists) open.addLast(it) } }
        }
        unused.forEach(pdf::deleteObject)
        lost.clear()
    }

    /** [PDFObject.isNull] does not know about references to nothing. */
    private val PDFObject.exists get() = isDictionary || isArray

    private fun isResource(o: PDFObject) = when {
        o.isDictionary -> o.get("Type").let { it.isName && it.asName() == "Font" } || o.get("Subtype").let { it.isName && it.asName() == "Image" }
        o.isArray -> o.size() > 1 && o.get(0).isName
        else -> false
    }
}
