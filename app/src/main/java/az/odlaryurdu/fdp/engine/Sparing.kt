package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.hypot

/**
 * MuPDF takes letters out of a page by writing all of its operators anew, and what stays is not quite what it was:
 * - What follows such a letter in the same string moves into its place, for the width of the letter is forgotten.
 * - Where letters are made narrower or wider, the room between them changes a second time.
 * - Letters drawn with an outline get one of the usual width.
 * - A page that says itself what its colours are no longer does.
 *
 * So the operators are first written in a way that none of this happens to. They draw the same.
 *
 * @param places where letters are to be taken out, in page space
 * @param drawings whether to take out drawings there as well. MuPDF takes every one that touches the place, which can be
 *   the background of the whole page. Here only those go that have a point at the place, like the outlines of letters or a
 *   curve. What just passes through can be seen on both sides of the place and tells nothing about it. The words that a part
 *   of the page stands for go as well, which some programs write in front of it for screen readers and for copying.
 */
internal class Sparing(private val pdf: PDFDocument, private val page: PDFPage, private val places: List<PRect>, private val drawings: Boolean = false) {

    /** The places with all of one line in one, for there is one for every letter when text is changed. */
    private val lines = ArrayList<PRect>().also { all ->
        for (r in places) if (all.isNotEmpty() && abs(all.last().centerY - r.centerY) < 1f) all[all.lastIndex] = all.last().union(r) else all += r
    }
    private val toPage = Affine.from(page.transform)
    private val before = page.`object`.getInheritable("Resources")

    /** False when the page draws more than can be looked at. */
    var isClear = true
        private set
    /** Whether a picture with something to see in it is at one of the places, and not only one that is a single colour there. */
    var hasPicture = false
        private set
    private var forms = 0
    /** How often something at one of the places has come by. */
    private var met = 0

    /** Call before letters are taken out. */
    fun prepare() {
        val contents = page.`object`.get("Contents")
        val parts = (if (contents.isArray) List(contents.size()) { contents.get(it) } else listOf(contents)).filter { it.isStream }
        // The operators can be spread over several streams. They are one text all the same.
        val bytes = parts.map { it.readStream() }.reduceOrNull { all, next -> all + '\n'.code.toByte() + next } ?: return
        val (new, resources) = written(bytes, before, IDENTITY, 0) ?: return
        page.`object`.put("Contents", stream(new))
        if (resources != null) page.`object`.put("Resources", resources)
    }

    /** Call afterwards. */
    fun finish() {
        val own = before?.get("ColorSpace")?.takeIf { it.isDictionary } ?: return
        val colours = COLOURS.filter { !own.get(it).isNull }
        val after = page.`object`.getInheritable("Resources")?.takeIf { it.isDictionary } ?: return
        if (colours.isEmpty()) return
        if (!after.get("ColorSpace").isDictionary) after.put("ColorSpace", pdf.newDictionary())
        val all = after.get("ColorSpace")
        for (name in colours) if (all.get(name).isNull) all.put(name, own.get(name))
    }

    private class Font(val codeSize: Int, val isVertical: Boolean)

    /**
     * @property pen how wide lines are
     * @property isLost whether that was said in the way that MuPDF forgets for letters
     */
    private data class State(
        var ctm: Affine, var leading: Float = 0f, var size: Float = 0f, var stretch: Float = 1f, var rise: Float = 0f, var mode: Int = 0,
        var font: Font? = null, var pen: Float = 1f, var isLost: Boolean = false,
    )

    /** A part of a drawing that begins anew, and where its operators are. */
    private class Outline(val from: Int, val isBox: Boolean) {
        var to = from
        /** Whether one of its points is at a place. */
        var isAtPlace = false
    }

    /** A part of the page that stands for something: the operator it begins with, and what had been [met] until then. */
    private class Part(val from: Int, val to: Int, val met: Int, val list: String?)

    private class Change(val from: Int, val to: Int, val text: String)

