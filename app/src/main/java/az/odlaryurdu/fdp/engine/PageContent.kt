package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.hypot

/**
 * What the operators of a page draw, piece by piece and with the place of each, so that single pieces can be moved or
 * made longer without drawing them anew. All boxes are in page space.
 */
internal class PageContent(page: PDFPage) {

    enum class Kind { TEXT, PATH, PICTURE, FORM }

    /**
     * Something that is drawn by the bytes [from] until [to].
     * @property ctm transform in force there, from local to default user space
     * @property resume the matrix of the line of text it is in, null for everything but text
     * @property start where the first letter of a text begins; null when the text goes on where the last one ended
     * @property isPlain whether it only has lines and rectangles
     * @property pattern name of what fills it when that has its own place on the page, like a gradient
     * @property isBound whether that cannot move with it
     */
    class Piece(
        val kind: Kind, val from: Int, val to: Int, val ctm: Affine, val box: PRect, val clips: List<Clip>,
        val resume: Affine? = null, val start: PPoint? = null, val isPlain: Boolean = false, val pattern: String? = null, val isBound: Boolean = false,
        val form: PDFObject? = null, val inner: Stream? = null,
    )

    /** What limits the drawing of [pieces]: an area, or a mask when [box] is null. */
    class Clip(val from: Int, val to: Int, val ctm: Affine, val box: PRect?, val isPlain: Boolean) {
        val pieces = ArrayList<Piece>()
    }

    private enum class Mark { SAVE, RESTORE }

    /**
     * The operators of the page or of a drawing in it; [parts] are pieces, clips and marks in their order, and [end] is the
     * transform behind all of them.
     */
    class Stream(val bytes: ByteArray, val resources: PDFObject?, val parts: List<Any>, val start: Affine, val end: Affine) {
        val pieces: Sequence<Piece> get() = parts.asSequence().filterIsInstance<Piece>()
    }

    private val toPage = Affine.from(page.transform)
    private val toPdf = toPage.inverted()
    private val pageObject = page.`object`

    /** Drawings read so far. One that draws itself, over and over, must not keep the reader busy for ever. */
    private var drawings = 0

    /** False when the page does something that is not understood here. */
    var isClear = true
        private set

    val root: Stream = pageObject.get("Contents").let { contents ->
        val streams = if (contents.isArray) List(contents.size()) { contents.get(it) } else listOf(contents)
        if (streams.any { !it.isStream }) isClear = false
        val bytes = streams.filter { it.isStream }.map { it.readStream() }.fold(ByteArray(0)) { all, next -> if (all.isEmpty()) next else all + '\n'.code.toByte() + next }
        read(bytes, pageObject.getInheritable("Resources"), IDENTITY, emptyList(), 0)
    }

    /** Everything that is drawn; the parts of a drawing instead of the drawing when [isOpen] says so. */
    fun pieces(isOpen: (Piece) -> Boolean): List<Piece> {
        val result = ArrayList<Piece>()
        fun add(stream: Stream) {
            for (p in stream.pieces) if (p.inner != null && isOpen(p)) add(p.inner) else result += p
        }
        add(root)
        return result
    }

    private class State(var ctm: Affine, var clips: List<Clip>, var size: Float = 0f, var stretch: Float = 1f, var rise: Float = 0f, var leading: Float = 0f, var pattern: String? = null, var isBound: Boolean = false, var drawsBound: Boolean = false, var clipsText: Boolean = false) {
        fun copy() = State(ctm, clips, size, stretch, rise, leading, pattern, isBound, drawsBound, clipsText)
    }

