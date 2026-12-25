package az.odlaryurdu.fdp.engine.word.old

import java.io.IOException

/** Goes through a list of changes to a look ("sprms"), of which every one has a number and a value. */
internal inline fun changes(list: Bytes, each: (code: Int, value: Bytes) -> Unit) {
    var i = 0
    while (i + 2 <= list.size) {
        val code = list.u16(i)
        i += 2
        val length = when (code ushr 13) {
            0, 1 -> 1
            2, 4, 5 -> 2
            3 -> 4
            7 -> 3
            else -> when {
                i >= list.size -> return
                code == T_DEF_TABLE -> if (i + 2 > list.size) return else list.u16(i) + 1
                // With very many tab stops the length has no room in its byte.
                code == P_CHANGE_TABS && list.u8(i) == 255 -> {
                    val gone = list.u8(i + 1)
                    3 + 4 * gone + 3 * list.u8(i + 2 + 4 * gone)
                }
                else -> list.u8(i) + 1
            }
        }
        // The last one may be cut off, which Word does not mind either.
        if (i + length > list.size) return
        each(code, list.part(i, length))
        i += length
    }
}

internal const val T_DEF_TABLE = 0xD608
private const val P_CHANGE_TABS = 0xC615

/** A colour as RRGGBB, or null for the usual one. */
private fun color(v: Bytes, at: Int): String? =
    if (v.u8(at + 3) == 0xFF) null else "%02X%02X%02X".format(v.u8(at), v.u8(at + 1), v.u8(at + 2))

private val COLORS = arrayOf(
    null, "000000", "0000FF", "00FFFF", "00FF00", "FF00FF", "FF0000", "FFFF00", "FFFFFF",
    "000080", "008080", "008000", "800080", "800000", "808000", "808080", "C0C0C0",
)
private val MARKERS = arrayOf(
    "none", "black", "blue", "cyan", "green", "magenta", "red", "yellow", "white",
    "darkBlue", "darkCyan", "darkGreen", "darkMagenta", "darkRed", "darkYellow", "darkGray", "lightGray",
)
/** How much of the front colour a pattern shows, in percent. */
private val PATTERNS = intArrayOf(0, 100, 5, 10, 20, 25, 30, 40, 50, 60, 70, 75, 80, 90)

/** The colour that a pattern of two colours gives from a distance. "" when there is none. */
private fun shade(front: String?, back: String?, pattern: Int): String {
    if (pattern == 0 || pattern == 0xFFFF) return back.orEmpty()
    val share = PATTERNS.getOrNull(pattern) ?: 35
    val f = (front ?: "000000").toInt(16)
    val b = (back ?: "FFFFFF").toInt(16)
    fun mix(shift: Int) = ((f shr shift and 0xFF) * share + (b shr shift and 0xFF) * (100 - share)) / 100
    return "%02X%02X%02X".format(mix(16), mix(8), mix(0))
}

internal fun shade(v: Bytes, at: Int) = shade(color(v, at), color(v, at + 4), v.u16(at + 8))
internal fun oldShade(v: Int) = shade(COLORS.getOrNull(v and 31), COLORS.getOrNull(v shr 5 and 31), v shr 10)

/** A line of a border. [kind] is what Word calls it in a DOCX file. */
internal class Border(val kind: String, val width: Int, val color: String?, val space: Int) {
    fun xml(name: String, cell: Boolean = false) = """<w:$name w:val="$kind" w:sz="$width"${if (cell) "" else " w:space=\"$space\""} w:color="${color ?: "auto"}"/>"""

