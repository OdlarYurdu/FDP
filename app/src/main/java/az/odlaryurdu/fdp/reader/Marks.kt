package az.odlaryurdu.fdp.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.AnnotId
import az.odlaryurdu.fdp.engine.AnnotInfo
import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.AnnotStyle
import az.odlaryurdu.fdp.engine.FormField
import az.odlaryurdu.fdp.engine.Formula
import az.odlaryurdu.fdp.engine.Note
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PQuad
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.web.FormulaDraft
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A finished stroke or shape that is shown until the page has been drawn again with it. */
class PendingMark(val page: Int, val revision: Int, val tool: Tool, val points: List<PPoint>, val quads: List<PQuad>, val style: AnnotStyle)

/** How a mark looks. [area] is what the [image] shows of the page, a little more than the [rect] of the mark. */
class MarkPicture(val image: ImageBitmap, val area: PRect, val rect: PRect)

/** A mark in the hand of the user, or just put down and shown until its page has been drawn again with it. */
class CarriedMark(val page: Int, val rect: PRect, val picture: MarkPicture?, val revision: Int = Int.MAX_VALUE)

/** Puts marks, drawings, notes and pictures on the pages, and changes those that are there. */
@Stable
class Marks(private val doc: ReaderModel) {
    var tool by mutableStateOf(Tool.VIEW)
        private set
    var selectedAnnot by mutableStateOf<AnnotInfo?>(null)
        internal set
    /** Place of a new note or text box that waits for its words. */
    var newText by mutableStateOf<Pair<Int, PPoint>?>(null)
    /** Unfinished polygon. */
    var polygon by mutableStateOf<Pair<Int, List<PPoint>>?>(null)
        private set
    var pending by mutableStateOf<List<PendingMark>>(emptyList())
        private set
    var carried by mutableStateOf<CarriedMark?>(null)

    /** Whether [tool] rubs out what it has made before instead of making more. */
    var erases by mutableStateOf(false)
        private set

    /** Changes between a tool and its own eraser. */
    fun turnEraser() {
        finishPolygon()
        doc.letters.clearSelection()
        erases = !erases
    }

    fun choose(next: Tool) {
        finishPolygon()
        tool = next
        erases = false
        doc.letters.selection = null
        selectedAnnot = null
    }

    val style get() = doc.settings.style(tool)

    fun addInk(page: Int, stroke: List<PPoint>) {
        val s = style
        pend(page, Tool.INK, stroke, s)
        doc.edit(page) { annotations.addInk(page, listOf(stroke), s) }
    }

    fun addShape(page: Int, from: PPoint, to: PPoint) {
        val t = tool
        val rect = PRect.of(from, to)
        if (hypot(rect.width, rect.height) < 4f) return
        if (t == Tool.AREA) {
            doc.letters.copyArea(page, rect)
            return
        }
        val s = style
        pend(page, t, listOf(from, to), s)
        doc.edit(page) {
            when (t) {
                Tool.LINE, Tool.ARROW -> annotations.addLine(page, from, to, t == Tool.ARROW, s)
                else -> annotations.addShape(page, t.kind!!, rect, s)
            }
        }
    }

    fun addPolygonPoint(page: Int, at: PPoint) {
        val now = polygon
        if (now != null && now.first != page) finishPolygon()
        val points = polygon?.second.orEmpty()
        // A tap on the first corner closes the shape.
        if (points.size >= 3 && points.first().distanceTo(at) < 14f) finishPolygon() else polygon = page to points + at
    }

    fun finishPolygon() {
        val (page, points) = polygon ?: return
        polygon = null
        if (points.size < 3) return
        val s = doc.settings.style(Tool.POLYGON)
        pend(page, Tool.POLYGON, points, s)
        doc.edit(page) { annotations.addPolygon(page, points, s) }
    }

    private fun pend(page: Int, tool: Tool, points: List<PPoint>, style: AnnotStyle, quads: List<PQuad> = emptyList()) {
        // Marks made quickly one after another each arrive with their own revision.
        val next = maxOf(doc.revision(page), pending.filter { it.page == page }.maxOfOrNull { it.revision } ?: 0) + 1
        pending = pending + PendingMark(page, next, tool, points, quads, style)
    }