    /** The operators and the resources, which are null when they stay the same; null when nothing has to change. */
    private fun written(bytes: ByteArray, resources: PDFObject?, ctm: Affine, depth: Int): Pair<ByteArray, PDFObject?>? {
        val changes = ArrayList<Change>()
        fun replace(from: Int, to: Int, text: String) { changes += Change(from, to, text) }
        val own = HashMap<String, PDFObject>()
        /** Gives [value] a name among the resources of this [kind]. */
        fun name(kind: String, value: PDFObject): String {
            val all = own.getOrPut(kind) { pdf.copy(resources?.get(kind)) }
            return generateSequence(1) { it + 1 }.map { "FDPs$it" }.first { all.get(it).isNull }.also { all.put(it, value) }
        }
        val pens = HashMap<Float, String>()
        val fonts = HashMap<String, Font>()
        var state = State(ctm)
        val stack = ArrayDeque<State>()
        val operands = ArrayList<Any?>()
        var line = IDENTITY
        val parts = ArrayDeque<Part>()
        fun end(part: Part) {
            if (!drawings || met == part.met) return
            val own = part.list?.let { resources?.get("Properties")?.get(it) }?.takeIf { it.isDictionary }
            val start = String(bytes, part.from, part.to - part.from, Charsets.ISO_8859_1)
            val tag = TAG.find(start)?.value.orEmpty()
            // With the last of these, the list is a file that tells the same.
            if (part.list != null && tag == "/AF") replace(part.from, part.to, "$tag BMC")
            else if (part.list == null && "<<" in start) replace(part.from, part.to, NUMBER.find(start.replace(STRING, ""))?.let { "$tag <<${it.value}>> BDC" } ?: "$tag BMC")
            else if (own != null && Traces.TOLD.any { !own.get(it).isNull }) {
                replace(part.from, part.to, "$tag /${name("Properties", pdf.copy(own).also { new -> Traces.TOLD.forEach(new::delete) })} BDC")
            }
        }
        val outlines = ArrayList<Outline>()
        var clips = false
        val reader = OperatorReader(bytes)
        while (true) {
            val at = reader.skipSpace()
            val token = reader.next() ?: break
            if (token !is OperatorReader.Operator) {
                operands += token.takeUnless { it === OperatorReader.OTHER }
                continue
            }
            val from = reader.operandStart.takeIf { operands.isNotEmpty() } ?: at
            fun num(i: Int) = operands.getOrNull(i) as? Float ?: 0f
            fun named() = (operands.lastOrNull { it is OperatorReader.Name } as? OperatorReader.Name)?.text.orEmpty()
            fun outline(points: List<PPoint>, isNew: Boolean) {
                if (!drawings) return
                if (isNew || outlines.isEmpty()) outlines += Outline(from, token.name == "re")
                outlines.last().to = reader.at
                if (points.any { p -> toPage.apply(state.ctm.apply(p)).let { on -> places.any { it.contains(on) } } }) outlines.last().isAtPlace = true
            }
            when (token.name) {
                "q" -> stack.addLast(state.copy())
                "Q" -> stack.removeLastOrNull()?.let { state = it }
                "cm" -> state.ctm = Affine(num(0), num(1), num(2), num(3), num(4), num(5)).then(state.ctm)
                "w" -> { state.pen = num(0); state.isLost = true }
                "gs" -> resources?.get("ExtGState")?.get(named())?.takeIf { it.isDictionary }?.let { more ->
                    more.get("LW").let { if (it.isNumber) { state.pen = it.asFloat(); state.isLost = false } }
                    more.get("Font").let { if (it.isArray) { state.font = null; state.size = it.get(1).asFloat() } }
                }
                "re" -> outline(listOf(PPoint(num(0), num(1)), PPoint(num(0) + num(2), num(1)), PPoint(num(0) + num(2), num(1) + num(3)), PPoint(num(0), num(1) + num(3))), isNew = true)
                "m", "l", "c", "v", "y" -> outline((0 until operands.size - 1 step 2).map { PPoint(num(it), num(it + 1)) }, isNew = token.name == "m")
                "h" -> outline(emptyList(), isNew = false)
                "W", "W*" -> clips = true
                "n", "f", "F", "f*", "S", "s", "B", "B*", "b", "b*" -> {
                    // Letters can also be what a picture or a colour is seen through. A box is only where that ends.
                    val gone = outlines.filter { it.isAtPlace && !(clips && it.isBox) }
                    gone.forEachIndexed { i, it -> replace(it.from, it.to, if (clips && i == 0 && gone.size == outlines.size) "0 0 0 0 re" else "") }
                    if (gone.isNotEmpty() && gone.size == outlines.size) replace(from, reader.at, "n")
                    if (gone.isNotEmpty()) met++
                    outlines.clear()
                    clips = false
                }
                "BI" -> if (isAtPlace(state.ctm)) { hasPicture = true; met++ }
                "Do" -> {
                    val drawing = resources?.get("XObject")?.get(named())
                    if (drawing != null && drawing.isStream) when (drawing.get("Subtype").takeIf { it.isName }?.asName()) {
                        "Image" -> if (isAtPlace(state.ctm, drawing.get("Width").asInteger(), drawing.get("Height").asInteger())) { hasPicture = true; met++ }
                        "Form" -> if (depth >= DEEPEST || ++forms > MOST_FORMS) isClear = false else {
                            val within = drawing.matrix.then(state.ctm)
                            written(drawing.readStream(), drawing.get("Resources").takeIf { it.isDictionary } ?: resources, within, depth + 1)?.let { (inner, names) ->
                                // The drawing may stand on other pages too.
                                val new = stream(inner)
                                for (key in drawing.keys()) if (key !in ContentWriter.PACKING) new.put(key, drawing.get(key))
                                if (names != null) new.put("Resources", names)
                                replace(from, reader.at, "/${name("XObject", new)} Do")
                            }
                        }
                    }
                }
                "BMC", "BDC" -> parts.addLast(Part(from, reader.at, met, (operands.getOrNull(1) as? OperatorReader.Name)?.text))
                "EMC" -> parts.removeLastOrNull()?.let(::end)
                "BT" -> line = IDENTITY
                "TL" -> state.leading = num(0)
                "Tf" -> {
                    state.size = num(1)
                    state.font = named().let { fonts.getOrPut(it) { fontOf(resources?.get("Font")?.get(it)) } }
                }
                "Tz" -> state.stretch = num(0) / 100
                "Ts" -> state.rise = num(0)
                "Tr" -> state.mode = num(0).toInt()
                "Tm" -> line = Affine(num(0), num(1), num(2), num(3), num(4), num(5))
                "Td", "TD" -> {
                    if (token.name == "TD") state.leading = -num(1)
                    line = Affine(1f, 0f, 0f, 1f, num(0), num(1)).then(line)
                }
                "T*" -> line = Affine(1f, 0f, 0f, 1f, 0f, -state.leading).then(line)
                "Tj", "TJ", "'", "\"" -> {
                    if (token.name.length == 1) line = Affine(1f, 0f, 0f, 1f, 0f, -state.leading).then(line)
                    val pen = if (state.isLost && state.mode in OUTLINED) state.pen else null
                    val text = loose(bytes, from, reader.at, token.name, state, line)
                    if (pen != null) {
                        val more = pens.getOrPut(pen) { name("ExtGState", pdf.newDictionary().also { it.put("LW", pen) }) }
                        replace(from, reader.at, "/$more gs " + (text ?: String(bytes, from, reader.at - from, Charsets.ISO_8859_1)))
                        state.isLost = false
                    } else if (text != null) replace(from, reader.at, text)
                }
            }
            operands.clear()
        }
        // Some parts are never ended.
        parts.forEach(::end)
        if (changes.isEmpty()) return null
        val out = ByteArrayOutputStream(bytes.size + 1024)
        var copied = 0
        for (change in changes.sortedBy { it.from }) {
            out.write(bytes, copied, change.from - copied)
            // Some operators stand right behind each other, with nothing between them.
            out.write("\n${change.text}\n".toByteArray(Charsets.ISO_8859_1))
            copied = change.to
        }
        out.write(bytes, copied, bytes.size - copied)
        return out.toByteArray() to if (own.isEmpty()) null else pdf.copy(resources).also { new -> own.forEach { (kind, all) -> new.put(kind, all) } }
    }

