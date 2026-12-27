package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.engine.word.FontNames
import az.odlaryurdu.fdp.engine.word.old.OldSigns
import az.odlaryurdu.fdp.table.FontKind
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Stroke
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.XmlScanner.Node
import az.odlaryurdu.fdp.table.realFloat

/**
 * What the styles and lists of a Word document say about paragraphs and letters. Everything is told on top of something:
 * the usual look, the style of a table, that of a paragraph, that of letters, and what is said in the place itself.
 */
internal class WordStyles(private val styles: Node?, private val numbers: Node?, theme: Node?) {
    private val byId = styles?.all("style").orEmpty().associateBy { it["styleId"].orEmpty() }
    private val usualPara = styles?.all("style")?.firstOrNull { it["type"] == "paragraph" && it.flag("default") == true }?.get("styleId")
    private val usualTable = styles?.all("style")?.firstOrNull { it["type"] == "table" && it.flag("default") == true }?.get("styleId")
    private val fonts = theme?.find("fontScheme").let { f -> mapOf("major" to f?.at("majorFont", "latin")?.get("typeface"), "minor" to f?.at("minorFont", "latin")?.get("typeface")) }

    val usual: RunLook = run(RunLook(), styles?.at("docDefaults", "rPrDefault", "rPr"))
    private val usualLook: ParaLook = para(ParaLook(), styles?.at("docDefaults", "pPrDefault", "pPr"))

    private fun chain(id: String?): List<Node> {
        val all = ArrayList<Node>()
        var at = id
        while (at != null && all.size < DEEPEST) {
            val s = byId[at] ?: break
            if (s in all) break
            all += s
            at = s.value("basedOn")
        }
        return all.asReversed()
    }

    private val known = HashMap<String?, Pair<ParaLook, RunLook>>()

    /** What a paragraph of the style [id] looks like, on top of what a table around it says. */
    fun paragraph(id: String?, table: List<Node>): Pair<ParaLook, RunLook> {
        val style = id?.takeIf(byId::containsKey) ?: usualPara
        if (table.isEmpty()) known[style]?.let { return it }
        var p = usualLook
        var r = usual
        for (n in table) { p = para(p, n.child("pPr")); r = run(r, n.child("rPr")) }
        for (s in chain(style)) { p = para(p, s.child("pPr"), s["styleId"]); r = run(r, s.child("rPr")) }
        val both = p.copy(style = style) to r
        if (table.isEmpty()) known[style] = both
        return both
    }

    fun table(id: String?): List<Node> = chain(id?.takeIf(byId::containsKey) ?: usualTable)

    // ---- Letters ------------------------------------------------------------------------------

    fun run(base: RunLook, of: Node?): RunLook {
        if (of == null || of.children.isEmpty()) return base
        var l = base
        of.value("rStyle")?.let { for (s in chain(it)) l = run(l, s.child("rPr")) }
        for (n in of.children) {
            val v = n["val"]
            fun yes() = v == null || v == "1" || v == "true" || v == "on"
            when (n.name) {
                "rFonts" -> (n["asciiTheme"]?.let { fonts[it.take(5)] } ?: n["ascii"] ?: n["hAnsi"])?.takeIf { it.isNotEmpty() }?.let { f ->
                    l = l.copy(font = kind(f), high = FontNames.lineHeight(f), signs = f.takeIf(OldSigns::isSigns))
                }
                "sz" -> v?.realFloat()?.let { l = l.copy(size = (it / 2).coerceIn(1f, 400f)) }
                "b" -> l = l.copy(bold = yes())
                "i" -> l = l.copy(italic = yes())
                "u" -> l = l.copy(underline = v != "none")
                "strike", "dstrike" -> l = l.copy(strike = yes())
                "caps" -> l = l.copy(caps = yes())
                "smallCaps" -> l = l.copy(small = yes())
                "vanish" -> l = l.copy(hidden = yes())
                "vertAlign" -> l = l.copy(raised = when (v) { "superscript" -> 1; "subscript" -> -1; else -> 0 })
                "position" -> l = l.copy(lift = (v?.realFloat() ?: 0f) / 2 * PT)
                "spacing" -> l = l.copy(gap = twips(v).coerceIn(-50f, 200f))
                "color" -> l = l.copy(colour = colour(v))
                "highlight" -> l = l.copy(ground = HIGHLIGHTS[v])
                "shd" -> shade(n)?.let { l = l.copy(ground = it) }
                "lang" -> l = l.copy(language = v ?: l.language)
            }
        }
        return l
    }

