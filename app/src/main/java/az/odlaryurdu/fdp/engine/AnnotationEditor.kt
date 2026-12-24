package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Rect
import java.util.Date
import kotlin.math.max
import kotlin.math.min

/** Creates, changes and removes annotations. Every public change is one undo step. */
class AnnotationEditor internal constructor(private val session: PdfSession) {

    /** Written as the author of new annotations (Okular: Settings > Identity). */
    var author: String = ""

    fun list(page: Int): List<AnnotInfo> {
        if (!session.isPdf) return emptyList()
        return session.pdfPage(page).annotations.orEmpty().mapIndexedNotNull { i, a -> describe(page, i, a) }
    }

    fun get(id: AnnotId): AnnotInfo? = list(id.page).firstOrNull { it.id.matches(id) }

    /** Topmost annotation at [at]; [slop] widens thin targets such as lines. */
    fun hitTest(page: Int, at: PPoint, slop: Float): AnnotInfo? = list(page).lastOrNull { info ->
        when (info.kind) {
            AnnotKind.INK -> strokes(info.id).any { distanceToPolyline(at, it) <= slop + (info.borderWidth ?: 1f) }
            AnnotKind.LINE -> distanceToPolyline(at, info.points) <= slop + (info.borderWidth ?: 1f)
            else -> info.rect.inset(-min(slop, 4f)).contains(at)
        }
    }

    // ---- Create -------------------------------------------------------------------------------

    fun addMarkup(page: Int, kind: AnnotKind, quads: List<PQuad>, style: AnnotStyle): AnnotId {
        require(kind.isTextMarkup || kind == AnnotKind.REDACT)
        require(quads.isNotEmpty())
        return create(page, kind) { a ->
            a.setQuadPoints(quads.map { it.toFitz() }.toTypedArray())
            if (kind != AnnotKind.REDACT) {
                a.color = style.color.toRgbFloats()
                a.opacity = style.opacity
            }
        }
    }

    fun addInk(page: Int, strokes: List<List<PPoint>>, style: AnnotStyle): AnnotId = create(page, AnnotKind.INK) { a ->
        a.setInkList(strokes.map { s -> s.map { it.toFitz() }.toTypedArray() }.toTypedArray())
        a.color = style.color.toRgbFloats()
        a.opacity = style.opacity
        a.borderWidth = style.width
    }

    fun addLine(page: Int, from: PPoint, to: PPoint, arrow: Boolean, style: AnnotStyle): AnnotId =
        create(page, AnnotKind.LINE) { a ->
            a.setLine(from.toFitz(), to.toFitz())
            a.color = style.color.toRgbFloats()
            a.opacity = style.opacity
            a.borderWidth = style.width
            if (arrow) a.setLineEndingStyles(PDFAnnotation.LINE_ENDING_NONE, PDFAnnotation.LINE_ENDING_CLOSED_ARROW)
            if (arrow) a.interiorColor = style.color.toRgbFloats()
        }

    /** Rectangle, ellipse or area redaction. */
    fun addShape(page: Int, kind: AnnotKind, rect: PRect, style: AnnotStyle): AnnotId {
        require(kind == AnnotKind.SQUARE || kind == AnnotKind.CIRCLE || kind == AnnotKind.REDACT)
        return create(page, kind) { a ->
            a.rect = rect.toFitz()
            if (kind != AnnotKind.REDACT) {
                a.color = style.color.toRgbFloats()
                style.fillColor?.let { a.interiorColor = it.toRgbFloats() }
                a.opacity = style.opacity
                a.borderWidth = style.width
            }
        }
    }

    fun addPolygon(page: Int, points: List<PPoint>, style: AnnotStyle): AnnotId = create(page, AnnotKind.POLYGON) { a ->
        a.vertices = points.map { it.toFitz() }.toTypedArray()
        a.color = style.color.toRgbFloats()
        style.fillColor?.let { a.interiorColor = it.toRgbFloats() }
        a.opacity = style.opacity
        a.borderWidth = style.width
    }

    fun addNote(page: Int, at: PPoint, contents: String, style: AnnotStyle): AnnotId = create(page, AnnotKind.TEXT) { a ->
        val bounds = session.page(page).bounds.toPRect()
        a.rect = PRect(at.x, at.y - NOTE_SIZE, at.x + NOTE_SIZE, at.y).coerceInside(bounds).toFitz()
        a.icon = "Comment"
        a.color = style.color.toRgbFloats()
        a.opacity = style.opacity
        a.contents = contents
    }

