package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.XmlScanner.Node
import java.util.Locale
import kotlin.math.roundToInt

/** Looks and colours as xl/styles.xml and the theme describe them. */
internal class Styles(private val theme: List<Int>, private val locale: Locale) {
    var looks: List<Look> = listOf(Look())
        private set
    /** Changes for cells whose value fulfils a condition. */
    var changes: List<Change> = emptyList()
        private set
    /** Pixels of a digit in the usual letters. */
    var digit = 7
        private set
    private val indexed = NumberFormats.INDEXED

    class Change(val bold: Boolean? = null, val italic: Boolean? = null, val underline: Boolean? = null, val strike: Boolean? = null, val colour: Int? = null, val fill: Int? = null, val left: Edge? = null, val top: Edge? = null, val right: Edge? = null, val bottom: Edge? = null, val format: String? = null) {
        fun on(l: Look) = l.copy(
            bold = bold ?: l.bold, italic = italic ?: l.italic, underline = underline ?: l.underline, strike = strike ?: l.strike, colour = colour ?: l.colour, fill = fill ?: l.fill,
            left = left ?: l.left, top = top ?: l.top, right = right ?: l.right, bottom = bottom ?: l.bottom, format = format ?: l.format,
        )
    }

    private data class Font(val bold: Boolean?, val italic: Boolean?, val underline: Boolean?, val strike: Boolean?, val size: Float?, val colour: Int?, val kind: FontKind, val rise: Int = 0, val name: String = "")
    private class Edges(val left: Edge?, val top: Edge?, val right: Edge?, val bottom: Edge?, val rising: Edge? = null, val falling: Edge? = null)

    fun read(xml: XmlScanner) {
        val formats = HashMap<Int, String>()
        val fonts = ArrayList<Font>()
        val fills = ArrayList<Int?>()
        val edges = ArrayList<Edges>()
        val looks = ArrayList<Look>()
        val changes = ArrayList<Change>()
        xml.begin()
        xml.inside { part ->
            when (part) {
                "numFmts" -> xml.inside { if (it == "numFmt") xml.int("numFmtId")?.let { id -> formats[id] = xml.attr("formatCode") ?: NumberFormats.GENERAL } }
                "fonts" -> xml.inside { if (it == "font") fonts += font(xml.here()) }
                "fills" -> xml.inside { if (it == "fill") fills += fill(xml.here(), false) }
                "borders" -> xml.inside { if (it == "border") edges += edges(xml.here()) }
                "cellXfs" -> xml.inside { if (it == "xf" && looks.size < MOST) looks += look(xml, formats, fonts, fills, edges) }
                "dxfs" -> xml.inside { if (it == "dxf") changes += change(xml.here()) }
                else -> xml.inside { }
            }
        }
        if (looks.isNotEmpty()) this.looks = looks
        fonts.firstOrNull()?.let { digit = digit(it.name, it.size ?: 11f) }
        this.changes = changes
    }

    private fun font(of: Node): Font {
        var f = Font(null, null, null, null, null, null, FontKind.SANS)
        for (n in of.children) when (n.name) {
            "b" -> f = f.copy(bold = n.flag("val") ?: true)
            "i" -> f = f.copy(italic = n.flag("val") ?: true)
            "u" -> f = f.copy(underline = n["val"] != "none")
            "strike" -> f = f.copy(strike = n.flag("val") ?: true)
            "sz" -> f = f.copy(size = n.float("val")?.coerceIn(4f, 200f))
            "color" -> f = f.copy(colour = colour(n::get))
            "name", "rFont" -> f = f.copy(kind = kind(n["val"].orEmpty()), name = n["val"].orEmpty())
            "vertAlign" -> f = f.copy(rise = when (n["val"]) { "superscript" -> 1; "subscript" -> -1; else -> 0 })
        }
        return f
    }

    /** The look of the words from [start] on, as "rPr" has it. */
    fun run(start: Int, of: Node?): Rich.Run {
        val f = of?.let(::font)
        val usual = looks[0]
        return Rich.Run(start, f?.bold == true, f?.italic == true, f?.underline == true, f?.strike == true, f?.size ?: usual.size, f?.kind ?: usual.font, f?.colour, f?.rise ?: 0)
    }