    // ---- Paragraphs ---------------------------------------------------------------------------

    /** @param style whose words these are, when it is not the paragraph itself */
    fun para(base: ParaLook, of: Node?, style: String? = null): ParaLook {
        if (of == null || of.children.isEmpty()) return base
        var p = base
        of.child("numPr")?.let { n ->
            val list = n.value("numId")?.toIntOrNull() ?: p.list
            val level = (n.value("ilvl")?.toIntOrNull() ?: style?.let { levelOf(list, it) } ?: if (list == p.list) p.listLevel else 0).coerceIn(0, 8)
            if (list == 0 && p.list != 0) p = p.copy(left = 0f, first = 0f)
            p = p.copy(list = list, listLevel = level)
            if (list != 0) p = level(list, level)?.child("pPr")?.let { para(p, it) } ?: p
        }
        for (n in of.children) {
            val v = n["val"]
            fun yes() = v == null || v == "1" || v == "true" || v == "on"
            when (n.name) {
                "jc" -> p = p.copy(side = side(v), spread = v == "both" || v == "distribute")
                "ind" -> p = p.copy(
                    left = (n["left"] ?: n["start"])?.let(::twips) ?: p.left, right = (n["right"] ?: n["end"])?.let(::twips) ?: p.right,
                    first = n["hanging"]?.let { -twips(it) } ?: n["firstLine"]?.let(::twips) ?: p.first,
                )
                "spacing" -> {
                    val rule = when (n["lineRule"]) { "exact" -> LineRule.EXACT; "atLeast" -> LineRule.LEAST; "auto" -> LineRule.TIMES; else -> if (n["line"] != null) LineRule.TIMES else p.rule }
                    p = p.copy(
                        before = if (n.flag("beforeAutospacing") == true) AUTO else n["before"]?.let(::twips) ?: p.before, after = if (n.flag("afterAutospacing") == true) AUTO else n["after"]?.let(::twips) ?: p.after,
                        rule = rule, line = n["line"]?.realFloat()?.let { if (rule == LineRule.TIMES) (it / 240).coerceIn(0.1f, 50f) else (it / 15).coerceIn(0f, 2000f) } ?: p.line,
                    )
                }
                "tabs" -> {
                    val own = n.all("tab").mapNotNull { t ->
                        t["pos"]?.let { TabStop(twips(it), when (t["val"]) { "clear" -> 'x'; "right", "end" -> 'r'; "center" -> 'c'; "decimal" -> 'd'; "bar" -> 'x'; else -> 'l' }, LEADERS[t["leader"]]) }
                    }
                    p = p.copy(tabs = (p.tabs.filter { o -> own.none { kotlin.math.abs(it.at - o.at) < 1 } } + own.filter { it.kind != 'x' }).sortedBy { it.at }.take(100))
                }
                "pBdr" -> p = p.copy(borders = (p.borders ?: Borders()).under(borders(n)))
                "shd" -> p = p.copy(ground = shade(n))
                "keepNext" -> p = p.copy(keepNext = yes())
                "keepLines" -> p = p.copy(keepLines = yes())
                "pageBreakBefore" -> p = p.copy(breakBefore = yes())
                "widowControl" -> p = p.copy(widow = yes())
                "contextualSpacing" -> p = p.copy(contextual = yes())
                "outlineLvl" -> p = p.copy(level = v?.toIntOrNull()?.takeIf { it in 0..8 })
            }
        }
        return p
    }

    // ---- Lists --------------------------------------------------------------------------------

    private val lists = numbers?.all("abstractNum").orEmpty().associateBy { it["abstractNumId"].orEmpty() }
    private val uses = numbers?.all("num").orEmpty().associateBy { it["numId"]?.toIntOrNull() ?: 0 }
    private val counts = HashMap<String, IntArray>()
    private val begun = HashSet<String>()

    private fun listOf(number: Int, depth: Int = 0): Node? {
        val list = lists[uses[number]?.value("abstractNumId")] ?: return null
        // A list may only name a style, which names the list that is meant.
        val link = list.value("numStyleLink")
        if (link == null || depth > 5) return list
        return byId[link]?.at("pPr", "numPr")?.value("numId")?.toIntOrNull()?.let { listOf(it, depth + 1) } ?: list
    }