    /** Text written straight on the page. A fill colour turns the typewriter into an inline note. */
    fun addFreeText(page: Int, at: PPoint, contents: String, style: AnnotStyle): AnnotId =
        create(page, AnnotKind.FREE_TEXT) { a ->
            a.setBorderWidth(0f)
            a.setIntent(if (style.fillColor == null) PDFAnnotation.IT_FREETEXT_TYPEWRITER else PDFAnnotation.IT_DEFAULT)
            a.setDefaultAppearance("Helv", style.fontSize, style.color.toRgbFloats())
            a.color = style.fillColor?.toRgbFloats() ?: FloatArray(0)
            a.opacity = style.opacity
            a.contents = contents
            a.rect = freeTextRect(page, at, contents, style.fontSize).toFitz()
        }

    /** [name] is one of the standard PDF stamp names, for example "Approved". */
    fun addStamp(page: Int, name: String, center: PPoint): AnnotId = create(page, AnnotKind.STAMP) { a ->
        val bounds = session.page(page).bounds.toPRect()
        val w = min(190f, bounds.width * 0.6f)
        val h = w * 50f / 190f
        a.rect = PRect(center.x - w / 2, center.y - h / 2, center.x + w / 2, center.y + h / 2).coerceInside(bounds).toFitz()
        a.icon = name
    }

    /** Signature or picture. [encoded] is a PNG or JPEG file. */
    fun addImage(page: Int, encoded: ByteArray, center: PPoint, widthFraction: Float): AnnotId =
        create(page, AnnotKind.STAMP) { a ->
            val image = Image(encoded)
            val bounds = session.page(page).bounds.toPRect()
            var w = bounds.width * widthFraction
            var h = w * image.height / image.width
            if (h > bounds.height * 0.8f) {
                h = bounds.height * 0.8f
                w = h * image.width / image.height
            }
            a.rect = PRect(center.x - w / 2, center.y - h / 2, center.x + w / 2, center.y + h / 2).coerceInside(bounds).toFitz()
            a.setStampImage(image)
        }

    /** A formula with its middle at [center]; [size] is the size of its letters. */
    fun addFormula(page: Int, formula: Formula, center: PPoint, size: Float, color: Int): AnnotId =
        addFormula(page, formula, formulaRect(page, formula, center, size), color)

    /** Puts a formula where it covers nothing, as near to the middle of [visible] as possible. */
    fun addFormula(page: Int, formula: Formula, visible: PRect, size: Float, color: Int): AnnotId =
        addFormula(page, formula, FreeSpace(session, page).nearest(formulaRect(page, formula, PPoint(visible.centerX, visible.centerY), size), visible), color)

    private fun addFormula(page: Int, formula: Formula, rect: PRect, color: Int) = create(page, AnnotKind.STAMP) { a ->
        a.rect = rect.toFitz()
        draw(a, formula, color)
    }

    private fun formulaRect(page: Int, formula: Formula, center: PPoint, size: Float): PRect {
        val bounds = session.page(page).bounds.toPRect()
        // Long ones are made smaller rather than cut off.
        val k = minOf(size / 1000, bounds.width * 0.94f / formula.width, bounds.height * 0.94f / formula.height)
        val w = formula.width * k
        val h = formula.height * k
        return PRect(center.x - w / 2, center.y - h / 2, center.x + w / 2, center.y + h / 2).coerceInside(bounds)
    }

    /** Puts [formula] in the place of the one at [id], with letters of the same size. When it grows into something else, it moves aside a little. */
    fun changeFormula(id: AnnotId, formula: Formula) = change(id, "Edit formula") { a, info ->
        val old = a.`object`.get(APPEARANCE).get("N").get("BBox")
        val k = info.rect.height / max(1f, old.get(3).asFloat() - old.get(1).asFloat())
        val bounds = session.page(id.page).bounds.toPRect()
        val grown = PRect(info.rect.x0, info.rect.y0, info.rect.x0 + formula.width * k, info.rect.y0 + formula.height * k).coerceInside(bounds)
        val space = FreeSpace(session, id.page, info.id)
        // One that lay on something before was put there on purpose.
        val aside = if (space.taken(info.rect) > 0 || space.taken(grown) == 0) null else space.free(grown, grown.inset(-maxOf(info.rect.height, grown.height)).within(bounds))
        a.rect = (aside ?: grown).coerceInside(bounds).toFitz()
        draw(a, formula, info.color ?: BLACK)
    }