    companion object {
        private val KINDS = mapOf(
            1 to "single", 2 to "thick", 3 to "double", 5 to "single", 6 to "dotted", 7 to "dashed", 8 to "dotDash", 9 to "dotDotDash", 10 to "triple",
            11 to "thinThickSmallGap", 12 to "thickThinSmallGap", 13 to "thinThickThinSmallGap", 14 to "thinThickMediumGap", 15 to "thickThinMediumGap",
            16 to "thinThickThinMediumGap", 17 to "thinThickLargeGap", 18 to "thickThinLargeGap", 19 to "thinThickThinLargeGap", 20 to "wave", 21 to "doubleWave",
            22 to "dashSmallGap", 23 to "dashDotStroked", 24 to "threeDEmboss", 25 to "threeDEngrave", 26 to "outset", 27 to "inset",
        )

        /** Says that a cell has no line here, whatever its table says. */
        val NONE = Border("nil", 0, null, 0)

        private fun of(kind: Int, width: Int, color: String?, space: Int) =
            if (kind == 0 || kind == 0xFF) null else Border(KINDS[kind] ?: "single", width.coerceIn(2, 96), color, space)

        /** The way of Word 97, four bytes long. */
        fun old(v: Bytes, at: Int) = if (v.i32(at) == -1) null else of(v.u8(at + 1), v.u8(at), COLORS.getOrNull(v.u8(at + 2)), v.u8(at + 3) and 31)

        /** The way of Word 2000 and later, eight bytes long. */
        fun of(v: Bytes, at: Int) = if (v.i32(at + 4) == -1) null else of(v.u8(at + 5), v.u8(at + 4), color(v, at), v.u8(at + 6) and 31)
    }
}

/** The look of letters: only what is said about them, the rest comes from the style. */
internal class RunProperties {
    var style: Int? = null
    /** By their names in a DOCX file. 0x80 stands for "as in the style", 0x81 for its opposite. */
    val switches = LinkedHashMap<String, Int>()
    private var fonts = arrayOfNulls<Int>(4)
    /** The font of plain letters, when these have one of their own. */
    val letterFont get() = fonts[2] ?: fonts[0]
    private var size: Int? = null
    private var sizeOther: Int? = null
    private var color: String? = null
    private var underline: String? = null
    private var underlineColor: String? = null
    private var marker: String? = null
    private var lift: Int? = null
    private var position: Int? = null
    private var spacing: Int? = null
    private var scale: Int? = null
    private var kern: Int? = null
    private var shade: String? = null
    private var border: Border? = null

    var special = false
    var isData = false
    var isObject = false
    /** Where a picture is, or the number of an embedded object. */
    var place: Int? = null
    var symbol: Pair<Int, Int>? = null
    var isDeleted = false

    fun apply(list: Bytes) = changes(list) { code, v ->
        when (code) {
            0x4A30 -> style = v.u16(0)
            // Back to the style. What the letter stands for stays.
            0x2A33 -> reset()
            in SWITCHES -> switches[SWITCHES.getValue(code)] = v.u8(0)
            0x2A53 -> switches["dstrike"] = v.u8(0)
            0x085A -> switches["rtl"] = v.u8(0)
            0x4A4F -> fonts[0] = v.u16(0)
            0x4A50 -> fonts[1] = v.u16(0)
            0x4A51 -> fonts[2] = v.u16(0)
            0x4A5E -> fonts[3] = v.u16(0)
            0x4A43 -> size = v.u16(0)
            0x4A61 -> sizeOther = v.u16(0)
            0x2A42 -> color = COLORS.getOrNull(v.u8(0)) ?: "auto"
            0x6870 -> color = color(v, 0) ?: "auto"
            0x2A3E -> underline = UNDERLINES[v.u8(0)] ?: "single"
            0x6877 -> underlineColor = color(v, 0)
            0x2A0C -> marker = MARKERS.getOrNull(v.u8(0))
            0x2A48 -> lift = v.u8(0)
            0x4845 -> position = v.s16(0)
            0x8840 -> spacing = v.s16(0)
            0x4852 -> scale = v.u16(0)
            0x484B -> kern = v.u16(0)
            0x4866 -> shade = oldShade(v.u16(0))
            0xCA71 -> if (v.size >= 11) shade = shade(v, 1)
            0x6865 -> border = Border.old(v, 0)
            0xCA72 -> if (v.size >= 9) border = Border.of(v, 1)
            0x0855 -> special = v.u8(0) == 1
            0x0806 -> isData = v.u8(0) == 1
            0x080A -> isObject = v.u8(0) == 1
            0x6A03 -> place = v.i32(0)
            0x6A09 -> symbol = v.u16(0) to v.u16(2)
            0x0800 -> isDeleted = v.u8(0) == 1
        }
    }

    private fun reset() {
        switches.clear()
        fonts = arrayOfNulls(4)
        size = null; sizeOther = null; color = null; underline = null; underlineColor = null; marker = null; lift = null
        position = null; spacing = null; scale = null; kern = null; shade = null; border = null
    }