    /** The operator that shows text, with every letter in a string of its own, or null when it can stay as it is. */
    private fun loose(bytes: ByteArray, from: Int, to: Int, operator: String, state: State, line: Affine): String? {
        val isStretched = abs(state.stretch - 1f) > 0.0001f
        val font = state.font
        val parts = font != null && font.codeSize > 0 && isAtPlace(state, line)
        if (parts) met++
        if (!parts && !isStretched) return null
        val shown = OperatorReader.shown(bytes, from, to) ?: return null
        val items = if (!parts) shown.items else shown.items.flatMap { item ->
            val size = font!!.codeSize
            if (item !is ByteArray || item.size <= size || item.size % size != 0) listOf(item) else List(item.size / size) { item.copyOfRange(it * size, it * size + size) }
        }
        if (items.size == shown.items.size && (!isStretched || items.size < 2)) return null
        fun written(item: Any) = if (item is ByteArray) item.joinToString("", "<", ">") { "${HEX[it.toInt() shr 4 and 15]}${HEX[it.toInt() and 15]}" } else " $item "
        val lead = when (operator) {
            "'" -> "T* "
            "\"" -> "${shown.numbers.getOrElse(0) { "0" }} Tw ${shown.numbers.getOrElse(1) { "0" }} Tc T* "
            else -> ""
        }
        return lead + if (isStretched) items.joinToString(" ") { if (it is ByteArray) "${written(it)} Tj" else "[${written(it)}] TJ" }
        else items.joinToString("", "[", "] TJ", transform = ::written)
    }

