package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.OutlineIterator
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredText
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Creates, changes and removes annotations. Every public change is one undo step. */
class AnnotationEditor internal constructor(private val session: PdfSession) {

    /** Written as the author of new annotations (Okular: Settings > Identity). */
    var author: String = ""

    fun list(page: Int): List<AnnotInfo> {
        if (!session.isPdf) return emptyList()
        return session.pdfPage(page).annotations.orEmpty().mapIndexedNotNull { i, a -> describe(page, i, a) }
    }

    fun get(id: AnnotId): AnnotInfo? = list(id.page).firstOrNull { it.id.matches(id) }

    /** The annotations with the text that is marked by them, from the top of the page to its bottom. */
    fun notes(page: Int): List<Note> {
        val all = list(page).filter { it.kind != AnnotKind.OTHER }.sortedWith(compareBy({ it.rect.y0 }, { it.rect.x0 }))
        if (all.none { it.kind.isTextMarkup }) return all.map { Note(it, "") }
        val annotations = session.pdfPage(page).annotations.orEmpty()
        val lines = session.structuredText(page).blocks.orEmpty().flatMap { b -> b.lines.orEmpty().map { l -> l.chars.orEmpty().map { Char(it.c) to it.quad.toPQuad().bounds } } }
        return all.map { info ->
            val a = annotations[info.id.index]
            if (!info.kind.isTextMarkup || a.quadPointCount == 0) return@map Note(info, "")
            val areas = a.quadPoints.map { it.toPQuad().bounds }
            val words = lines.mapNotNull { line ->
                // Where the eraser took something from the middle, the words on both sides stay apart.
                line.joinToString("") { (c, r) -> if (areas.any { it.contains(PPoint(r.centerX, r.centerY)) }) c.text else " " }.trim().replace(GAP, " ").ifEmpty { null }
            }
            val text = words.fold("") { before, next ->
                if (before.length > 1 && before.last() in "-\u00AD\u2010" && before[before.length - 2].isLetter() && next.first().isLowerCase()) before.dropLast(1) + next
                else if (before.isEmpty()) next else "$before $next"
            }
            Note(info, TextFormula.without(text).trim())
        }
    }

    private class Char(c: Int) { val text = if (c in 1..0x10FFFF) String(Character.toChars(c)) else "" }

    /** Topmost annotation at [at]; [slop] widens thin targets such as lines. */
    fun hitTest(page: Int, at: PPoint, slop: Float): AnnotInfo? {
        if (!session.isPdf) return null
        // Asked for once only: there may be hundreds of strokes.
        val all = session.pdfPage(page).annotations.orEmpty()
        return all.indices.reversed().firstNotNullOfOrNull { i ->
            describe(page, i, all[i])?.takeIf { info ->
                val near = slop + (info.borderWidth ?: 1f)
                when (info.kind) {
                    AnnotKind.INK -> info.rect.inset(-near).contains(at) && all[i].inkList.orEmpty().any { s -> distanceToPolyline(at, s.map { it.toPPoint() }) <= near }
                    AnnotKind.LINE -> distanceToPolyline(at, info.points) <= near
                    else -> info.rect.inset(-min(slop, 4f)).contains(at)
                }
            }
        }
    }

    // ---- Create -------------------------------------------------------------------------------

    fun addMarkup(page: Int, kind: AnnotKind, quads: List<PQuad>, style: AnnotStyle): AnnotId {
        require(kind.isTextMarkup || kind == AnnotKind.REDACT)
        require(quads.isNotEmpty())
        return create(page, kind) { a ->
            pointsOn(page).setAreas(a, quads)
            if (kind != AnnotKind.REDACT) {
                a.color = style.color.toRgbFloats()
                a.opacity = style.opacity
            }
        }
    }