    private fun markText(page: Int, quads: List<PQuad>, with: Tool) {
        val s = doc.settings.style(with)
        pend(page, with, emptyList(), s, quads)
        doc.edit(page) { annotations.addMarkup(page, with.kind!!, quads, s) }
    }

    /** Marks what a finger went over. Where no text is, an area can be blacked out. */
    fun markText(page: Int, touch: TextTouch) {
        val with = tool
        doc.letters.clearSelection()
        doc.scope.launch {
            val quads = doc.letters.textOf(page)?.run { touch.find(this)?.let(::areas) }.orEmpty()
            when {
                quads.isNotEmpty() -> markText(page, quads, with)
                with == Tool.REDACT -> redactArea(page, PRect.of(touch.from, touch.to))
                else -> doc.say(R.string.msg_no_text_here)
            }
        }
    }

    fun markWord(page: Int, at: PPoint, reach: Float) {
        val with = tool
        doc.scope.launch {
            val quads = doc.letters.textOf(page)?.run { wordAt(at, reach)?.let(::areas) }.orEmpty()
            if (quads.isEmpty()) doc.say(R.string.msg_no_text_here) else markText(page, quads, with)
        }
    }

    fun markSelection(with: Tool) {
        val s = doc.letters.selection ?: return
        doc.letters.clearSelection()
        markText(s.page, s.quads, with)
    }

    fun redactArea(page: Int, rect: PRect) = doc.edit(page) {
        val q = PQuad(PPoint(rect.x0, rect.y0), PPoint(rect.x1, rect.y0), PPoint(rect.x0, rect.y1), PPoint(rect.x1, rect.y1))
        annotations.addMarkup(page, AnnotKind.REDACT, listOf(q), AnnotStyle())
    }

    fun addText(contents: String) {
        val (page, at) = newText ?: return
        newText = null
        if (contents.isBlank()) return
        val note = tool == Tool.NOTE
        val s = style
        doc.edit(page, after = { id: AnnotId -> if (!note) select(id) }) {
            if (note) annotations.addNote(page, at, contents.trim(), s) else annotations.addFreeText(page, at, contents.trimEnd(), s)
        }
        if (!note) choose(Tool.VIEW)
    }

    fun addStamp(page: Int, at: PPoint) {
        val name = doc.settings.lastStamp
        doc.edit(page) { annotations.addStamp(page, name, at) }
    }

    /** Puts an image, such as a signature, in the middle of the screen or into [field]. */
    fun addImage(encoded: ByteArray, widthFraction: Float, field: FormField? = null) {
        val page = field?.page ?: doc.currentPage
        val center = field?.rect?.let { PPoint(it.centerX, it.centerY) } ?: middleOf(page) ?: return
        choose(Tool.VIEW)
        doc.edit(page, after = ::select) {
            val before = position
            val id = annotations.addImage(page, encoded, center, widthFraction)
            if (field != null) {
                // Fit into the field without distortion.
                val r = annotations.get(id)!!.rect
                val k = minOf(field.rect.width / r.width, field.rect.height / r.height)
                val w = r.width * k
                val h = r.height * k
                annotations.setRect(id, PRect(center.x - w / 2, center.y - h / 2, center.x + w / 2, center.y + h / 2))
                joinSince(before)
            }
            id
        }
    }

    /** The middle of what is on the screen of [page]. */
    private fun middleOf(page: Int): PPoint? = (doc.viewport.visibleBoxes().firstOrNull { it.page == page }?.let(doc.viewport::visiblePart) ?: doc.pageSizes.getOrNull(page))
        ?.let { PPoint(it.centerX, it.centerY) }

    /** The formula that is being written. */
    var formula by mutableStateOf<FormulaDraft<AnnotId>?>(null)

    /** Puts a new formula on a free place near the middle of the screen, or in the place of the one at [id]. */
    fun setFormula(drawing: Formula, id: AnnotId?) {
        if (id != null) {
            doc.edit(id.page, after = { _: Unit -> select(id) }) { annotations.changeFormula(id, drawing) }
            return
        }
        val page = doc.currentPage
        val visible = doc.viewport.visibleBoxes().firstOrNull { it.page == page }?.let { doc.viewport.visiblePart(it, clear = true) } ?: doc.pageSizes.getOrNull(page) ?: return
        choose(Tool.VIEW)
        doc.edit(page, after = { made: AnnotInfo? ->
            carried = null
            selectedAnnot = made
            // On a full page it may have found its place further down.
            if (made != null && !doc.viewport.isVisible(page, made.rect)) doc.goTo(page, made.rect, jump = false)
        }) { annotations.get(annotations.addFormula(page, drawing, visible, FORMULA_SIZE, 0xFF000000.toInt())) }
    }