    private fun level(number: Int, level: Int): Node? =
        uses[number]?.all("lvlOverride")?.firstOrNull { it["ilvl"] == "$level" }?.child("lvl") ?: listOf(number)?.all("lvl")?.firstOrNull { it["ilvl"] == "$level" }

    private fun levelOf(number: Int, style: String): Int? = listOf(number)?.all("lvl")?.firstOrNull { it.value("pStyle") == style }?.get("ilvl")?.toIntOrNull()

    private fun startOf(number: Int, level: Int): Int =
        uses[number]?.all("lvlOverride")?.firstOrNull { it["ilvl"] == "$level" }?.value("startOverride")?.toIntOrNull() ?: level(number, level)?.value("start")?.toIntOrNull() ?: if (level(number, level) == null) 0 else 1

    /** The number or sign in front of the next paragraph of a list. */
    fun label(p: ParaLook, mark: RunLook): Para.Label? {
        if (p.list == 0) return null
        val own = level(p.list, p.listLevel) ?: return null
        val id = listOf(p.list)?.get("abstractNumId") ?: return null
        val count = counts.getOrPut(id) { IntArray(9) { NOT_YET } }
        // Another use of the same list begins anew where it says so.
        if (begun.add("$id ${p.list}")) uses[p.list]?.all("lvlOverride").orEmpty().forEach { o -> if (o.child("startOverride") != null) o["ilvl"]?.toIntOrNull()?.takeIf { it in 0..8 }?.let { count[it] = NOT_YET } }
        for (i in 0 until p.listLevel) if (count[i] == NOT_YET) count[i] = startOf(p.list, i)
        count[p.listLevel] = if (count[p.listLevel] == NOT_YET) startOf(p.list, p.listLevel) else count[p.listLevel] + 1
        for (i in p.listLevel + 1..8) if (level(p.list, i)?.value("lvlRestart") != "0") count[i] = NOT_YET
        val look = run(mark.copy(underline = false, hidden = false), own.child("rPr"))
        val format = own.value("numFmt")
        var text = own.value("lvlText").orEmpty()
        if (format == "bullet") text = signs(text, look.signs) else {
            val plain = own.yes("isLgl") == true
            text = Regex("%([1-9])").replace(text) { m ->
                val i = m.groupValues[1].toInt() - 1
                val of = if (i == p.listLevel) format else level(p.list, i)?.value("numFmt")
                if (i > p.listLevel) "" else number(count[i].coerceAtLeast(0), if (plain && of != "none") "decimal" else of)
            }
        }
        return Para.Label(text, look, when (own.value("suff")) { "space" -> 's'; "nothing" -> 'n'; else -> 't' }, side(own.value("lvlJc")))
    }