    private fun read(bytes: ByteArray, resources: PDFObject?, ctm: Affine, clips: List<Clip>, depth: Int): Stream {
        val parts = ArrayList<Any>()
        var state = State(ctm, clips)
        val stack = ArrayDeque<State>()
        val operands = ArrayList<Any?>()
        var line = IDENTITY
        var isPositioned = true
        var inText = false
        var pathFrom = -1
        var path = ArrayList<PPoint>()
        var isPlain = true
        var clipsNext = false
        val reader = OperatorReader(bytes)

        fun onPage(p: PPoint) = toPage.apply(state.ctm.apply(p))
        fun add(piece: Piece) {
            parts += piece
            piece.clips.forEach { it.pieces += piece }
        }
        /** The part of [box] that can be seen. */
        fun seen(box: PRect) = state.clips.fold(box) { b, c -> c.box?.let(b::within) ?: b }
        fun unit() = PRect.bounding(listOf(PPoint(0f, 0f), PPoint(1f, 0f), PPoint(0f, 1f), PPoint(1f, 1f)).map(::onPage))
        var pictureFrom = -1

        while (true) {
            val at = reader.skipSpace()
            val token = reader.next() ?: break
            if (token !is OperatorReader.Operator) {
                operands += token.takeUnless { it === OperatorReader.OTHER }
                continue
            }
            val from = reader.operandStart.takeIf { operands.isNotEmpty() } ?: at
            fun num(i: Int) = operands.getOrNull(i) as? Float ?: 0f
            fun name() = (operands.lastOrNull() as? OperatorReader.Name)?.text
            fun begin() { if (pathFrom < 0) pathFrom = from }
            when (token.name) {
                "q" -> { stack.addLast(state.copy()); parts += Mark.SAVE }
                "Q" -> if (stack.isNotEmpty()) { state = stack.removeLast(); parts += Mark.RESTORE }
                "cm" -> state.ctm = Affine(num(0), num(1), num(2), num(3), num(4), num(5)).then(state.ctm)
                "gs" -> if (resources?.get("ExtGState")?.get(name().orEmpty())?.get("SMask")?.isDictionary == true) {
                    if (inText) isClear = false
                    Clip(from, reader.at, state.ctm, null, false).let { parts += it; state.clips += it }
                }
                "re" -> {
                    begin()
                    for (x in listOf(num(0), num(0) + num(2))) for (y in listOf(num(1), num(1) + num(3))) path += onPage(PPoint(x, y))
                }
                "m", "l", "c", "v", "y" -> {
                    begin()
                    if (token.name != "m" && token.name != "l") isPlain = false
                    for (i in 0 until operands.size - 1 step 2) path += onPage(PPoint(num(i), num(i + 1)))
                }
                "W", "W*" -> clipsNext = true
                "n", "f", "F", "f*", "S", "s", "B", "B*", "b", "b*" -> {
                    if (path.isNotEmpty()) {
                        val box = PRect.bounding(path)
                        val isPainted = token.name != "n"
                        if (clipsNext) {
                            if (isPainted) isClear = false
                            Clip(pathFrom, reader.at, state.ctm, seen(box), isPlain).let { parts += it; state.clips += it }
                        } else if (isPainted) add(Piece(Kind.PATH, pathFrom, reader.at, state.ctm, seen(box), state.clips, isPlain = isPlain,
                            pattern = state.pattern.takeIf { token.name != "S" && token.name != "s" },
                            isBound = state.isBound && token.name.lowercase() != "s" || state.drawsBound && token.name[0] !in "fF"))
                    }
                    path = ArrayList()
                    pathFrom = -1
                    isPlain = true
                    clipsNext = false
                }
                "sh" -> add(Piece(Kind.PICTURE, from, reader.at, state.ctm, seen(EVERYWHERE), state.clips))
                "BI" -> pictureFrom = from
                "ID" -> add(Piece(Kind.PICTURE, if (pictureFrom >= 0) pictureFrom else from, reader.at, state.ctm, seen(unit()), state.clips))
                "Do" -> {
                    val drawing = resources?.get("XObject")?.get(name().orEmpty())
                    if (drawing == null || !drawing.isStream || drawing.get("Subtype").asName() != "Form") add(Piece(Kind.PICTURE, from, reader.at, state.ctm, seen(unit()), state.clips))
                    else {
                        val own = drawing.get("Resources").takeIf { it.isDictionary }
                        val within = drawing.matrix.then(state.ctm)
                        val frame = drawing.numbers("BBox", 4)?.let { (x0, y0, x1, y1) ->
                            PRect.bounding(listOf(PPoint(x0, y0), PPoint(x1, y0), PPoint(x0, y1), PPoint(x1, y1)).map { toPage.apply(within.apply(it)) })
                        } ?: EVERYWHERE
                        val inner = if (depth < DEEPEST && drawings++ < MOST_DRAWINGS) read(drawing.readStream(), own ?: resources, within, state.clips, depth + 1) else null
                        val drawn = inner?.pieces?.map { it.box }?.filter { it.width >= 0 && it.height >= 0 }?.reduceOrNull(PRect::union)
                        // Without resources of its own it is not clear what the names in it mean, so it stays whole.
                        add(Piece(Kind.FORM, from, reader.at, state.ctm, seen(if (drawn == null) frame else frame.within(drawn)), state.clips, form = drawing, inner = inner.takeIf { own != null && drawing.isIndirect }))
                    }
                }
                "scn" -> { state.pattern = name(); state.isBound = state.pattern != null && operands.size > 1 }
                "rg", "g", "k", "cs", "sc" -> { state.pattern = null; state.isBound = false }
                "SCN" -> state.drawsBound = name() != null
                "RG", "G", "K", "CS", "SC" -> state.drawsBound = false
                "BT" -> { line = IDENTITY; isPositioned = true; inText = true }
                "ET" -> { inText = false; if (state.clipsText) isClear = false }
                "TL" -> state.leading = num(0)
                "Tf" -> state.size = num(1)
                "Tz" -> state.stretch = num(0) / 100
                "Ts" -> state.rise = num(0)
                "Tr" -> state.clipsText = num(0) >= 4
                "Tm" -> { line = Affine(num(0), num(1), num(2), num(3), num(4), num(5)); isPositioned = true }
                "Td", "TD" -> {
                    if (token.name == "TD") state.leading = -num(1)
                    line = Affine(1f, 0f, 0f, 1f, num(0), num(1)).then(line)
                    isPositioned = true
                }
                "T*" -> { line = Affine(1f, 0f, 0f, 1f, 0f, -state.leading).then(line); isPositioned = true }
                "Tj", "TJ", "'", "\"" -> {
                    val before = line
                    if (token.name.length == 1) {
                        line = Affine(1f, 0f, 0f, 1f, 0f, -state.leading).then(line)
                        isPositioned = true
                    }
                    val lead = -ContentStream.leadOf(bytes, from, reader.at) / 1000 * state.size * state.stretch
                    val start = if (isPositioned) onPage(line.apply(PPoint(lead, state.rise))) else null
                    val tall = line.then(state.ctm).let { hypot(it.c, it.d) } * state.size
                    add(Piece(Kind.TEXT, from, reader.at, state.ctm, start?.let { PRect(it.x, it.y - tall, it.x, it.y) } ?: NOWHERE, state.clips, resume = before, start = start))
                    isPositioned = false
                }
            }
            operands.clear()
        }
        return Stream(bytes, resources, parts, ctm, state.ctm)
    }