    // ---- Existing annotations -----------------------------------------------------------------

    fun select(id: AnnotId) {
        // Whatever is still on its way to its place is another one.
        carried = null
        doc.scope.launch { selectedAnnot = doc.engine { annotations.get(id) } }
    }

    fun deselect() {
        selectedAnnot = null
    }

    /** Puts the selected mark into [to] on [page], which can be another one than it was on. */
    fun moveSelected(page: Int, to: PRect) {
        val a = selectedAnnot
        if (a == null) {
            carried = null
            return
        }
        carried = CarriedMark(page, to, carried?.picture, doc.revision(page) + 1)
        // One without a number of its own cannot be found before it has got one.
        val known = a.id.objectNumber != 0 || a.id.page == page
        val chosen = a.copy(id = a.id.copy(page = page), rect = to).takeIf { known }
        selectedAnnot = chosen
        doc.edit(page, too = a.id.page.takeIf { it != page }, after = { id: AnnotId ->
            // Unless something else has been chosen or done meanwhile.
            if (selectedAnnot === chosen) doc.scope.launch { doc.engine { annotations.get(id) }.let { if (selectedAnnot === chosen) selectedAnnot = it } }
        }) { annotations.moveTo(a.id, page, to) }
    }

    /** Makes a picture of the mark for the time that it is on its way. */
    fun lift(a: AnnotInfo, scale: Float, onPicture: (MarkPicture) -> Unit) {
        // Lines are drawn a little beyond the points that they connect.
        val area = a.rect.inset(-4f - 3 * (a.borderWidth ?: 0f))
        val fine = minOf(scale, sqrt(MAX_PICTURE / (area.width * area.height)))
        doc.scope.launch {
            val oled = doc.settings.colorMode.isDark
            doc.engine { runCatching { PageRenderer.drawMark(this, a.id, area, fine, oled) }.getOrNull() }?.let { onPicture(MarkPicture(it.asImageBitmap(), area, a.rect)) }
        }
    }

    fun restyleSelected(style: AnnotStyle) = selectedAnnot?.let { a ->
        doc.edit(a.id.page, after = { _: Unit -> select(a.id) }) { annotations.setStyle(a.id, style) }
    }

    fun setContents(id: AnnotId, contents: String) = doc.edit(id.page, after = { _: Unit -> if (selectedAnnot != null) select(id) }) {
        annotations.setContents(id, contents)
    }

    fun deleteAnnot(id: AnnotId) {
        selectedAnnot = null
        doc.edit(id.page) { annotations.delete(id) }
    }

    suspend fun notesOf(page: Int): List<Note> = doc.engine { runCatching { annotations.notes(page) }.getOrDefault(emptyList()) }.orEmpty()

    fun applyRedactions() = doc.edit(after = { n: Int -> doc.say(if (n > 0) R.string.msg_redacted else R.string.msg_no_redactions) }) {
        annotations.applyRedactions()
    }

    fun flatten() = doc.edit(after = { _: Unit -> doc.say(R.string.msg_flattened) }) { annotations.flatten() }

    // ---- What becomes of them -----------------------------------------------------------------

    /** The page is on the screen as it is now, and what stood in for the new marks on it can go. */
    fun drawn(page: Int) {
        pending = pending.filter { it.page != page || it.revision > doc.revision(page) }
        if (carried?.let { it.page == page && it.revision <= doc.revision(page) } == true) carried = null
    }

    /** What was not added must not stay on the screen either. */
    fun notAdded(page: Int?) {
        pending = pending.filter { it.page != page }
        if (carried != null) {
            carried = null
            selectedAnnot = null
        }
    }

    /** Gives up what is selected or unfinished. */
    fun letGo() {
        selectedAnnot = null
        carried = null
        polygon = null
        pending = emptyList()
    }

    private companion object {
        /** Pixels. */
        const val MAX_PICTURE = 3_000_000f
        /** Letters of a new formula, in points. */
        const val FORMULA_SIZE = 16f
    }
}
