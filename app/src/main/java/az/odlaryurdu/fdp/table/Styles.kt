package az.odlaryurdu.fdp.table

import java.util.Locale
import kotlin.math.roundToInt

/** Looks and colours as xl/styles.xml and the theme describe them. */
internal class Styles(private val theme: List<Int>, private val locale: Locale) {
    var looks: List<Look> = listOf(Look())
        private set
    /** Changes for cells whose value fulfils a condition. */
    var changes: List<Change> = emptyList()
        private set
    private val indexed = NumberFormats.INDEXED

    class Change(private val bold: Boolean?, private val italic: Boolean?, private val underline: Boolean?, private val strike: Boolean?, private val colour: Int?, private val fill: Int?, private val edge: Edge?, private val format: String?) {
        fun on(l: Look) = l.copy(
            bold = bold ?: l.bold, italic = italic ?: l.italic, underline = underline ?: l.underline, strike = strike ?: l.strike, colour = colour ?: l.colour, fill = fill ?: l.fill,
            left = edge ?: l.left, top = edge ?: l.top, right = edge ?: l.right, bottom = edge ?: l.bottom, format = format ?: l.format,
        )
    }

    private data class Font(val bold: Boolean?, val italic: Boolean?, val underline: Boolean?, val strike: Boolean?, val size: Float?, val colour: Int?, val kind: FontKind)
    private class Edges(val left: Edge?, val top: Edge?, val right: Edge?, val bottom: Edge?)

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
                "fonts" -> xml.inside { if (it == "font") fonts += font(xml) }
                "fills" -> xml.inside { if (it == "fill") fills += fill(xml, false) }
                "borders" -> xml.inside { if (it == "border") edges += edges(xml) }
                "cellXfs" -> xml.inside { if (it == "xf" && looks.size < MOST) looks += look(xml, formats, fonts, fills, edges) }
                "dxfs" -> xml.inside { if (it == "dxf") changes += change(xml) }
                else -> xml.inside { }
            }
        }
        if (looks.isNotEmpty()) this.looks = looks
        this.changes = changes
    }

    private fun font(xml: XmlScanner): Font {
        var f = Font(null, null, null, null, null, null, FontKind.SANS)
        xml.inside {
            when (it) {
                "b" -> f = f.copy(bold = xml.flag("val") ?: true)
                "i" -> f = f.copy(italic = xml.flag("val") ?: true)
                "u" -> f = f.copy(underline = xml.attr("val") != "none")
                "strike" -> f = f.copy(strike = xml.flag("val") ?: true)
                "sz" -> f = f.copy(size = xml.float("val")?.coerceIn(4f, 200f))
                "color" -> f = f.copy(colour = colour(xml))
                "name" -> f = f.copy(kind = kind(xml.attr("val").orEmpty()))
            }
        }
        return f
    }

    private fun kind(name: String) = name.lowercase().let { n ->
        when {
            listOf("consol", "courier", "mono", "menlo").any { it in n } -> FontKind.MONO
            listOf("times", "cambria", "georgia", "garamond", "serif", "palatino", "book antiqua", "roman").any { it in n } && "sans" !in n -> FontKind.SERIF
            else -> FontKind.SANS
        }
    }

    /** @param change in changes the colours stand the other way round */
    private fun fill(xml: XmlScanner, change: Boolean): Int? {
        var result: Int? = null
        xml.inside { part ->
            if (part == "patternFill") {
                val pattern = xml.attr("patternType")
                var front: Int? = null
                var back: Int? = null
                xml.inside { if (it == "fgColor") front = colour(xml, true) else if (it == "bgColor") back = colour(xml, true) }
                result = when {
                    change -> back ?: front
                    pattern == null || pattern == "none" -> null
                    pattern == "solid" -> front
                    else -> mix(front ?: BLACK, back ?: WHITE, when (pattern) { "darkGray" -> 0.75f; "mediumGray" -> 0.5f; "gray125" -> 0.125f; "gray0625" -> 0.06f; else -> 0.25f })
                }
            } else if (part == "gradientFill") {
                val stops = ArrayList<Int>()
                xml.inside { if (it == "color") colour(xml, true)?.let(stops::add) }
                if (stops.isNotEmpty()) result = mix(stops.first(), stops.last(), 0.5f)
            }
        }
        return result
    }

    private fun edges(xml: XmlScanner): Edges {
        val all = HashMap<String, Edge>()
        xml.inside { side ->
            val style = xml.attr("style")
            var colour: Int? = null
            xml.inside { if (it == "color") colour = colour(xml) }
            if (style != null && style != "none") all[side] = Edge(
                when { style == "thick" || style == "double" -> 3; style.startsWith("medium") || style == "slantDashDot" -> 2; else -> 1 },
                colour, dashed = "ash" in style || "ot" in style || style == "hair",
            )
        }
        return Edges(all["left"] ?: all["start"], all["top"], all["right"] ?: all["end"], all["bottom"])
    }

    private fun look(xml: XmlScanner, formats: Map<Int, String>, fonts: List<Font>, fills: List<Int?>, edges: List<Edges>): Look {
        val font = fonts.getOrNull(xml.int("fontId") ?: 0)
        val edge = edges.getOrNull(xml.int("borderId") ?: 0)
        val id = xml.int("numFmtId") ?: 0
        var look = Look(
            font?.bold == true, font?.italic == true, font?.underline == true, font?.strike == true, font?.size ?: 11f, font?.kind ?: FontKind.SANS, font?.colour,
            fills.getOrNull(xml.int("fillId") ?: 0), left = edge?.left, top = edge?.top, right = edge?.right, bottom = edge?.bottom,
            format = formats[id] ?: NumberFormats.builtIn(id, locale) ?: NumberFormats.GENERAL,
        )
        xml.inside {
            if (it == "alignment") look = look.copy(
                side = when (xml.attr("horizontal")) { "left", "justify", "distributed", "fill" -> Side.LEFT; "center", "centerContinuous" -> Side.CENTRE; "right" -> Side.RIGHT; else -> Side.USUAL },
                level = when (xml.attr("vertical")) { "top", "justify", "distributed" -> Level.TOP; "center" -> Level.MIDDLE; else -> Level.BOTTOM },
                wrap = xml.flag("wrapText") == true, indent = (xml.int("indent") ?: 0).coerceIn(0, 50),
            )
        }
        return look
    }

    private fun change(xml: XmlScanner): Change {
        var font: Font? = null
        var fill: Int? = null
        var edge: Edge? = null
        var format: String? = null
        xml.inside {
            when (it) {
                "font" -> font = font(xml)
                "fill" -> fill = fill(xml, true)
                "border" -> edge = edges(xml).run { left ?: top ?: right ?: bottom }
                "numFmt" -> format = xml.attr("formatCode")
            }
        }
        return Change(font?.bold, font?.italic, font?.underline, font?.strike, font?.colour, fill, edge, format)
    }

    /**
     * The colour in the attributes of a tag.
     * @param ground whether it is for the ground, where black is no usual colour
     */
    fun colour(xml: XmlScanner, ground: Boolean = false): Int? {
        val own = xml.attr("rgb")?.let { v -> v.takeLast(6).toIntOrNull(16)?.let { it or BLACK } }
        val number = xml.int("theme")
        val base = own ?: number?.let { theme.getOrNull(if (it < 4) it xor 1 else it) } ?: xml.int("indexed")?.let { indexed.getOrNull(it) } ?: return null
        val tint = xml.float("tint") ?: 0f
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
            fun one(shift: Int) = ((a ushr shift and 0xFF) * part + (b ushr shift and 0xFF) * (1 - part)).roundToInt() shl shift
            return BLACK or one(16) or one(8) or one(0)
        }

        /** Lighter with a [tint] above 0, darker below. */
        fun tinted(c: Int, tint: Float): Int = if (tint == 0f) c else if (tint > 0) mix(WHITE, c, tint.coerceAtMost(1f)) else mix(BLACK, c, (-tint).coerceAtMost(1f))
    }
}