    // ---- Changing -----------------------------------------------------------------------------

    /**
     * What happens to a piece: it moves down by [down] when [grows] is false, else it gets longer by that. A path with a [cut] gets
     * longer there: what it has above that stays as it is, and what it has below goes down.
     */
    data class Change(val down: Float, val top: Float = 0f, val height: Float = 0f, val cut: Float? = null) {
        val grows get() = height > 0f
        /** The same in page space. */
        val matrix get() = if (grows) ((height + down) / height).let { k -> Affine(1f, 0f, 0f, k, 0f, top - top * k) } else Affine(1f, 0f, 0f, 1f, 0f, down)
    }

    /** Draws the page again with [changes], which are for pieces and clips. */
    fun write(pdf: PDFDocument, changes: (Any) -> Change?) {
        val (bytes, resources) = changed(pdf, root, changes) ?: return
        pageObject.put("Contents", pdf.addStream(Buffer().also { it.writeBytes(bytes) }))
        if (resources != null) pageObject.put("Resources", resources)
    }

    /** Null when nothing changes; the resources are null when they stay the same. */
    private fun changed(pdf: PDFDocument, stream: Stream, changes: (Any) -> Change?): Pair<ByteArray, PDFObject?>? {
        val out = java.io.ByteArrayOutputStream(stream.bytes.size + 1024)
        var copied = 0
        var isChanged = false
        fun copyTo(at: Int) { out.write(stream.bytes, copied, at - copied); copied = at }
        // Some operators stand right behind each other, with nothing between them.
        fun put(text: String) { isChanged = true; out.write("\n$text".toByteArray(Charsets.ISO_8859_1)) }
        var now = 0f
        val saved = ArrayDeque<Float>()
        var drawings: PDFObject? = null
        var patterns: PDFObject? = null
        fun unused(all: PDFObject, name: String) = generateSequence(1) { it + 1 }.map { "$name$it" }.first { all.get(it).isNull }
        /** The operator that turns the transform [from] into [to], both in page space and on top of [ctm]. */
        fun turn(ctm: Affine, from: Affine, to: Affine): String {
            fun full(a: Affine) = ctm.then(toPage).then(a).then(toPdf)
            val m = full(to).then(full(from).inverted())
            return listOf(m.a, m.b, m.c, m.d, m.e, m.f).joinToString(" ", postfix = " cm\n", transform = ::number)
        }
        fun move(y: Float) = Affine(1f, 0f, 0f, 1f, 0f, y)
        for (part in stream.parts) {
            when (part) {
                Mark.SAVE -> saved.addLast(now)
                Mark.RESTORE -> now = saved.removeLast()
                is Clip -> {
                    val change = changes(part)
                    if (change?.grows == true) {
                        copyTo(part.from)
                        put(turn(part.ctm, move(now), change.matrix))
                        copyTo(part.to)
                        put(turn(part.ctm, change.matrix, move(now)))
                    } else if ((change?.down ?: 0f) != now) {
                        copyTo(part.from)
                        put(turn(part.ctm, move(now), move(change?.down ?: 0f)))
                        now = change?.down ?: 0f
                    }
                }
                is Piece -> {
                    // Text that goes on where the last one ended has to stay with it.
                    val change = if (part.resume != null && part.start == null) continue else changes(part)
                    val pattern = part.pattern?.let { stream.resources?.get("Pattern")?.get(it) }?.takeIf { it.isDictionary && change != null }
                    if (change?.grows == true || pattern != null) {
                        copyTo(part.from)
                        val path = change!!.cut?.let { longer(stream.bytes, part, it, change.down - now, -now) }
                        put("q " + if (path == null) turn(part.ctm, move(now), change.matrix) else "\n")
                        if (pattern != null) {
                            val all = patterns ?: pdf.copy(stream.resources!!.get("Pattern")).also { patterns = it }
                            val name = unused(all, "FDPp")
                            val shift = stream.start.then(toPage).then(change.matrix).then(toPdf).then(stream.start.inverted())
                            all.put(name, moved(pdf, pattern, shift))
                            put("/Pattern cs /$name scn\n")
                        }
                        if (path == null) copyTo(part.to) else { put(path); copied = part.to }
                        put("Q\n")
                        continue
                    }
                    val down = change?.down ?: 0f
                    if (down != now) {
                        copyTo(part.from)
                        val text = part.resume?.let { m -> "ET " to listOf(m.a, m.b, m.c, m.d, m.e, m.f).joinToString(" ", "BT ", " Tm\n", transform = ::number) }
                        put(text?.first.orEmpty() + turn(part.ctm, move(now), move(down)) + text?.second.orEmpty())
                        now = down
                        }
                    val inner = part.inner?.let { changed(pdf, it, changes) } ?: continue
                    val all = drawings ?: pdf.copy(stream.resources!!.get("XObject")).also { drawings = it }
                    val name = unused(all, "FDPm")
                    all.put(name, drawing(pdf, part, inner, changes))
                    copyTo(part.from)
                    put("/$name Do\n")
                    copied = part.to
                }
            }
        }
        if (!isChanged) return null
        copyTo(stream.bytes.size)
        if (now != 0f) put(turn(stream.end, move(now), move(0f)))
        if (drawings == null && patterns == null) return out.toByteArray() to null
        return out.toByteArray() to pdf.copy(stream.resources!!).also { own ->
            drawings?.let { own.put("XObject", it) }
            patterns?.let { own.put("Pattern", it) }
        }
    }