    /** @param change in changes the colours stand the other way round */
    private fun fill(of: Node, change: Boolean): Int? {
        of.child("patternFill")?.let { p ->
            val front = p.child("fgColor")?.let { colour(it::get, true) }
            val back = p.child("bgColor")?.let { colour(it::get, true) }
            return if (change) back ?: front else pattern(p["patternType"], front, back)
        }
        val stops = of.child("gradientFill")?.all("stop").orEmpty().mapNotNull { s -> s.child("color")?.let { colour(it::get, true) } }
        return if (stops.isEmpty()) null else mix(stops.first(), stops.last(), 0.5f)
    }

    private fun edges(of: Node): Edges {
        fun side(vararg names: String) = names.firstNotNullOfOrNull { of.child(it) }?.let { s -> edge(s["style"], s.child("color")?.let { colour(it::get) }) }
        val slanted = side("diagonal")
        return Edges(side("left", "start"), side("top"), side("right", "end"), side("bottom"), slanted?.takeIf { of.flag("diagonalUp") == true }, slanted?.takeIf { of.flag("diagonalDown") == true })
    }

    private fun look(xml: XmlScanner, formats: Map<Int, String>, fonts: List<Font>, fills: List<Int?>, edges: List<Edges>): Look {
        val font = fonts.getOrNull(xml.int("fontId") ?: 0)
        val edge = edges.getOrNull(xml.int("borderId") ?: 0)
        val id = xml.int("numFmtId") ?: 0
        var look = Look(
            font?.bold == true, font?.italic == true, font?.underline == true, font?.strike == true, font?.size ?: 11f, font?.kind ?: FontKind.SANS, font?.colour,
            fills.getOrNull(xml.int("fillId") ?: 0), left = edge?.left, top = edge?.top, right = edge?.right, bottom = edge?.bottom, rising = edge?.rising, falling = edge?.falling,
            format = formats[id] ?: NumberFormats.builtIn(id, locale) ?: NumberFormats.GENERAL,
        )
        xml.inside {
            if (it == "alignment") look = look.copy(
                side = when (xml.attr("horizontal")) { "left", "justify", "distributed", "fill" -> Side.LEFT; "center", "centerContinuous" -> Side.CENTRE; "right" -> Side.RIGHT; else -> Side.USUAL },
                level = when (xml.attr("vertical")) { "top", "justify", "distributed" -> Level.TOP; "center" -> Level.MIDDLE; else -> Level.BOTTOM },
                wrap = xml.flag("wrapText") == true || xml.attr("vertical") in WRAPPED || xml.attr("horizontal") in WRAPPED, indent = (xml.int("indent") ?: 0).coerceIn(0, 50),
                turn = turn(xml.int("textRotation") ?: 0), shrink = xml.flag("shrinkToFit") == true, across = xml.attr("horizontal") == "centerContinuous",
            ) else if (it == "xfComplement") look = look.copy(format = NumberFormats.TICK)
        }
        return look
    }

    fun change(of: Node): Change {
        val font = of.child("font")?.let(::font)
        val edge = of.child("border")?.let(::edges)
        return Change(font?.bold, font?.italic, font?.underline, font?.strike, font?.colour, of.child("fill")?.let { fill(it, true) }, edge?.left, edge?.top, edge?.right, edge?.bottom, of.child("numFmt")?.get("formatCode"))
    }

    /**
     * The colour in the attributes of a tag.
     * @param ground whether it is for the ground, where black is no usual colour
     */
    fun colour(attr: (String) -> String?, ground: Boolean = false): Int? {
        val own = attr("rgb")?.let { v -> v.takeLast(6).toIntOrNull(16)?.let { it or BLACK } }
        val number = attr("theme")?.toIntOrNull()
        val base = own ?: number?.let { theme.getOrNull(if (it < 4) it xor 1 else it) } ?: attr("indexed")?.toIntOrNull()?.let { indexed.getOrNull(it) } ?: return null
        val tint = attr("tint")?.realFloat() ?: 0f
        // What is written black is written in the usual colour, which is another one on a dark ground.
        if (!ground && tint == 0f && base == BLACK) return null
        return tinted(base, tint)
    }

    companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        private const val MOST = 70_000