    /** Whether text that is shown now can have letters at one of the places. */
    private fun isAtPlace(state: State, line: Affine): Boolean {
        if (lines.isEmpty() || state.font?.isVertical == true) return lines.isNotEmpty()
        val m = line.then(state.ctm).then(toPage)
        val long = hypot(m.a, m.b)
        if (long < 1e-6f) return true
        val start = m.apply(PPoint(0f, state.rise))
        // Where on the line it is depends on the letters before it. The signs of formulas can be much taller than their font.
        val near = hypot(m.c, m.d) * abs(state.size) * 3
        return lines.any { r ->
            val off = r.corners.map { ((it.x - start.x) * m.b - (it.y - start.y) * m.a) / long }
            off.min() < near && off.max() > -near
        }
    }

    /** Whether a picture of this many dots is at one of the places and has more than one of them there. */
    private fun isAtPlace(ctm: Affine, across: Int = Int.MAX_VALUE, down: Int = Int.MAX_VALUE): Boolean {
        val m = ctm.then(toPage)
        val box = PRect.bounding(listOf(PPoint(0f, 0f), PPoint(1f, 0f), PPoint(0f, 1f), PPoint(1f, 1f)).map(m::apply))
        val dot = minOf(hypot(m.a, m.b) / across.coerceAtLeast(1), hypot(m.c, m.d) / down.coerceAtLeast(1))
        return places.any { it.intersects(box) && dot < maxOf(it.width, it.height) }
    }

    private fun fontOf(font: PDFObject?): Font {
        val way = font?.takeIf { it.isDictionary }?.get("Encoding")
        return Font(font.codeSize, way != null && way.isName && way.asName().endsWith("V"))
    }

    private fun stream(bytes: ByteArray): PDFObject = pdf.addStream(Buffer().also { it.writeBytes(bytes) })

    companion object {
        private val IDENTITY = Affine(1f, 0f, 0f, 1f, 0f, 0f)
        private const val DEEPEST = 8
        private const val MOST_FORMS = 2000
        private const val HEX = "0123456789ABCDEF"
        private val COLOURS = listOf("DefaultGray", "DefaultRGB", "DefaultCMYK")
        /** The ways of drawing letters that have a line around them. */
        private val OUTLINED = setOf(1, 2, 5, 6)
        private val TAG = Regex("/[^\\s()<>\\[\\]{}/%]*")
        private val STRING = Regex("""\((?:[^\\()]++|\\.)*+\)|<[0-9A-Fa-f\s]*+>""", RegexOption.DOT_MATCHES_ALL)
        /** Which part of the page's outline it is. */
        private val NUMBER = Regex("/MCID\\s+\\d+")
        private val PRect.corners get() = listOf(PPoint(x0, y0), PPoint(x1, y0), PPoint(x0, y1), PPoint(x1, y1))
    }
}

/** A dictionary with the same entries, to change some of them only here. */
internal fun PDFDocument.copy(dictionary: PDFObject?): PDFObject =
    newDictionary().also { new -> if (dictionary != null && dictionary.isDictionary) for (key in dictionary.keys()) new.put(key, dictionary.get(key)) }

/** The [count] numbers of the array [key], or null when it is not one of that many. */
internal fun PDFObject.numbers(key: String, count: Int): List<Float>? =
    get(key).takeIf { it.isArray && it.size() == count }?.let { all -> List(count) { all.get(it).asFloat() } }

/** How a drawing lies on what it is drawn on. */
internal val PDFObject.matrix get() = numbers("Matrix", 6)?.let { Affine(it[0], it[1], it[2], it[3], it[4], it[5]) } ?: Affine(1f, 0f, 0f, 1f, 0f, 0f)

/** How many bytes a letter has in a font, 0 when that is not clear. */
internal val PDFObject?.codeSize: Int
    get() = when {
        this == null || !isDictionary -> 0
        get("Subtype").asName() != "Type0" -> 1
        get("Encoding").let { it.isName && (it.asName() == "Identity-H" || it.asName() == "Identity-V") } -> 2
        else -> 0
    }