    private fun draw(a: PDFAnnotation, f: Formula, color: Int) {
        a.color = color.toRgbFloats()
        a.contents = f.latex
        a.`object`.put(FORMULA, session.pdf!!.newString(f.latex))
        paint(a, Rect(f.x, f.bottom, f.x + f.width, f.bottom + f.height), f.drawing, color)
    }

    private fun paint(a: PDFAnnotation, box: Rect, drawing: String, color: Int) {
        val c = color.toRgbFloats().joinToString(" ") { "%.3f".format(java.util.Locale.ROOT, it) }
        a.setAppearance(box, session.pdf!!.newDictionary(), Buffer().apply { writeLine("$c rg $c RG"); writeLine(drawing) })
    }

    /** Must come last: MuPDF puts a rubber stamp in place of the drawing when anything about the annotation changes. */
    private fun repaint(a: PDFAnnotation, color: Int) {
        val shape = a.`object`.get(APPEARANCE).get("N")
        val b = shape.get("BBox")
        val drawing = String(shape.readStream(), Charsets.US_ASCII).substringAfter('\n')
        paint(a, Rect(b.get(0).asFloat(), b.get(1).asFloat(), b.get(2).asFloat(), b.get(3).asFloat()), drawing, color)
    }

    // ---- Change -------------------------------------------------------------------------------

    fun setContents(id: AnnotId, contents: String) = change(id, "Edit annotation") { a, info ->
        a.contents = contents
        if (info.kind == AnnotKind.FREE_TEXT) {
            a.rect = freeTextRect(id.page, PPoint(info.rect.x0, info.rect.y0), contents, info.fontSize ?: 14f).toFitz()
        }
    }

    fun setStyle(id: AnnotId, style: AnnotStyle) = change(id, "Annotation style") { a, info ->
        when (info.kind) {
            AnnotKind.FREE_TEXT -> {
                a.setDefaultAppearance("Helv", style.fontSize, style.color.toRgbFloats())
                a.color = style.fillColor?.toRgbFloats() ?: FloatArray(0)
                a.rect = freeTextRect(id.page, PPoint(info.rect.x0, info.rect.y0), info.contents, style.fontSize).toFitz()
            }
            AnnotKind.STAMP -> if (info.formula != null) {
                a.color = style.color.toRgbFloats()
                repaint(a, style.color)
            }
            AnnotKind.REDACT -> Unit
            else -> a.color = style.color.toRgbFloats()
        }
        if (info.kind != AnnotKind.REDACT && info.formula == null) a.opacity = style.opacity
        if (info.kind == AnnotKind.SQUARE || info.kind == AnnotKind.CIRCLE || info.kind == AnnotKind.POLYGON) {
            a.interiorColor = style.fillColor?.toRgbFloats() ?: FloatArray(0)
        }
        if (info.kind == AnnotKind.LINE && a.lineEndingStyles.any { it != PDFAnnotation.LINE_ENDING_NONE }) {
            a.interiorColor = style.color.toRgbFloats()
        }
        if (info.borderWidth != null && info.kind != AnnotKind.FREE_TEXT && info.kind != AnnotKind.STAMP) {
            a.borderWidth = style.width
        }
    }

    /** Moves and scales the annotation from its current rectangle to [target]. */
    fun setRect(id: AnnotId, target: PRect) = change(id, "Move annotation") { a, info -> place(a, info, target) }