    fun addInk(page: Int, strokes: List<List<PPoint>>, style: AnnotStyle): AnnotId = create(page, AnnotKind.INK) { a ->
        pointsOn(page).setStrokes(a, strokes)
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
        pointsOn(page).setCorners(a, points)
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

    /** Only what differs is changed: marks of other programs have things that cannot be chosen here, and they are to keep them. */
    fun setStyle(id: AnnotId, style: AnnotStyle) = change(id, "Annotation style") { a, info ->
        val old = info.style
        val recolored = style.color != old.color
        val filled = style.fillColor != old.fillColor
        // The ends of a line may be hollow or have a colour of their own.
        val solid = info.kind == AnnotKind.LINE && a.lineEndingStyles.any { it != PDFAnnotation.LINE_ENDING_NONE } && info.fillColor == info.color
        when (info.kind) {
            AnnotKind.FREE_TEXT -> {
                val resized = style.fontSize != old.fontSize
                if (resized || recolored) a.setDefaultAppearance("Helv", style.fontSize, style.color.toRgbFloats())
                if (filled) a.color = style.fillColor?.toRgbFloats() ?: FloatArray(0)
                if (resized) a.rect = freeTextRect(id.page, PPoint(info.rect.x0, info.rect.y0), info.contents, style.fontSize).toFitz()
            }
            AnnotKind.STAMP -> if (info.formula != null) {
                a.color = style.color.toRgbFloats()
                repaint(a, style.color)
            }
            AnnotKind.REDACT -> Unit
            else -> if (recolored) a.color = style.color.toRgbFloats()
        }
        if (info.kind != AnnotKind.REDACT && info.formula == null && style.opacity != old.opacity) a.opacity = style.opacity
        if (filled && (info.kind == AnnotKind.SQUARE || info.kind == AnnotKind.CIRCLE || info.kind == AnnotKind.POLYGON)) {
            a.interiorColor = style.fillColor?.toRgbFloats() ?: FloatArray(0)
        }
        if (solid && recolored) a.interiorColor = style.color.toRgbFloats()
        if (info.borderWidth != null && style.width != old.width && info.kind != AnnotKind.FREE_TEXT && info.kind != AnnotKind.STAMP) {
            a.borderWidth = style.width
        }
    }

    /** Moves and scales the annotation from its current rectangle to [target]. */
    fun setRect(id: AnnotId, target: PRect) = change(id, "Move annotation") { a, info -> place(a, Shape(info, a), target, id.page) }

    /** Moves the annotation into [target] on another page. It stays the same object, with everything that belongs to it. */
    fun moveTo(id: AnnotId, page: Int, target: PRect): AnnotId {
        if (page == id.page || get(id) == null) return id.also { setRect(it, target) }
        return session.edit("Move annotation") { pdf ->
            val old = checkNotNull(find(session.pdfPage(id.page), id))
            // On a page that is turned another way the same numbers in the file mean another shape.
            val shape = Shape(checkNotNull(get(id)), old)
            val a = old.`object`
            val mark = if (a.isIndirect) a else pdf.addIndirect(a)
            val number = mark.asIndirect()
            val from = pdf.findPage(id.page)
            val all = from.get(ANNOTS).let { list -> List(list.size()) { list.get(it) } }
            // Answers to a comment have to be on its page. Its window has its place on the old one; readers make a new one.
            val moving = linkedSetOf(number)
            fun follows(it: PDFObject) = it.isIndirect && it.get(ANSWERS).run { isIndirect && asIndirect() in moving }
            while (moving.addAll(all.filter { follows(it) && it.get("Subtype").asName() == "Text" && it.get("RT").asName() != "Group" }.map { it.asIndirect() })) Unit
            // Others that belong to it, like the line through words that it replaces, mean something only where they are.
            for (it in all.filter { follows(it) && it.asIndirect() !in moving } + listOf(mark)) {
                it.delete(ANSWERS)
                it.delete("RT")
            }
            val windows = all.filter { it.asIndirect() in moving }.map { it.get("Popup") }.filter { it.isIndirect }.map { it.asIndirect() }
            val rest = pdf.newArray()
            val answers = ArrayList<PDFObject>()
            // MuPDF counts neither links nor windows nor fields.
            var index = -1
            for (other in all) {
                if (other.get("Subtype").asName() !in UNCOUNTED) index++
                val moves = if (other.isIndirect) other.asIndirect() in moving || other.asIndirect() in windows else index == id.index && !a.isIndirect
                if (!moves) rest.append(other) else if (other.isIndirect && other.asIndirect() in moving && other.asIndirect() != number) answers.add(other)
            }
            from.put(ANNOTS, rest)
            val to = pdf.findPage(page)
            val there = pdf.newArray()
            // Damaged files have one list for several pages.
            to.get(ANNOTS).let { list -> for (i in 0 until list.size()) list.get(i).let { if (!it.isIndirect || it.asIndirect() !in moving) there.append(it) } }
            answers.add(mark)
            for (one in answers) {
                one.delete("Popup")
                // Its number in the structure of the document belongs to the old page.
                one.delete("StructParent")
                one.put("P", to)
                there.append(one)
            }
            to.put(ANNOTS, there)
            val turned = turnOf(page) - turnOf(id.page)
            if (shape.info.kind == AnnotKind.FREE_TEXT) mark.let {
                val turn = Math.floorMod(it.get(ROTATE).run { if (isNumber) asInteger() else 0 } + turned, 360)
                if (turn == 0) it.delete(ROTATE) else it.put(ROTATE, turn)
            }
            val stands = standing(old)
            session.reloadPage(id.page)
            session.reloadPage(page)
            val moved = AnnotId(page, number, there.size() - 1)
            val annotation = checkNotNull(find(session.pdfPage(page), moved))
            annotation.modificationDate = Date()
            place(annotation, shape, target, page)
            update(annotation, stands, turned)
            session.pageChanged(page)
            checkNotNull(get(moved)).id
        }
    }

    /** How far a page is turned in the file, in degrees. */
    private fun turnOf(page: Int) = session.pdf!!.findPage(page).getInheritable(ROTATE).let { if (it.isNumber) it.asInteger() else 0 }

    /** The way a stamp stands on its page: the first numbers of the matrix of its drawing. */
    private fun standing(a: PDFAnnotation): List<Float> {
        val m = a.`object`.get(APPEARANCE).get("N").get(MATRIX)
        return if (m.size() == 6) List(4) { m.get(it).asFloat() } else UPRIGHT
    }

    /**
     * Has MuPDF draw [a] after a change. It draws every stamp upright for a page that is not turned, so that a stamp has to be
     * told again how it [stood], and how much further the page is [turned] than the one where it stood like that.
     */
    private fun update(a: PDFAnnotation, stood: List<Float> = standing(a), turned: Int = 0) {
        val rect = a.`object`.get(RECT).let { r -> List(r.size()) { r.get(it).asFloat() } }
        a.update()
        if (isArrow(a)) drawArrow(a)
        if (a.type != PDFAnnotation.TYPE_STAMP) return
        var (x, y, z, w) = stood
        repeat(Math.floorMod(turned, 360) / 90) {
            x = -y.also { y = x }
            z = -w.also { w = z }
        }
        val now = listOf(x, y, z, w)
        val shape = a.`object`.get(APPEARANCE).get("N")
        if (!shape.isStream || now == standing(a)) return
        shape.put(MATRIX, session.pdf!!.newArray().apply { (now + listOf(0f, 0f)).forEach { push(it) } })
        // For a rubber stamp that lies on its side it has found the place too narrow.
        if (abs(y) > abs(x)) a.`object`.put(RECT, session.pdf!!.newArray().apply { rect.forEach { push(it) } })
    }

    /** Whether it is an arrow like those that are made here, and not a dimension line or one with a caption. */
    private fun isArrow(a: PDFAnnotation) = a.type == PDFAnnotation.TYPE_LINE &&
        a.lineEndingStyles.contentEquals(intArrayOf(PDFAnnotation.LINE_ENDING_NONE, PDFAnnotation.LINE_ENDING_CLOSED_ARROW)) &&
        a.color.toArgb().let { it != null && it == a.interiorColor.toArgb() } && a.borderStyle != PDFAnnotation.BORDER_STYLE_DASHED &&
        a.`object`.let { it.get("LL").asFloat() == 0f && !it.get("Cap").asBoolean() }

    /** MuPDF makes the head as large as the line is wide, however short it is. */
    private fun drawArrow(a: PDFAnnotation) {
        val shape = a.`object`
        val (x0, y0, x1, y1) = shape.get("L").let { l -> List(4) { l.get(it).asFloat() } }
        val outline = arrow(PPoint(x0, y0), PPoint(x1, y1), a.borderWidth).ifEmpty { return }
        val box = PRect.bounding(outline).inset(-1f)
        // How much shows through it is told there.
        val resources = shape.get(APPEARANCE).get("N").get("Resources").takeIf { it.isDictionary } ?: session.pdf!!.newDictionary()
        val n = { v: Float -> "%.3f".format(java.util.Locale.ROOT, v) }
        a.setAppearance(Rect(box.x0, box.y0, box.x1, box.y1), resources, Buffer().apply {
            writeLine("/Span <</Alt ($ARROW)>> BDC")
            if (resources.get("ExtGState").get("H").isDictionary) writeLine("/H gs")
            writeLine(a.color.toArgb()!!.toRgbFloats().joinToString(" ", transform = n) + " rg")
            outline.forEachIndexed { i, p -> writeLine("${n(p.x)} ${n(p.y)} ${if (i == 0) "m" else "l"}") }
            writeLine("f")
            writeLine("EMC")
        })
        shape.put(RECT, session.pdf!!.newArray().apply { listOf(box.x0, box.y0, box.x1, box.y1).forEach { push(it) } })
    }

    /** Draws only this annotation, as large as the page is with [scale]. */
    internal fun draw(id: AnnotId, device: Device, scale: Float, oled: Boolean) {
        val a = find(session.pdfPage(id.page), id) ?: return
        if (oled) session.onBlack(id.page, device, scale) { a.run(it, Matrix(scale, scale), null) } else a.run(device, Matrix(scale, scale), null)
    }

    /** Where an annotation and its points are, as one sees it. */
    private class Shape(val info: AnnotInfo, a: PDFAnnotation) {
        val line = if (info.kind == AnnotKind.LINE) a.line else null
        val ink = if (info.kind == AnnotKind.INK) a.inkList else null
        val vertices = if (info.kind == AnnotKind.POLYGON || info.kind == AnnotKind.POLYLINE) a.vertices else null
        val quads = if (info.kind == AnnotKind.REDACT && a.quadPointCount > 0) a.quadPoints.map { it.toPQuad().bounds } else null
    }

    private fun pointsOn(page: Int) = MarkPoints(session.pdf!!, session.pdfPage(page))

    private fun place(a: PDFAnnotation, shape: Shape, target: PRect, page: Int) {
        val info = shape.info
        val from = info.rect
        val sx = if (from.width > 0.01f) target.width / from.width else 1f
        val sy = if (from.height > 0.01f) target.height / from.height else 1f
        fun map(p: Point) = Point(target.x0 + (p.x - from.x0) * sx, target.y0 + (p.y - from.y0) * sy)
        when (info.kind) {
            AnnotKind.LINE -> shape.line?.let { a.setLine(map(it[0]), map(it[1])) }
            AnnotKind.INK -> shape.ink?.let { strokes -> pointsOn(page).setStrokes(a, strokes.map { s -> s.map { map(it).toPPoint() } }) }
            AnnotKind.POLYGON, AnnotKind.POLYLINE -> shape.vertices?.let { all -> pointsOn(page).setCorners(a, all.map { map(it).toPPoint() }) }
            AnnotKind.REDACT -> {
                shape.quads?.let { quads ->
                    fun at(x: Float, y: Float) = map(Point(x, y)).toPPoint()
                    pointsOn(page).setAreas(a, quads.map { PQuad(at(it.x0, it.y0), at(it.x1, it.y0), at(it.x0, it.y1), at(it.x1, it.y1)) })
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

    /** The letters of a page, for [erase]. */
    fun letters(page: Int): List<Letter> = session.structuredText(page).blocks.orEmpty().flatMap { b ->
        b.lines.orEmpty().flatMap { l -> l.chars.orEmpty().map { Letter(it.quad.toPQuad(), Character.isWhitespace(it.c) || Character.isSpaceChar(it.c)) } }
    }

    /**
     * Rubs out what was drawn or marked within [radius] of [path]: the [whole] of it, or only the part that was touched. A
     * shape always goes as a whole. Returns false when nothing was hit.
     * @param kinds what may go
     * @param letters those of the page, which are only needed when a part of a mark goes
     */
    fun erase(page: Int, path: List<PPoint>, radius: Float, whole: Boolean, kinds: Set<AnnotKind> = DRAWN, letters: Lazy<List<Letter>> = lazy { letters(page) }): Boolean {
        val way = PRect.bounding(path).inset(-0.1f)
        val p = session.pdfPage(page)
        // A page full of handwriting has hundreds of them, so each is looked at once only.
        val hits = p.annotations.orEmpty().mapNotNull { a ->
            val kind = AnnotKind.of(a.type)
            if (kind !in kinds || a.flags and (HIDDEN or LOCKED) != 0) return@mapNotNull null
            val reach = radius + (if (kind.isTextMarkup) 0f else if (a.hasBorder()) a.borderWidth else 1f) / 2
            fun isNear(points: List<PPoint>) = points.isNotEmpty() && PRect.bounding(points).inset(-reach).intersects(way)
            /** How to leave what the eraser did not take, or null when it took nothing. */
            fun leave(all: Boolean, rest: () -> Unit): (() -> Unit) = if (all) ({ p.deleteAnnotation(a) }) else rest
            when {
                kind == AnnotKind.INK -> {
                    val all = a.inkList.orEmpty().filter { it.isNotEmpty() }.map { s -> s.map { it.toPPoint() } }
                    if (!isNear(all.flatten())) return@mapNotNull null
                    val left = all.map { erased(it, path, reach) }
                    if (left.all { it == null }) return@mapNotNull null
                    val rest = all.zip(left).flatMap { (stroke, parts) -> if (parts == null) listOf(stroke) else if (whole) emptyList() else parts }
                    leave(rest.isEmpty()) { pointsOn(page).setStrokes(a, rest) }
                }
                kind.isTextMarkup && a.quadPointCount > 0 -> {
                    val all = a.quadPoints.map { it.toPQuad() }
                    val near = all.map { q -> isNear(listOf(q.ul, q.ur, q.ll, q.lr)) }
                    if (near.none { it }) return@mapNotNull null
                    val left = all.zip(near) { q, isNear -> if (isNear) rubbed(q, path, reach, if (whole) emptyList() else letters.value) else null }
                    if (left.all { it == null }) return@mapNotNull null
                    val rest = all.zip(left).flatMap { (q, parts) -> parts ?: listOf(q) }
                    leave(whole || rest.isEmpty()) { pointsOn(page).setAreas(a, rest) }
                }
                else -> {
                    val box = if (a.hasRect()) a.rect.toPRect() else a.bounds.toPRect()
                    val corners = when (kind) {
                        AnnotKind.LINE -> a.line.orEmpty().map { it.toPPoint() }
                        AnnotKind.POLYGON, AnnotKind.POLYLINE -> a.vertices.orEmpty().map { it.toPPoint() }
                        AnnotKind.CIRCLE -> List(ROUND) { i -> (i * 2 * PI / ROUND).let { t -> PPoint(box.centerX + box.width / 2 * cos(t).toFloat(), box.centerY + box.height / 2 * sin(t).toFloat()) } }
                        else -> listOf(PPoint(box.x0, box.y0), PPoint(box.x1, box.y0), PPoint(box.x1, box.y1), PPoint(box.x0, box.y1))
                    }
                    // Pictures, signatures and formulas are stamps in the file, but nobody means them with it.
                    if (kind == AnnotKind.STAMP && (isPicture(a) || !a.`object`.get(FORMULA).isNull)) return@mapNotNull null
                    val isFull = kind == AnnotKind.TEXT || kind == AnnotKind.FREE_TEXT || kind == AnnotKind.STAMP || a.hasInteriorColor() && a.interiorColor.isNotEmpty() && kind != AnnotKind.LINE
                    if (!isNear(corners) || !touches(corners, path, reach, isFull)) return@mapNotNull null
                    leave(true) {}
                }
            }
        }
        if (hits.isEmpty()) return false
        session.edit("Erase") {
            for (change in hits) change()
            session.pageChanged(page)
        }
        return true
    }

    /** Whether a stamp is an image that was put there, which may be called like any other stamp. */
    private fun isPicture(a: PDFAnnotation): Boolean {
        val look = a.`object`.get(APPEARANCE).get("N")
        fun isImage(o: PDFObject) = o.get("Subtype").let { it.isName && it.asName() == "Image" }
        val inside = look.get("Resources").get("XObject")
        return isImage(look) || inside.isDictionary && inside.keys().any { isImage(inside.get(it)) }
    }

    // ---- Redaction and flattening -------------------------------------------------------------

    fun pagesWithRedactions(): List<Int> =
        (0 until session.pageCount).filter { p -> list(p).any { it.kind == AnnotKind.REDACT } }

    /** Permanently removes everything under the redaction marks. Returns the number of changed pages. */
    fun applyRedactions(): Int {
        val pages = pagesWithRedactions()
        if (pages.isEmpty()) return 0
        session.edit("Apply redactions") { pdf ->
            pages.forEach { p ->
                val page = session.pdfPage(p)
                val places = page.annotations.orEmpty().filter { it.type == PDFAnnotation.TYPE_REDACT }.flatMap { a ->
                    if (a.quadPointCount > 0) a.quadPoints.map { it.toPQuad().bounds } else listOf(a.rect.toPRect())
                }
                val traces = Traces(pdf, page.`object`)
                forgetWords(p, places, page, pdf)
                printAt(places, page, pdf, traces)
                val sparing = Sparing(pdf, page, places, drawings = true)
                sparing.prepare()
                page.applyRedactions(
                    true, if (sparing.hasPicture || !sparing.isClear) PDFPage.REDACT_IMAGE_PIXELS else PDFPage.REDACT_IMAGE_NONE,
                    if (sparing.isClear) PDFPage.REDACT_LINE_ART_NONE else PDFPage.REDACT_LINE_ART_REMOVE_IF_TOUCHED, PDFPage.REDACT_TEXT_REMOVE,
                )
                sparing.finish()
                traces.erase()
                session.reloadPage(p)
            }
        }
        return pages.size
    }

    /** Marks can keep the words below them, and the table of contents has those of the headings. What is at the [places] goes there as well. */
    private fun forgetWords(p: Int, places: List<PRect>, page: PDFPage, pdf: PDFDocument) {
        /** Letters at a place, and the whole line that they are from. */
        val words = session.structuredText(p).blocks.orEmpty().flatMap { it.lines.orEmpty().toList() }.flatMap { line ->
            val letters = line.chars.orEmpty().filter { it.c > 32 }
            fun List<StructuredText.TextChar>.text() = joinToString("") { String(Character.toChars(it.c)) }
            places.map { r -> letters.filter { r.contains(it.quad.toPQuad().bounds.let { q -> PPoint(q.centerX, q.centerY) }) }.text() }.filter { it.length > 1 }.map { it to letters.text() }
        }
        if (words.isEmpty()) return
        forgetAbout(words.mapTo(LinkedHashSet()) { it.first }, pdf)
        fun plain(text: String) = text.filterNot { it.isWhitespace() }
        for (a in page.annotations.orEmpty()) if (a.type != PDFAnnotation.TYPE_REDACT && !a.contents.isNullOrBlank() && a.bounds.toPRect().let { r -> places.any(r::intersects) }) {
            val said = plain(a.contents)
            if (words.any { (gone, _) -> said.contains(gone, ignoreCase = true) }) for (key in listOf("Contents", "RC")) a.`object`.delete(key)
        }
        val all = pdf.outlineIterator()
        try {
            var seen = 0
            fun visit(depth: Int) {
                do {
                    val item = all.item() ?: return
                    if (++seen > MOST_TITLES) return
                    val title = plain(item.title.orEmpty())
                    val own = if (title.isEmpty()) emptyList() else words.filter { (_, line) -> line.contains(title, ignoreCase = true) || title.contains(line, ignoreCase = true) }
                    if (own.isNotEmpty() && item.uri?.let(pdf::resolveLink)?.let(pdf::pageNumberFromLocation) == p) {
                        item.title = own.fold(item.title) { left, (gone, _) ->
                            if (gone.contains(title, ignoreCase = true)) LEFT_OUT else left.replace(Regex(gone.map { Regex.escape(it.toString()) }.joinToString("\\s*"), RegexOption.IGNORE_CASE), LEFT_OUT)
                        }
                        all.update(item)
                    }
                    if (depth < MOST_DEPTH) {
                        if (all.down() == OutlineIterator.ITERATOR_AT_ITEM) visit(depth + 1)
                        all.up()
                    }
                } while (all.next() == OutlineIterator.ITERATOR_AT_ITEM)
            }
            visit(0)
        } finally {
            all.destroy()
        }
    }

    /** The title, the author and the keywords of the document can have the words that are [gone], too. Here only whole words count: "in" is no reason to change "Training". */
    private fun forgetAbout(gone: Set<String>, pdf: PDFDocument) {
        val told = gone.map { word ->
            Regex("(?<![\\p{L}\\p{N}])" + word.map { Regex.escape(it.toString()) }.joinToString("\\s*") + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        }
        fun without(text: String) = told.fold(text) { left, word -> left.replace(word, LEFT_OUT) }.split(PARTS).joinToString("") { part ->
            // What was blacked out can also be more than what is told here.
            val plain = part.filterNot { it.isWhitespace() }
            if (plain.length > 3 && gone.any { it.contains(plain, ignoreCase = true) }) LEFT_OUT else part
        }
        val info = pdf.trailer.get("Info")
        if (info.isDictionary) for (key in info.keys()) {
            val text = info.get(key).takeIf { it.isString }?.asString() ?: continue
            val left = without(text)
            if (left != text) info.put(key, pdf.newString(left))
        }
        // The same once more, as XML. Nobody needs it to read the document.
        val root = pdf.trailer.get("Root")
        val xml = root.get("Metadata").takeIf { it.isStream } ?: return
        val text = runCatching { xml.readStream().let { String(it, if (it.size > 1 && it[1] == 0.toByte()) Charsets.UTF_16LE else if (it.isNotEmpty() && it[0] == 0.toByte()) Charsets.UTF_16BE else Charsets.UTF_8) } }.getOrDefault("")
        val values = text.replace(TAGS) { tag -> VALUES.findAll(tag.value).joinToString("\n", "\n", "\n") { it.groupValues[2] } }
            .replace(ENTITIES) { e -> e.groupValues[1].let { n -> NAMED[n] ?: (if (n.startsWith("#x")) n.drop(2).toIntOrNull(16) else n.drop(1).toIntOrNull())?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } } ?: e.value }
        if (values.lines().any { it.isNotBlank() && !it.startsWith("http") && without(it) != it }) root.delete("Metadata")
    }

    /**
     * Makes fields, pictures and writing at these [places] a part of the page itself. Otherwise they would stay on top of the
     * black, where black letters are only hidden from the eye.
     */
    private fun printAt(places: List<PRect>, page: PDFPage, pdf: PDFDocument, traces: Traces) {
        val all = page.annotations.orEmpty().filter { AnnotKind.of(it.type) in PRINTED } + page.widgets.orEmpty()
        val touched = all.filter { a -> a.bounds.toPRect().let { r -> places.any(r::intersects) } }
        if (touched.isEmpty()) return
        val resources = pdf.copy(page.`object`.getInheritable("Resources"))
        val drawings = pdf.copy(resources.get("XObject"))
        val names = generateSequence(1) { it + 1 }.map { "FDPa$it" }.filter { drawings.get(it).isNull }.iterator()
        val ops = StringBuilder("\nQ\n")
        for (a in touched) {
            val o = a.`object`
            val looks = o.get("AP").get("N")
            val look = if (looks.isStream) looks else o.get("AS").takeIf { it.isName }?.let { looks.get(it.asName()) }
            if (look != null && look.isStream && a.flags and HIDDEN == 0) {
                val name = names.next()
                drawings.put(name, look)
                // How its drawing is laid into its place, as the format has it.
                val box = look.numbers("BBox", 4)?.let { (x0, y0, x1, y1) ->
                    PRect.bounding(listOf(PPoint(x0, y0), PPoint(x1, y0), PPoint(x0, y1), PPoint(x1, y1)).map(look.matrix::apply))
                }
                val to = o.numbers("Rect", 4)?.let { (x0, y0, x1, y1) -> PRect.bounding(listOf(PPoint(x0, y0), PPoint(x1, y1))) }
                if (box != null && to != null && box.width > 0 && box.height > 0) {
                    val (sx, sy) = to.width / box.width to to.height / box.height
                    ops.append("q ")
                    for (v in listOf(sx, 0f, 0f, sy, to.x0 - box.x0 * sx, to.y0 - box.y0 * sy)) ops.append(String.format(Locale.ROOT, "%.5f ", v))
                    ops.append("cm /$name Do Q\n")
                }
            }
            page.deleteAnnotation(a)
            traces.forget(o)
        }
        resources.put("XObject", drawings)
        page.`object`.put("Resources", resources)
        val old = page.`object`.get("Contents")
        val parts = pdf.newArray()
        fun add(text: String) = parts.append(pdf.addStream(Buffer().also { it.writeBytes(text.toByteArray(Charsets.ISO_8859_1)) }))
        add("q\n")
        if (old.isArray) for (i in 0 until old.size()) parts.append(old.get(i)) else if (old.isStream) parts.append(old)
        add(ops.toString())
        page.`object`.put("Contents", parts)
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
            update(a, UPRIGHT, turnOf(page))
            session.pageChanged(page)
            AnnotId(page, a.`object`.asIndirect(), p.annotations.size - 1)
        }

    private fun change(id: AnnotId, label: String, block: (PDFAnnotation, AnnotInfo) -> Unit) {
        val info = get(id) ?: return
        session.edit(label) {
            val a = find(session.pdfPage(id.page), id) ?: return@edit
            // First, because after any change to a stamp MuPDF would draw it anew.
            val stands = standing(a)
            a.modificationDate = Date()
            block(a, info)
            update(a, stands)
            session.pageChanged(id.page)
        }
    }

    private fun find(page: PDFPage, id: AnnotId): PDFAnnotation? {
        val all = page.annotations.orEmpty()
        if (id.objectNumber != 0) return all.firstOrNull { it.`object`.asIndirect() == id.objectNumber }
        return all.getOrNull(id.index)
    }

    private fun AnnotId.matches(o: AnnotId) =
        page == o.page && if (o.objectNumber != 0) objectNumber == o.objectNumber else index == o.index

    private fun describe(page: Int, index: Int, a: PDFAnnotation): AnnotInfo? {
        val flags = a.flags
        if (flags and HIDDEN != 0) return null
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
            locked = flags and LOCKED != 0,
            points = points,
            formula = if (kind == AnnotKind.STAMP) a.`object`.get(FORMULA)?.takeIf { it.isString }?.asString() else null,
        )
    }

    private fun freeTextRect(page: Int, at: PPoint, contents: String, size: Float): PRect {
        val bounds = session.page(page).bounds.toPRect()
        val font = Font(session.fonts.fontPath(FontFamily.SANS, bold = false, italic = false, office = false))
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

    internal companion object {
        /** What the drawing of an arrow is called in the file. */
        const val ARROW = "Arrow"
        private const val HIDDEN = PDFAnnotation.IS_HIDDEN or PDFAnnotation.IS_NO_VIEW
        /** What can tell something that has to be blacked out. Shapes, notes and marks on text do not. */
        private val PRINTED = setOf(AnnotKind.STAMP, AnnotKind.INK, AnnotKind.FREE_TEXT, AnnotKind.OTHER)
        /** Stands for blacked out words in the table of contents. */
        private const val LEFT_OUT = "…"
        /** Between keywords. */
        private val PARTS = Regex("(?=[,;])|(?<=[,;])")
        private val TAGS = Regex("<[^>]*>")
        private val VALUES = Regex("=\\s*([\"'])(.*?)\\1")
        private val ENTITIES = Regex("&(#x?[0-9a-fA-F]+|[a-z]+);")
        private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")
        private const val MOST_TITLES = 10_000
        private const val MOST_DEPTH = 20
        private const val LOCKED = PDFAnnotation.IS_LOCKED or PDFAnnotation.IS_READ_ONLY
        private const val NOTE_SIZE = 20f
        private val GAP = Regex(" {2,}")
        /** What an eraser takes that is not meant for one kind only. Texts, notes, stamps and pictures were put there with more care. */
        val DRAWN = setOf(AnnotKind.INK, AnnotKind.HIGHLIGHT, AnnotKind.UNDERLINE, AnnotKind.SQUIGGLY, AnnotKind.STRIKEOUT, AnnotKind.LINE, AnnotKind.SQUARE, AnnotKind.CIRCLE, AnnotKind.POLYGON, AnnotKind.POLYLINE)
        /** So many corners make a circle. */
        private const val ROUND = 48
        private const val ANNOTS = "Annots"
        private const val ROTATE = "Rotate"
        private const val RECT = "Rect"
        private const val MATRIX = "Matrix"
        private const val ANSWERS = "IRT"
        private val UPRIGHT = listOf(1f, 0f, 0f, 1f)
        private val UNCOUNTED = setOf("Link", "Popup", "Widget")
        private const val APPEARANCE = "AP"
        private const val FORMULA = "FDPFormula"
        private const val BLACK = 0xFF000000.toInt()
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