        /** Dark and light ones first, then the six accents and two for links: of Office since 2013. */
        val USUAL_THEME = listOf(0x000000, 0xFFFFFF, 0x44546A, 0xE7E6E6, 0x4472C4, 0xED7D31, 0xA5A5A5, 0xFFC000, 0x5B9BD5, 0x70AD47, 0x0563C1, 0x954F72).map { it or BLACK }

        private val WRAPPED = setOf("justify", "distributed")

        /** What files write from 0 to 180, where all above 90 goes down. */
        fun turn(written: Int) = when (written) { in 0..90 -> written; in 91..180 -> 90 - written; Look.STACKED -> Look.STACKED; else -> 0 }

        /** A line by the name of its kind. */
        fun edge(style: String?, colour: Int?): Edge? = if (style == null || style == "none") null else Edge(
            when { style == "thick" || style == "double" -> 3; style.startsWith("medium") || style == "slantDashDot" -> 2; else -> 1 },
            colour, dashed = "ash" in style || "ot" in style || style == "hair", double = style == "double",
        )

        /** One colour for a pattern of two. */
        fun pattern(name: String?, front: Int?, back: Int?): Int? = when (name) {
            null, "none" -> null
            "solid" -> front
            else -> mix(front ?: BLACK, back ?: WHITE, when (name) { "darkGray" -> 0.75f; "mediumGray", "darkHorizontal", "darkVertical", "darkDown", "darkUp", "darkGrid" -> 0.5f; "darkTrellis" -> 0.7f; "gray125" -> 0.125f; "gray0625" -> 0.06f; else -> 0.25f })
        }

        /** For so many digits and some room for the lines, rounded up to eight pixels. */
        fun usualWidth(digits: Int, digit: Int) = ((digits.coerceIn(0, 255) * digit + 12) / 8 * 8).toFloat().coerceAtLeast(8f)

        /** Pixels of a digit in the letters of a workbook, by which it counts the widths of its columns. */
        fun digit(name: String, size: Float): Int {
            val part = name.lowercase().let { n ->
                when {
                    kind(n) == FontKind.MONO -> 0.6f
                    "calibri" in n || "aptos narrow" in n || "carlito" in n -> 0.507f
                    "verdana" in n -> 0.636f
                    "cambria" in n || "tahoma" in n || "arial" in n || "helvetica" in n || "segoe" in n || "trebuchet" in n -> 0.55f
                    // The letters of East Asia have digits of half their height, and so have those of books.
                    kind(n) == FontKind.SERIF || n.any { it.code > 0x2E80 } || "gothic" in n || "simsun" in n || "mincho" in n -> 0.5f
                    else -> 0.53f
                }
            }
            return (size * 4 / 3 * part).toInt().coerceIn(3, 60)
        }

        /** Which of the letters that come with the app are most like those with this [name]. */
        fun kind(name: String) = name.lowercase().let { n ->
            when {
                listOf("consol", "courier", "mono", "menlo").any { it in n } -> FontKind.MONO
                listOf("times", "cambria", "georgia", "garamond", "serif", "palatino", "book antiqua", "roman").any { it in n } && "sans" !in n -> FontKind.SERIF
                else -> FontKind.SANS
            }
        }

        fun theme(xml: XmlScanner): List<Int> {
            val all = USUAL_THEME.toMutableList()
            val names = listOf("dk1", "lt1", "dk2", "lt2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")
            xml.begin()
            xml.inside { part ->
                if (part == "clrScheme") {
                    xml.inside { name ->
                        xml.inside { (xml.attr("lastClr") ?: xml.attr("val"))?.takeIf { it.length == 6 }?.toIntOrNull(16)?.let { c -> names.indexOf(name).let { i -> if (i >= 0) all[i] = c or BLACK } } }
                    }
                    return all
                }
            }
            return all
        }

        fun mix(a: Int, b: Int, part: Float): Int {
            if (part.isNaN()) return b or BLACK
            fun one(shift: Int) = ((a ushr shift and 0xFF) * part + (b ushr shift and 0xFF) * (1 - part)).roundToInt() shl shift
            return BLACK or one(16) or one(8) or one(0)
        }

        /** Lighter with a [tint] above 0, darker below. */
        fun tinted(c: Int, tint: Float): Int = if (tint == 0f) c else if (tint > 0) mix(WHITE, c, tint.coerceAtMost(1f)) else mix(BLACK, c, (-tint).coerceAtMost(1f))
    }
}