    /** @param styled whether a switch is on in the style */
    fun xml(font: (Int) -> String?, styles: (Int) -> String?, styled: (String) -> Boolean, look: Boolean = true) = buildString {
        style?.let(styles)?.let { append("""<w:rStyle w:val="$it"/>""") }
        if (fonts.any { it != null }) {
            append("<w:rFonts")
            listOf("ascii" to 0, "hAnsi" to 2, "eastAsia" to 1, "cs" to 3).forEach { (name, i) -> fonts[i]?.let(font)?.let { append(""" w:$name="$it"""") } }
            append("/>")
        }
        fun switch(name: String) = switches[name]?.let {
            val on = when (it) { 0 -> false; 1 -> true; 0x81 -> !styled(name); else -> return@let }
            append(if (on) "<w:$name/>" else "<w:$name w:val=\"0\"/>")
        }
        // Word wants them in this order.
        for (name in BEFORE) switch(name)
        color?.let { append("""<w:color w:val="$it"/>""") }
        if (look) {
            spacing?.let { append("""<w:spacing w:val="$it"/>""") }
            scale?.let { append("""<w:w w:val="${it.coerceIn(1, 600)}"/>""") }
            kern?.let { append("""<w:kern w:val="$it"/>""") }
            position?.let { append("""<w:position w:val="$it"/>""") }
        }
        size?.let { append("""<w:sz w:val="${it.coerceIn(2, 3276)}"/>""") }
        (sizeOther ?: size)?.let { append("""<w:szCs w:val="${it.coerceIn(2, 3276)}"/>""") }
        marker?.let { append("""<w:highlight w:val="$it"/>""") }
        underline?.let { append("""<w:u w:val="$it"${underlineColor?.let { c -> " w:color=\"$c\"" }.orEmpty()}/>""") }
        border?.let { append(it.xml("bdr")) }
        shade?.let { append("""<w:shd w:val="clear" w:color="auto" w:fill="${it.ifEmpty { "auto" }}"/>""") }
        lift?.let { append("""<w:vertAlign w:val="${if (it == 1) "superscript" else if (it == 2) "subscript" else "baseline"}"/>""") }
        switch("rtl")
    }.let { if (it.isEmpty()) "" else "<w:rPr>$it</w:rPr>" }

    /** In half points. */
    val height get() = size
    val fill get() = color?.takeIf { it != "auto" }

    private companion object {
        val SWITCHES = mapOf(
            0x0835 to "b", 0x085C to "bCs", 0x0836 to "i", 0x085D to "iCs", 0x083B to "caps", 0x083A to "smallCaps", 0x0837 to "strike",
            0x0838 to "outline", 0x0839 to "shadow", 0x0858 to "emboss", 0x0854 to "imprint", 0x083C to "vanish",
        )
        val BEFORE = listOf("b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss", "imprint", "vanish")
        val UNDERLINES = mapOf(
            0 to "none", 1 to "single", 2 to "words", 3 to "double", 4 to "dotted", 6 to "thick", 7 to "dash", 9 to "dotDash", 10 to "dotDotDash", 11 to "wave",
            20 to "dottedHeavy", 23 to "dashedHeavy", 25 to "dashDotHeavy", 26 to "dashDotDotHeavy", 27 to "wavyHeavy", 39 to "dashLong", 43 to "wavyDouble", 55 to "dashLongHeavy",
        )
    }
}

/** The look of a paragraph, in the same way. */
internal class ParagraphProperties {
    var style: Int? = null
    var inTable = false
    var endsRow = false
    var depth: Int? = null
    var endsInnerCell = false
    var endsInnerRow = false
    var list: Int? = null
    var level: Int? = null
    private var align: Int? = null
    private var keepLines: Boolean? = null
    private var keepNext: Boolean? = null
    private var pageBreak: Boolean? = null
    private var widows: Boolean? = null
    private var bidi: Boolean? = null
    private var contextual: Boolean? = null
    private var outline: Int? = null
    private var left: Int? = null
    private var right: Int? = null
    private var first: Int? = null
    private var line: Pair<Int, Boolean>? = null
    private var before: Int? = null
    private var after: Int? = null
    private var beforeAuto: Boolean? = null
    private var afterAuto: Boolean? = null
    private val borders = LinkedHashMap<String, Border?>()
    private var shade: String? = null
    /** A frame that the paragraph stands in, apart from the text around it. */
    private val frame = HashMap<Int, Int>()
    /** By their places; null takes one of the style away. */
    private val tabs = java.util.TreeMap<Int, Int?>()

    /** @param more reads what had no room beside the text */
    fun apply(list: Bytes, more: (Int) -> Bytes?): Unit = changes(list) { code, v ->
        when (code) {
            0x4600 -> style = v.u16(0)
            0x2403, 0x2461 -> align = v.u8(0)
            0x2405 -> keepLines = v.u8(0) != 0
            0x2406 -> keepNext = v.u8(0) != 0
            0x2407 -> pageBreak = v.u8(0) != 0
            0x2431 -> widows = v.u8(0) != 0
            0x2441 -> bidi = v.u8(0) != 0
            0x246D -> contextual = v.u8(0) != 0
            0x2640 -> outline = v.u8(0)
            0x260A -> level = v.u8(0).coerceAtMost(8)
            // Beyond these numbers it only says that there was a list once.
            0x460B -> this.list = v.u16(0).takeIf { it < 2047 } ?: 0
            0x840F, 0x845E -> left = v.s16(0)
            0x840E, 0x845D -> right = v.s16(0)
            0x8411, 0x8460 -> first = v.s16(0)
            0x6412 -> line = v.s16(0) to (v.s16(2) == 1)
            0xA413 -> before = v.u16(0)
            0xA414 -> after = v.u16(0)
            0x245B -> beforeAuto = v.u8(0) != 0
            0x245C -> afterAuto = v.u8(0) != 0
            0x2416 -> inTable = v.u8(0) != 0
            0x2417 -> endsRow = v.u8(0) != 0
            0x6649 -> depth = v.i32(0)
            0x244B -> endsInnerCell = v.u8(0) != 0
            0x244C -> endsInnerRow = v.u8(0) != 0
            in 0x6424..0x6428 -> borders[SIDES[code - 0x6424]] = Border.old(v, 0)
            in 0xC64E..0xC652 -> if (v.size >= 9) borders[SIDES[code - 0xC64E]] = Border.of(v, 1)
            0x442D -> shade = oldShade(v.u16(0))
            0xC64D -> if (v.size >= 11) shade = shade(v, 1)
            0xC60D, P_CHANGE_TABS -> changeTabs(v, close = code == P_CHANGE_TABS)
            0x261B, 0x2423 -> frame[code] = v.u8(0)
            0x8418, 0x8419, 0x841A, 0x842E, 0x842F -> frame[code] = v.s16(0)
            0x442B -> frame[code] = v.u16(0)
            0x6645, 0x6646 -> more(v.i32(0))?.let { apply(it) { null } }
        }
    }

    private fun changeTabs(v: Bytes, close: Boolean) {
        val gone = v.u8(1)
        for (i in 0 until gone) tabs[v.s16(2 + 2 * i)] = null
        val at = 2 + gone * if (close) 4 else 2
        val new = v.u8(at)
        for (i in 0 until new) tabs[v.s16(at + 1 + 2 * i)] = v.u8(at + 1 + 2 * new + i)
    }

    /** @param end what else belongs to the end of the properties */
    fun xml(styles: (Int) -> String?, lists: Int, end: String = "", inStyle: Boolean = false) = buildString {
        fun switch(name: String, on: Boolean?) { if (on != null) append(if (on) "<w:$name/>" else "<w:$name w:val=\"0\"/>") }
        if (!inStyle) style?.let(styles)?.let { append("""<w:pStyle w:val="$it"/>""") }
        switch("keepNext", keepNext)
        switch("keepLines", keepLines)
        switch("pageBreakBefore", pageBreak)
        frame(this)
        switch("widowControl", widows)
        if (level != null || list != null) {
            append("<w:numPr>")
            level?.let { append("""<w:ilvl w:val="$it"/>""") }
            list?.let { append("""<w:numId w:val="${if (it <= lists) it else 0}"/>""") }
            append("</w:numPr>")
        }
        if (borders.isNotEmpty()) {
            append("<w:pBdr>")
            for (side in SIDES) if (side in borders) append(borders[side]?.xml(side) ?: """<w:$side w:val="nil"/>""")
            append("</w:pBdr>")
        }
        shade?.let { append("""<w:shd w:val="clear" w:color="auto" w:fill="${it.ifEmpty { "auto" }}"/>""") }
        if (tabs.isNotEmpty()) {
            append("<w:tabs>")
            for ((at, kind) in tabs) {
                val filled = kind?.let { listOf(null, "dot", "hyphen", "underscore", "heavy", "middleDot").getOrNull(it shr 3 and 7) }
                val align = kind?.let { listOf("left", "center", "right", "decimal", "bar").getOrNull(it and 7) ?: "left" } ?: "clear"
                append("""<w:tab w:val="$align"${filled?.let { " w:leader=\"$it\"" }.orEmpty()} w:pos="$at"/>""")
            }
            append("</w:tabs>")
        }
        switch("bidi", bidi)
        if (listOf(line, before, after, beforeAuto, afterAuto).any { it != null }) {
            append("<w:spacing")
            before?.let { append(""" w:before="$it"""") }
            beforeAuto?.let { append(""" w:beforeAutospacing="${if (it) 1 else 0}"""") }
            after?.let { append(""" w:after="$it"""") }
            afterAuto?.let { append(""" w:afterAutospacing="${if (it) 1 else 0}"""") }
            line?.let { (high, multiple) -> append(""" w:line="${kotlin.math.abs(high)}" w:lineRule="${if (multiple) "auto" else if (high < 0) "exact" else "atLeast"}"""") }
            append("/>")
        }
        if (listOf(left, right, first).any { it != null }) {
            append("<w:ind")
            left?.let { append(""" w:left="$it"""") }
            right?.let { append(""" w:right="$it"""") }
            first?.let { append(if (it < 0) """ w:hanging="${-it}"""" else """ w:firstLine="$it"""") }
            append("/>")
        }
        switch("contextualSpacing", contextual)
        align?.let { append("""<w:jc w:val="${when (it) { 1 -> "center"; 2 -> "right"; 3, 4, 5, 7, 8, 9 -> "both"; else -> "left" }}"/>""") }
        outline?.takeIf { it in 0..9 }?.let { append("""<w:outlineLvl w:val="$it"/>""") }
        append(end)
    }.let { if (it.isEmpty()) "" else "<w:pPr>$it</w:pPr>" }

    private fun frame(to: StringBuilder) {
        val x = frame[0x8418] ?: 0
        val y = frame[0x8419] ?: 0
        val width = frame[0x841A] ?: 0
        if (x == 0 && y == 0 && width == 0) return
        val base = frame[0x261B] ?: 0
        to.append("<w:framePr")
        if (width > 0) to.append(""" w:w="$width"""")
        frame[0x442B]?.takeIf { it != 0 }?.let { to.append(""" w:h="${it and 0x7FFF}" w:hRule="${if (it and 0x8000 != 0) "atLeast" else "exact"}"""") }
        frame[0x842F]?.takeIf { it > 0 }?.let { to.append(""" w:hSpace="$it"""") }
        frame[0x842E]?.takeIf { it > 0 }?.let { to.append(""" w:vSpace="$it"""") }
        to.append(""" w:wrap="${when (frame[0x2423]) { 1 -> "notBeside"; 3 -> "none"; else -> "around" }}"""")
        to.append(""" w:vAnchor="${listOf("margin", "page", "text").getOrElse(base shr 4 and 3) { "text" }}" w:hAnchor="${listOf("text", "margin", "page").getOrElse(base shr 6 and 3) { "text" }}"""")
        // Some numbers stand for a side.
        to.append(when (x) { 0 -> ""; -4 -> " w:xAlign=\"center\""; -8 -> " w:xAlign=\"right\""; -12 -> " w:xAlign=\"inside\""; -16 -> " w:xAlign=\"outside\""; else -> " w:x=\"$x\"" })
        to.append(when (y) { 0 -> ""; -4 -> " w:yAlign=\"top\""; -8 -> " w:yAlign=\"center\""; -12 -> " w:yAlign=\"bottom\""; else -> " w:y=\"$y\"" })
        to.append("/>")
    }

    private companion object {
        val SIDES = listOf("top", "left", "bottom", "right", "between")
    }
}

internal class CellProperties(val flags: Int, val borders: Array<Border?>) {
    var shade = ""
    val isFirst get() = flags and 1 != 0
    val isMerged get() = flags and 2 != 0 && !isFirst
    /** 1 for the first one of cells that are merged downwards, 2 for the others. */
    val down get() = when (flags shr 5 and 3) { 0 -> 0; 1 -> 2; else -> 1 }
    val align get() = flags shr 7 and 3
    val turned get() = flags shr 2 and 7
}

/** The look of a row of a table. */
internal class RowProperties {
    /** Where the cells begin and end. */
    var edges = IntArray(0)
    var cells = emptyList<CellProperties>()
    var height = 0
    var isHead = false
    var isWhole = false
    var margin = 108
    var align = 0
    /** Top, left, bottom, right, and between rows and columns. */
    private var borders = arrayOfNulls<Border>(6)

    fun apply(list: Bytes) {
        val later = ArrayList<() -> Unit>()
        changes(list) { code, v ->
            when (code) {
                T_DEF_TABLE -> define(v)
                0x5400, 0x548A -> align = v.u16(0)
                0x9602 -> margin = v.s16(0).coerceIn(0, 2000)
                0x3403, 0x3466 -> isWhole = v.u8(0) != 0
                0x3404 -> isHead = v.u8(0) != 0
                0x9407 -> height = v.s16(0)
                0xD605 -> for (i in 0 until minOf(6, (v.size - 1) / 4)) borders[i] = Border.old(v, 1 + 4 * i)
                0xD613 -> for (i in 0 until minOf(6, (v.size - 1) / 8)) borders[i] = Border.of(v, 1 + 8 * i)
                0xD609 -> later += { for (i in 0 until (v.size - 1) / 2) cells.getOrNull(i)?.shade = oldShade(v.u16(1 + 2 * i)) }
                0xD612, 0xD616, 0xD60C -> {
                    val from = when (code) { 0xD612 -> 0; 0xD616 -> 22; else -> 44 }
                    later += { for (i in 0 until (v.size - 1) / 10) cells.getOrNull(from + i)?.shade = shade(v, 1 + 10 * i) }
                }
                0xD620, 0xD62F -> if (v.size >= 8) {
                    val line = if (code == 0xD620) cellLine(v, 4, old = true) else if (v.size >= 12) cellLine(v, 4, old = false) else null
                    val (from, to, sides) = Triple(v.u8(1), v.u8(2), v.u8(3))
                    later += { for (i in from until to) cells.getOrNull(i)?.let { c -> for (s in 0 until 4) if (sides shr s and 1 != 0) c.borders[s] = line } }
                }
            }
        }
        later.forEach { it() }
    }

    private fun define(v: Bytes) {
        val n = v.u8(2)
        if (n == 0 || n > 64) throw IOException("Damaged document")
        edges = IntArray(n + 1) { v.s16(3 + 2 * it) }
        // Later cells may say nothing about themselves.
        val at = 3 + 2 * (n + 1)
        cells = List(n) { i ->
            val c = at + 20 * i
            if (c + 20 <= v.size) CellProperties(v.u16(c), Array(4) { cellLine(v, c + 4 + 4 * it, old = true) }) else CellProperties(0, arrayOfNulls(4))
        }
    }

    /** What a cell says about a line of its own; null when it says nothing. */
    private fun cellLine(v: Bytes, at: Int, old: Boolean) =
        if (v.i32(if (old) at else at + 4) == -1) Border.NONE else if (old) Border.old(v, at) else Border.of(v, at)

    /** The line on a side of a cell: its own one, or the one of the table. */
    fun border(cell: Int, last: Int, side: Int, isTop: Boolean, isBottom: Boolean): Border? = (cells[cell].borders[side] ?: when (side) {
        0 -> borders[if (isTop) 0 else 4]
        1 -> borders[if (cell == 0) 1 else 5]
        2 -> borders[if (isBottom) 2 else 4]
        else -> borders[if (last == cells.lastIndex) 3 else 5]
    }).takeIf { it !== Border.NONE }
}

/** The paper of a part of the document. */
internal class SectionProperties {
    private var kind = 2
    var hasTitle = false
    private var columns = 1
    private var gap = 720
    private var evenly = true
    private val widths = java.util.TreeMap<Int, Int>()
    private val gaps = java.util.TreeMap<Int, Int>()
    private var numbers = 0
    private var restarts = false
    private var first = 1
    private var line = false
    private var landscape = false
    private var width = 12240
    private var height = 15840
    private var left = 1800
    private var right = 1800
    private var top = 1440
    private var bottom = 1440
    private var gutter = 0
    private var header = 720
    private var footer = 720
    private var middle = 0
    private var bidi = false

    fun apply(list: Bytes) = changes(list) { code, v ->
        when (code) {
            0x3009 -> kind = v.u8(0)
            0x300A -> hasTitle = v.u8(0) != 0
            0x500B -> columns = (v.u16(0) + 1).coerceIn(1, 45)
            0x900C -> gap = v.u16(0)
            0x3005 -> evenly = v.u8(0) != 0
            0xF203 -> widths[v.u8(0)] = v.u16(1)
            0xF204 -> gaps[v.u8(0)] = v.u16(1)
            0x300E -> numbers = v.u8(0)
            0x3011 -> restarts = v.u8(0) != 0
            0x501C -> first = v.u16(0)
            0x7044 -> first = v.i32(0)
            0x3019 -> line = v.u8(0) != 0
            0x301A -> middle = v.u8(0)
            0x301D -> landscape = v.u8(0) == 2
            0xB01F -> width = v.u16(0)
            0xB020 -> height = v.u16(0)
            0xB021 -> left = v.u16(0)
            0xB022 -> right = v.u16(0)
            0x9023 -> top = v.s16(0)
            0x9024 -> bottom = v.s16(0)
            0xB025 -> gutter = v.u16(0)
            0xB017 -> header = v.u16(0)
            0xB018 -> footer = v.u16(0)
            0x3228 -> bidi = v.u8(0) != 0
        }
    }

    /** The width between the margins. */
    val room get() = (width - left - right - gutter).coerceAtLeast(720)

    fun xml(references: String) = buildString {
        append("<w:sectPr>").append(references)
        append("""<w:type w:val="${listOf("continuous", "nextColumn", "nextPage", "evenPage", "oddPage").getOrElse(kind) { "nextPage" }}"/>""")
        append("""<w:pgSz w:w="${width.coerceIn(720, 31680)}" w:h="${height.coerceIn(720, 31680)}"${if (landscape) " w:orient=\"landscape\"" else ""}/>""")
        append("""<w:pgMar w:top="$top" w:right="$right" w:bottom="$bottom" w:left="$left" w:header="$header" w:footer="$footer" w:gutter="$gutter"/>""")
        val format = NUMBERS[numbers]?.takeIf { it != "decimal" }
        if (format != null || restarts) append("<w:pgNumType").append(format?.let { """ w:fmt="$it"""" }.orEmpty()).append(if (restarts) """ w:start="$first"""" else "").append("/>")
        append("""<w:cols w:num="$columns" w:space="$gap"${if (line) " w:sep=\"1\"" else ""}""")
        if (evenly || widths.size < columns) append("/>") else {
            append(""" w:equalWidth="0">""")
            for (i in 0 until columns) append("""<w:col w:w="${widths[i] ?: 720}" w:space="${gaps[i] ?: 0}"/>""")
            append("</w:cols>")
        }
        listOf(null, "center", "both", "bottom").getOrNull(middle)?.let { append("""<w:vAlign w:val="$it"/>""") }
        if (hasTitle) append("<w:titlePg/>")
        if (bidi) append("<w:bidi/>")
        append("</w:sectPr>")
    }
}

/** How numbers are written. */
internal val NUMBERS = mapOf(
    0 to "decimal", 1 to "upperRoman", 2 to "lowerRoman", 3 to "upperLetter", 4 to "lowerLetter", 5 to "ordinal", 6 to "cardinalText", 7 to "ordinalText",
    22 to "decimalZero", 23 to "bullet", 58 to "russianLower", 59 to "russianUpper", 255 to "none",
)