    /**
     * The path of [piece] with new points: those below [cut] go down by [below] and the others by [above]. So a frame gets longer
     * while its lines stay as thick and its corners as round as they are. Null when there is something in it that is not part of a path.
     */
    private fun longer(bytes: ByteArray, piece: Piece, cut: Float, below: Float, above: Float): String? {
        val own = piece.ctm.then(toPage)
        val back = own.inverted()
        val result = StringBuilder()
        val figure = ArrayList<Pair<String, List<PPoint>>>()
        fun finish() {
            val points = figure.flatMap { it.second }
            // A level line goes down as a whole.
            val line = if (points.isEmpty()) null else PRect.bounding(points).takeIf { it.height < THIN }?.centerY
            fun down(p: PPoint) = if ((line ?: p.y) > cut) below else above
            fun put(name: String, all: List<PPoint>, by: (PPoint) -> Float) {
                for (p in all) back.apply(PPoint(p.x, p.y + by(p))).let { result.append(number(it.x)).append(' ').append(number(it.y)).append(' ') }
                result.append(name).append('\n')
            }
            var at: PPoint? = null
            for ((name, all) in figure) {
                val from = at
                // At the end of a figure the pen goes back to its beginning.
                val end = all.lastOrNull() ?: points.firstOrNull()
                val whole = if (from == null || end == null || all.size < 2) null else {
                    // Where a corner goes over into an upright side, that side can get longer, and the corner stays round.
                    val (upper, lower) = listOf(from to all[0], end to all[all.size - 2]).sortedBy { it.first.y }
                    fun isUpright(side: Pair<PPoint, PPoint>) = abs(side.first.x - side.second.x) < 0.01f && abs(side.first.y - side.second.y) > 0.01f
                    if (down(upper.first) == down(lower.first)) null else if (isUpright(upper)) below else if (isUpright(lower)) above else null
                }
                if (whole == null) put(name, all, ::down) else {
                    if (whole != down(from!!)) put("l", listOf(from)) { whole }
                    put(name, all) { whole }
                    if (whole != down(end!!)) put("l", listOf(end), ::down)
                }
                at = end
            }
            figure.clear()
        }
        val reader = OperatorReader(bytes.copyOfRange(piece.from, piece.to))
        val numbers = ArrayList<Float>()
        while (true) {
            reader.skipSpace()
            val token = reader.next() ?: return result.toString()
            if (token is Float) { numbers += token; continue }
            val name = (token as? OperatorReader.Operator)?.name
            if (numbers.size != when (name) { "m", "l" -> 2; "v", "y", "re" -> 4; "c" -> 6; "h", "f", "F", "f*", "S", "s", "B", "B*", "b", "b*" -> 0; else -> return null }) return null
            val points = numbers.chunked(2) { (x, y) -> own.apply(PPoint(x, y)) }
            when (name) {
                "m" -> { finish(); figure += name to points }
                "l", "c", "v", "y", "h" -> figure += name to points
                "re" -> {
                    finish()
                    val (x, y, w, h) = numbers
                    listOf(PPoint(x, y), PPoint(x + w, y), PPoint(x + w, y + h), PPoint(x, y + h)).forEachIndexed { i, p -> figure += (if (i == 0) "m" else "l") to listOf(own.apply(p)) }
                    figure += "h" to emptyList()
                    finish()
                }
                else -> { finish(); result.append(name).append('\n') }
            }
            numbers.clear()
        }
    }