    /** Moves the annotation into [target] on another page. It stays the same object, with everything that belongs to it. */
    fun moveTo(id: AnnotId, page: Int, target: PRect): AnnotId {
        if (page == id.page || get(id) == null) return id.also { setRect(it, target) }
        return session.edit("Move annotation") { pdf ->
            val a = checkNotNull(find(session.pdfPage(id.page), id)).`object`
            val reference = if (a.isIndirect) a else pdf.addIndirect(a)
            val number = reference.asIndirect()
            val from = pdf.findPage(id.page)
            val rest = pdf.newArray()
            val popup = a.get("Popup").run { if (isIndirect) asIndirect() else 0 }
            for (i in 0 until from.get(ANNOTS).size()) {
                val other = from.get(ANNOTS).get(i)
                val moves = if (other.isIndirect) other.asIndirect() == number || other.asIndirect() == popup else i == id.index && !a.isIndirect
                if (!moves) rest.append(other)
            }
            from.put(ANNOTS, rest)
            // The window of a comment has its place on the old page; readers make a new one.
            reference.delete("Popup")
            // Its number in the structure of the document belongs to the old page.
            reference.delete("StructParent")
            val to = pdf.findPage(page)
            reference.put("P", to)
            val there = pdf.newArray()
            to.get(ANNOTS).let { old -> for (i in 0 until old.size()) there.append(old.get(i)) }
            there.append(reference)
            to.put(ANNOTS, there)
            session.reloadPage(id.page)
            session.reloadPage(page)
            val moved = AnnotId(page, number, there.size() - 1)
            val info = checkNotNull(get(moved))
            val annotation = checkNotNull(find(session.pdfPage(page), moved))
            annotation.modificationDate = Date()
            place(annotation, info, target)
            annotation.update()
            session.pageChanged(page)
            info.id
        }
    }

    /** Draws only this annotation, as large as the page is with [scale]. */
    internal fun draw(id: AnnotId, device: Device, scale: Float) {
        find(session.pdfPage(id.page), id)?.run(device, Matrix(scale, scale), null)
    }

    private fun place(a: PDFAnnotation, info: AnnotInfo, target: PRect) {
        val from = info.rect
        val sx = if (from.width > 0.01f) target.width / from.width else 1f
        val sy = if (from.height > 0.01f) target.height / from.height else 1f
        fun map(p: Point) = Point(target.x0 + (p.x - from.x0) * sx, target.y0 + (p.y - from.y0) * sy)
        when (info.kind) {
            AnnotKind.LINE -> a.line.let { a.setLine(map(it[0]), map(it[1])) }
            AnnotKind.INK -> a.setInkList(a.inkList.map { s -> s.map(::map).toTypedArray() }.toTypedArray())
            AnnotKind.POLYGON, AnnotKind.POLYLINE -> a.vertices = a.vertices.map(::map).toTypedArray()
            AnnotKind.REDACT -> {
                if (a.quadPointCount > 0) {
                    a.setQuadPoints(a.quadPoints.map { q ->
                        val r = q.toPQuad().bounds
                        com.artifex.mupdf.fitz.Quad(Rect(map(Point(r.x0, r.y0)).x, map(Point(r.x0, r.y0)).y, map(Point(r.x1, r.y1)).x, map(Point(r.x1, r.y1)).y))
                    }.toTypedArray())
                }
                a.rect = target.toFitz()
            }
            else -> {
                a.rect = target.toFitz()
                if (info.formula != null) repaint(a, info.color ?: BLACK)
            }
        }
    }

    fun delete(id: AnnotId) {
        session.edit("Delete annotation") {
            val page = session.pdfPage(id.page)
            find(page, id)?.let(page::deleteAnnotation)
            session.pageChanged(id.page)
        }
    }

    /** Removes the pen strokes that pass within [radius] of [at]. Returns false when nothing was hit. */
    fun eraseInk(page: Int, at: PPoint, radius: Float): Boolean {
        val hits = list(page).filter { it.kind == AnnotKind.INK && !it.locked && it.rect.inset(-radius).contains(at) }
            .mapNotNull { info ->
                val all = strokes(info.id)
                val kept = all.filter { distanceToPolyline(at, it) > radius + (info.borderWidth ?: 1f) / 2 }
                if (kept.size == all.size) null else info to kept
            }
        if (hits.isEmpty()) return false
        session.edit("Erase") {
            val p = session.pdfPage(page)
            // Resolve every annotation first: deleting shifts the positions of the rest.
            hits.map { (info, kept) -> find(p, info.id) to kept }.forEach { (a, kept) ->
                if (a == null) return@forEach
                if (kept.isEmpty()) p.deleteAnnotation(a)
                else a.setInkList(kept.map { s -> s.map { it.toFitz() }.toTypedArray() }.toTypedArray())
            }
            session.pageChanged(page)
        }
        return true
    }