    companion object {
        const val PT = 4f / 3
        /** Space that the program shall choose, which is this much. */
        const val AUTO = 14 * PT
        private const val DEEPEST = 30
        private const val NOT_YET = Int.MIN_VALUE
        private val LEADERS = mapOf("dot" to '.', "hyphen" to '-', "underscore" to '_', "heavy" to '_', "middleDot" to '·')
        private val HIGHLIGHTS = mapOf(
            "yellow" to 0xFFFF00, "green" to 0x00FF00, "cyan" to 0x00FFFF, "magenta" to 0xFF00FF, "blue" to 0x0000FF, "red" to 0xFF0000, "darkBlue" to 0x000080, "darkCyan" to 0x008080, "darkGreen" to 0x008000,
            "darkMagenta" to 0x800080, "darkRed" to 0x800000, "darkYellow" to 0x808000, "darkGray" to 0x808080, "lightGray" to 0xC0C0C0, "black" to 0, "white" to 0xFFFFFF,
        ).mapValues { it.value or Styles.BLACK }

        /** Twentieths of a point, or a length with its unit, in pixels. */
        fun twips(v: String?): Float {
            if (v == null) return 0f
            val unit = UNITS[v.takeLast(2)]
            return ((if (unit != null) v.dropLast(2).realFloat()?.times(unit) else v.realFloat()?.div(15)) ?: 0f).coerceIn(-30_000f, 30_000f)
        }

        private val UNITS = mapOf("pt" to PT, "in" to 96f, "cm" to 96 / 2.54f, "mm" to 9.6f / 2.54f, "pc" to 16f, "pi" to 16f, "px" to 1f)

        fun kind(font: String): FontKind = when (val known = FontNames.family(font, mono = false, serif = false)) {
            "Calibri", "Calibri Light", "Aptos", "Aptos Display", "Candara", "Corbel", "Gill Sans MT", "Trebuchet MS" -> FontKind.SANS
            "Cambria", "Cambria Math", "Constantia" -> FontKind.CAMBRIA
            "Times New Roman", "Georgia", "Garamond", "Palatino Linotype", "Book Antiqua", "Bookman Old Style", "Century Schoolbook", "Noto Serif", "Sylfaen" -> FontKind.SERIF
            "Courier New", "Consolas", "Lucida Console" -> FontKind.MONO
            else -> if (Styles.kind(known) == FontKind.MONO) FontKind.MONO else FontKind.ARIAL
        }

        fun side(v: String?) = when (v) { "center" -> Side.CENTRE; "right", "end" -> Side.RIGHT; else -> Side.LEFT }
        fun colour(v: String?): Int? = v?.takeIf { it.length == 6 }?.toIntOrNull(16)?.or(Styles.BLACK)

        /** The ground that a "shd" gives, or null for none. */
        fun shade(n: Node): Int? {
            val back = colour(n["fill"])
            val kind = n["val"].orEmpty()
            val part = if (kind == "solid") 1f else if (kind.startsWith("pct")) (kind.drop(3).toIntOrNull() ?: 0) / 100f else if ("Stripe" in kind || "Cross" in kind) 0.3f else 0f
            return if (part == 0f) back else Styles.mix(colour(n["color"]) ?: Styles.BLACK, back ?: Styles.WHITE, part)
        }

        fun border(n: Node?): Border? {
            val kind = (n ?: return null)["val"] ?: return null
            if (kind == "nil" || kind == "none") return Border(Stroke(0, 0f))
            val width = ((n.float("sz") ?: 4f) / 8 * PT).coerceIn(0.3f, 16f)
            val dash = when { kind.startsWith("dotDotDash") -> "lgDashDotDot"; kind.startsWith("dotDash") -> "dashDot"; kind.startsWith("dash") -> "sysDash"; kind == "dotted" -> "sysDot"; else -> null }
            return Border(Stroke(colour(n["color"]) ?: Styles.BLACK, width, Stroke.dash(dash)), ((n.float("space") ?: 0f) * PT).coerceIn(0f, 60f), kind == "double" || kind.startsWith("thinThick") || kind.startsWith("thickThin"))
        }

        fun borders(n: Node?): Borders? = n?.let { Borders(border(it.child("left") ?: it.child("start")), border(it.child("top")), border(it.child("right") ?: it.child("end")), border(it.child("bottom")), border(it.child("insideH") ?: it.child("between")), border(it.child("insideV"))) }

        /** Letters of a font of signs as what they mean. */
        fun signs(text: String, font: String?): String {
            if (font == null && text.none { it in '\uF000'..'\uF0FF' }) return text
            return buildString { for (c in text) append(OldSigns.meaning(font ?: "Symbol", c.code) ?: if (c in '\uF000'..'\uF0FF') "•" else c.toString()) }
        }

        fun number(n: Int, format: String?): String = when (format) {
            "none", "bullet" -> ""
            "lowerRoman" -> roman(n).lowercase()
            "upperRoman" -> roman(n)
            "lowerLetter" -> letter(n).lowercase()
            "upperLetter" -> letter(n)
            "decimalZero" -> if (n in 0..9) "0$n" else "$n"
            "ordinal" -> n.toString() + if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
            "numberInDash" -> "- $n -"
            "chicago" -> if (n < 1) "$n" else "*†‡§"[(n - 1) % 4].toString().repeat(((n - 1) / 4 + 1).coerceAtMost(9))
            "decimalEnclosedCircle", "decimalEnclosedCircleChinese" -> if (n in 1..20) ('①' + n - 1).toString() else "$n"
            null, "decimal", "decimalHalfWidth", "decimalFullWidth" -> "$n"
            else -> throw NotSimpleException("numbers: $format")
        }

        private fun letter(n: Int) = if (n < 1) "$n" else ('A' + (n - 1) % 26).toString().repeat(((n - 1) / 26 + 1).coerceAtMost(9))

        private fun roman(n: Int): String {
            if (n !in 1..4999) return "$n"
            var left = n
            return buildString { for ((v, s) in ROMAN) while (left >= v) { append(s); left -= v } }
        }

        private val ROMAN = listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")
    }
}