    /** A copy of [pattern] that stands where [shift] takes it. */
    private fun moved(pdf: PDFDocument, pattern: PDFObject, shift: Affine): PDFObject {
        val new = if (pattern.isStream) pdf.addStream(Buffer().also { it.writeBytes(pattern.readStream()) }) else pdf.newDictionary()
        for (key in pattern.keys()) if (key !in ContentWriter.PACKING) new.put(key, pattern.get(key))
        val m = pattern.matrix.then(shift)
        new.put("Matrix", pdf.newArray().also { a -> listOf(m.a, m.b, m.c, m.d, m.e, m.f).forEach(a::push) })
        return new
    }

    /** A copy of the drawing of [piece] with other operators; what it shows may stand on other pages too. */
    private fun drawing(pdf: PDFDocument, piece: Piece, inner: Pair<ByteArray, PDFObject?>, changes: (Any) -> Change?): PDFObject {
        val old = piece.form!!
        val new = pdf.addStream(Buffer().also { it.writeBytes(inner.first) })
        for (key in old.keys()) if (key !in ContentWriter.PACKING) new.put(key, old.get(key))
        inner.second?.let { new.put("Resources", it) }
        // The frame of the drawing has to let the moved parts be seen.
        val down = piece.inner!!.pieces.maxOfOrNull { changes(it)?.down ?: 0f } ?: 0f
        val box = old.numbers("BBox", 4)
        if (box != null && down > 0f) {
            val own = old.matrix.then(piece.ctm).then(toPage)
            val (x0, y0, x1, y1) = box
            val corners = listOf(PPoint(x0, y0), PPoint(x1, y0), PPoint(x0, y1), PPoint(x1, y1))
            val back = own.inverted()
            val all = PRect.bounding(corners + corners.map { back.apply(own.apply(it).let { p -> PPoint(p.x, p.y + down) }) })
            new.put("BBox", pdf.newArray().also { a -> listOf(all.x0, all.y0, all.x1, all.y1).forEach(a::push) })
        }
        return new
    }

    private fun number(v: Float): String = BigDecimal(v.toDouble()).setScale(6, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()

    companion object {
        /** What is lower than this is a line and no frame. */
        const val THIN = 2.5f
        private val IDENTITY = Affine(1f, 0f, 0f, 1f, 0f, 0f)
        private val EVERYWHERE = PRect(-1e6f, -1e6f, 1e6f, 1e6f)
        private val NOWHERE = PRect(0f, 0f, -1f, -1f)
        private const val DEEPEST = 4
        private const val MOST_DRAWINGS = 400
    }
}