    // ---- Redaction and flattening -------------------------------------------------------------

    fun pagesWithRedactions(): List<Int> =
        (0 until session.pageCount).filter { p -> list(p).any { it.kind == AnnotKind.REDACT } }

    /** Permanently removes everything under the redaction marks. Returns the number of changed pages. */
    fun applyRedactions(): Int {
        val pages = pagesWithRedactions()
        if (pages.isEmpty()) return 0
        session.edit("Apply redactions") {
            pages.forEach { p ->
                session.pdfPage(p).applyRedactions(
                    true, PDFPage.REDACT_IMAGE_PIXELS, PDFPage.REDACT_LINE_ART_REMOVE_IF_TOUCHED, PDFPage.REDACT_TEXT_REMOVE,
                )
                session.reloadPage(p)
            }
        }
        return pages.size
    }

    /** Makes annotations and form fields a fixed part of the pages. */
    fun flatten() {
        session.edit("Flatten") { it.bake(true, true) }
        session.dropCaches()
    }

    // ---- Internals ----------------------------------------------------------------------------

    private fun create(page: Int, kind: AnnotKind, init: (PDFAnnotation) -> Unit): AnnotId =
        session.edit("Add annotation") {
            val p = session.pdfPage(page)
            val a = p.createAnnotation(kind.type)
            if (a.hasAuthor() && author.isNotBlank()) a.author = author
            val now = Date()
            a.creationDate = now
            a.modificationDate = now
            init(a)
            a.update()
            session.pageChanged(page)
            AnnotId(page, a.`object`.asIndirect(), p.annotations.size - 1)
        }

    private fun change(id: AnnotId, label: String, block: (PDFAnnotation, AnnotInfo) -> Unit) {
        val info = get(id) ?: return
        session.edit(label) {
            val a = find(session.pdfPage(id.page), id) ?: return@edit
            // First, because after any change to a stamp MuPDF would draw it anew.
            a.modificationDate = Date()
            block(a, info)
            a.update()
            session.pageChanged(id.page)
        }
    }

    private fun find(page: PDFPage, id: AnnotId): PDFAnnotation? {
        val all = page.annotations.orEmpty()
        if (id.objectNumber != 0) return all.firstOrNull { it.`object`.asIndirect() == id.objectNumber }
        return all.getOrNull(id.index)
    }

    private fun strokes(id: AnnotId): List<List<PPoint>> =
        find(session.pdfPage(id.page), id)?.inkList.orEmpty().map { s -> s.map { it.toPPoint() } }

    private fun AnnotId.matches(o: AnnotId) =
        page == o.page && if (o.objectNumber != 0) objectNumber == o.objectNumber else index == o.index

    private fun describe(page: Int, index: Int, a: PDFAnnotation): AnnotInfo? {
        val flags = a.flags
        if (flags and (PDFAnnotation.IS_HIDDEN or PDFAnnotation.IS_NO_VIEW) != 0) return null
        val kind = AnnotKind.of(a.type)
        val points = when (kind) {
            AnnotKind.LINE -> a.line.orEmpty().map { it.toPPoint() }
            AnnotKind.POLYGON, AnnotKind.POLYLINE -> a.vertices.orEmpty().map { it.toPPoint() }
            else -> emptyList()
        }
        // Geometry-based kinds report a box around their points: that is what moving and scaling maps from.
        val rect = when (kind) {
            AnnotKind.LINE, AnnotKind.POLYGON, AnnotKind.POLYLINE ->
                if (points.isEmpty()) a.bounds.toPRect() else PRect.bounding(points)
            AnnotKind.INK -> a.inkList.orEmpty().flatMap { s -> s.map { it.toPPoint() } }
                .let { if (it.isEmpty()) a.bounds.toPRect() else PRect.bounding(it) }
            else -> if (a.hasRect()) a.rect.toPRect() else a.bounds.toPRect()
        }
        val appearance = if (kind == AnnotKind.FREE_TEXT && a.hasDefaultAppearance()) a.defaultAppearance else null
        return AnnotInfo(
            id = AnnotId(page, a.`object`.asIndirect(), index),
            kind = kind,
            rect = rect,
            contents = a.contents.orEmpty(),
            author = if (a.hasAuthor()) a.author.orEmpty() else "",
            color = if (appearance != null) appearance.color.toArgb() ?: BLACK else a.color.toArgb(),
            fillColor = when {
                kind == AnnotKind.FREE_TEXT -> a.color.toArgb()
                a.hasInteriorColor() -> a.interiorColor.toArgb()
                else -> null
            },
            opacity = a.opacity,
            borderWidth = if (a.hasBorder()) a.borderWidth else null,
            fontSize = appearance?.size,
            modifiedAt = a.modificationDate?.time ?: 0L,
            locked = flags and (PDFAnnotation.IS_LOCKED or PDFAnnotation.IS_READ_ONLY) != 0,
            points = points,
            formula = if (kind == AnnotKind.STAMP) a.`object`.get(FORMULA)?.takeIf { it.isString }?.asString() else null,
        )
    }

    private fun freeTextRect(page: Int, at: PPoint, contents: String, size: Float): PRect {
        val bounds = session.page(page).bounds.toPRect()
        val font = Font(session.fonts.fontPath(FontFamily.SANS, bold = false, italic = false))
        fun box(maxWidth: Float): PRect {
            var widest = 0f
            var lines = 0
            contents.split('\n').forEach { paragraph ->
                var width = 0f
                lines++
                paragraph.split(Regex("(?<=\\s)")).forEach { word ->
                    val w = font.measure(word, size)
                    if (width > 0 && width + w > maxWidth) {
                        lines++
                        width = 0f
                    }
                    width += w
                    widest = max(widest, min(width, maxWidth))
                }
            }
            // A little slack: other viewers measure with a slightly different Helvetica.
            val w = widest * 1.04f + size * 0.5f
            val h = lines * size * 1.25f + size * 0.4f
            return PRect(at.x, at.y, at.x + w, at.y + h)
        }
        // Much text close to the right edge becomes a wider box further to the left, not a thin strip.
        val room = max(bounds.x1 - at.x - 6f, size * 6)
        val widths = listOf(room) + listOf(0.33f, 0.5f, 0.9f).map { it * bounds.width }.filter { it > room }
        // A long word is not divided, so the box has to hold it.
        val longest = contents.split(Regex("\\s+")).maxOf { font.measure(it, size) }
        val boxes = widths.filter { it >= longest }.ifEmpty { listOf(widths.max()) }.asSequence().map(::box)
        return (boxes.firstOrNull { it.height < max(it.width * 2, size * 8) } ?: boxes.minBy { it.height }).coerceInside(bounds)
    }

    private companion object {
        const val NOTE_SIZE = 20f
        const val ANNOTS = "Annots"
        const val APPEARANCE = "AP"
        const val FORMULA = "FDPFormula"
        const val BLACK = 0xFF000000.toInt()
    }
}

internal fun Font.measure(text: String, size: Float): Float {
    var w = 0f
    text.codePoints().forEach { c ->
        val glyph = encodeCharacter(c)
        w += if (glyph == 0 && c <= 32) 0.25f else advanceGlyph(glyph)
    }
    return w * size
}

internal fun distanceToPolyline(p: PPoint, line: List<PPoint>): Float {
    if (line.isEmpty()) return Float.MAX_VALUE
    if (line.size == 1) return p.distanceTo(line[0])
    return line.zipWithNext().minOf { (a, b) ->
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
        p.distanceTo(PPoint(a.x + t * dx, a.y + t * dy))
    }
}

internal fun Int.toRgbFloats() = floatArrayOf(
    (this shr 16 and 0xFF) / 255f, (this shr 8 and 0xFF) / 255f, (this and 0xFF) / 255f,
)

/** PDF colours have 0 (none), 1 (grey), 3 (RGB) or 4 (CMYK) components. */
internal fun FloatArray?.toArgb(): Int? {
    fun pack(r: Float, g: Float, b: Float): Int {
        fun c(v: Float) = (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
        return (0xFF shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }
    return when (this?.size) {
        1 -> pack(this[0], this[0], this[0])
        3 -> pack(this[0], this[1], this[2])
        4 -> pack((1 - this[0]) * (1 - this[3]), (1 - this[1]) * (1 - this[3]), (1 - this[2]) * (1 - this[3]))
        else -> null
    }
}
