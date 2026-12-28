package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.engine.word.FontNames
import az.odlaryurdu.fdp.engine.word.old.OldSigns
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.Inks
import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.XmlScanner.Node
import kotlin.math.max

/** Something with words on a slide. Its links are as far from its corner as it has been laid out.
 *  @property bands where each paragraph begins and ends, from top to bottom, when they can be told apart */
internal class Written(val ways: List<Way>, val bands: List<ClosedFloatingPointRange<Float>> = emptyList(), draw: (Pen, Float, Float) -> Unit) : Drawing.Inlay(draw)

/**
 * What a text is, before its own words say more.
 * @property lists tags that say how each level looks, "lvl1pPr" and so on, the most general one first
 * @property look what counts between the first one of these and the others: a shape says there how it wants its letters
 * @property fields the numbers of slides and what else is filled in, by the kind of the field
 */
internal class Usual(val lists: List<Node>, val look: (RunLook) -> RunLook = { it })

/**
 * Lays the words of slides out.
 * @param fonts the names that a theme has for its two fonts
 * @param link where a "hlinkClick" leads to
 */
internal class SlideWords(private val setter: Setter, private val inks: Inks, private val fonts: Map<String, String?>, private val number: Int, private val link: (Node) -> String?) {
    /** @property side how much the size of the letters says about the space before and after, which may be so many lines */
    private data class Level(val para: ParaLook = ParaLook(widow = false), val run: RunLook, val before: Float? = null, val after: Float? = null, val bullet: Node? = null, val font: Node? = null, val colour: Node? = null, val size: Node? = null)

    private class Line(val strip: Strip, val y: Float, val high: Float, val wide: Float, val para: Int)

    /** Lines below each other. */
    private class Lines(val all: List<Line>, val height: Float)

    fun run(base: RunLook, of: Node?): RunLook {
        if (of == null) return base
        var l = base
        of.float("sz")?.let { l = l.copy(size = (it / 100).coerceIn(1f, 1000f)) }
        of.flag("b")?.let { l = l.copy(bold = it) }
        of.flag("i")?.let { l = l.copy(italic = it) }
        of["u"]?.let { l = l.copy(underline = it != "none") }
        of["strike"]?.let { l = l.copy(strike = it != "noStrike") }
        of["cap"]?.let { l = l.copy(caps = it == "all", small = it == "small") }
        of.float("spc")?.let { l = l.copy(gap = (it / 100 * WordStyles.PT).coerceIn(-50f, 200f)) }
        of["baseline"]?.let { v -> l = l.copy(raised = (v.removeSuffix("%").toFloatOrNull() ?: 0f).let { if (it > 0) 1 else if (it < 0) -1 else 0 }) }
        of["lang"]?.let { l = l.copy(language = it) }
        for (n in of.children) when (n.name) {
            "solidFill", "gradFill", "pattFill" -> inks.fill(of)?.let { l = l.copy(colour = it.colour) }
            "noFill" -> l = l.copy(colour = if (of.child("ln")?.child("noFill") == null) inks.line(of)?.colour ?: 0 else 0)
            "latin" -> l = font(l, n["typeface"])
            "sym" -> n["typeface"]?.takeIf(OldSigns::isSigns)?.let { l = l.copy(signs = it) }
            "highlight" -> l = l.copy(ground = inks.colour(n))
        }
        return l
    }

    fun font(l: RunLook, name: String?): RunLook {
        val f = (if (name?.startsWith("+") == true) fonts[if (name.startsWith("+mj")) "major" else "minor"] else name)?.takeIf { it.isNotBlank() } ?: return l
        return l.copy(font = WordStyles.kind(f), high = FontNames.lineHeight(f), signs = f.takeIf(OldSigns::isSigns))
    }

    private fun level(base: Level, n: Node?, reduced: Float): Level {
        if (n == null) return base
        var p = base.para
        var l = base
        fun px(key: String) = n.float(key)?.div(Inks.EMU)?.coerceIn(-10_000f, 10_000f)
        px("marL")?.let { p = p.copy(left = it) }
        px("marR")?.let { p = p.copy(right = it) }
        px("indent")?.let { p = p.copy(first = it) }
        n["algn"]?.let { a -> p = p.copy(side = when (a) { "ctr" -> Side.CENTRE; "r" -> Side.RIGHT; else -> Side.LEFT }, spread = a == "just" || a == "dist") }
        if (n.flag("rtl") == true) throw NotSimpleException("from right to left")
        for (c in n.children) when (c.name) {
            "lnSpc" -> {
                part(c)?.let { p = p.copy(rule = LineRule.TIMES, line = (it - reduced).coerceIn(0.1f, 20f)) }
                points(c)?.let { p = p.copy(rule = LineRule.EXACT, line = it) }
            }
            "spcBef" -> l = l.copy(before = part(c), para = p).also { p = p.copy(before = points(c) ?: 0f) }
            "spcAft" -> l = l.copy(after = part(c), para = p).also { p = p.copy(after = points(c) ?: 0f) }
            "buNone", "buChar", "buAutoNum", "buBlip" -> l = l.copy(bullet = c)
            "buFont", "buFontTx" -> l = l.copy(font = c)
            "buClr", "buClrTx" -> l = l.copy(colour = c)
            "buSzPct", "buSzPts", "buSzTx" -> l = l.copy(size = c)
            "tabLst" -> p = p.copy(tabs = c.all("tab").take(100).mapNotNull { t -> t.float("pos")?.let { TabStop(it / Inks.EMU, when (t["algn"]) { "ctr" -> 'c'; "r" -> 'r'; "dec" -> 'd'; else -> 'l' }) } }.sortedBy { it.at })
        }
        return l.copy(para = p, run = run(l.run, n.child("defRPr")))
    }

    private fun part(n: Node) = n.child("spcPct")?.get("val")?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100) else v.toFloatOrNull()?.div(100_000) }?.takeIf { it.isFinite() }?.coerceIn(0f, 20f)
    private fun points(n: Node) = n.child("spcPts")?.float("val")?.let { (it / 100 * WordStyles.PT).coerceIn(0f, 5000f) }

    /** The paragraphs of a "txBody". */
    private fun paragraphs(body: Node, usual: Usual, scale: Float, reduced: Float): List<Para> {
        val levels = arrayOfNulls<Level>(9)
        fun usual(i: Int) = levels[i] ?: run {
            var l = Level(run = font(RunLook(size = 18f, colour = inks.named("tx1")), "+mn-lt"))
            val all = usual.lists + listOfNotNull(body.child("lstStyle"))
            for ((k, list) in all.withIndex()) {
                if (k == 1) l = l.copy(run = usual.look(l.run))
                l = level(level(l, list.child("defPPr"), reduced), list.child("lvl${i + 1}pPr"), reduced)
            }
            if (all.size < 2) l = l.copy(run = usual.look(l.run))
            l.also { levels[i] = it }
        }
        val counts = IntArray(9)
        val kinds = arrayOfNulls<String>(9)
        return body.all("p").take(MOST).map { n ->
            val pr = n.child("pPr")
            val depth = (pr?.int("lvl") ?: 0).coerceIn(0, 8)
            // What a paragraph says about letters in general is only kept for new words.
            val own = level(usual(depth), pr?.let { p -> Node("pPr", p) }, reduced)
            fun sized(l: RunLook) = if (scale == 1f) l else l.copy(size = l.size * scale, gap = l.gap * scale)
            val pieces = ArrayList<Piece>()
            for (c in n.children) when (c.name) {
                "r", "fld" -> {
                    val click = c.child("rPr")?.child("hlinkClick")
                    var look = own.run
                    val to = click?.let(link)
                    if (to != null) look = look.copy(colour = inks.named("hlink") ?: look.colour, underline = true)
                    look = sized(run(look, c.child("rPr")).let { if (to != null && click.find("hlinkClr")?.get("val") != "tx") it.copy(colour = inks.named("hlink") ?: it.colour, underline = true) else it })
                    val text = if (c.name == "fld" && c["type"] == "slidenum") "$number" else c.child("t")?.text.orEmpty()
                    if (text.any { it.code in 0x590..0x8FF || it.code in 0xFB1D..0xFDFF || it.code in 0xFE70..0xFEFE }) throw NotSimpleException("from right to left")
                    // Old files have the sign of a new line in the middle of the words.
                    for ((i, line) in WordStyles.signs(text, look.signs).replace("_x000B_", "\u000B").split('\u000B').withIndex()) {
                        if (i > 0) pieces += Piece.Break('l', look)
                        if (line.isNotEmpty()) pieces += Piece.Words(line, look, to)
                    }
                }
                "br" -> pieces += Piece.Break('l', sized(run(own.run, c.child("rPr"))))
                "m" -> {
                    val equation = Equation(setter.pen::width) { r -> sized(run(own.run, r.all("rPr").lastOrNull())) }
                    for (m in c.children) if (m.name == "oMathPara") equation.lines(m, pieces) else if (m.name == "oMath") pieces += equation.pieces(m, wide = false)
                }
                "pPr", "endParaRPr" -> Unit
                else -> throw NotSimpleException(c.name)
            }
            val first = pieces.firstOrNull()?.look
            val mark = if (pieces.any { it is Piece.Words || it is Piece.Picture }) pieces.last().look.copy(lift = 0f) else first ?: sized(run(own.run, n.child("endParaRPr")))
            val label = if (pieces.isEmpty()) null else bullet(own, first!!, depth, counts, kinds)
            val line = mark.size * Pen.PX * 1.2f
            fun space(v: Float, lines: Float?) = (if (lines != null) lines * line else v) * (1 - reduced)
            Para(own.para.copy(side = Equation.side(n) ?: own.para.side, before = space(own.para.before, own.before), after = space(own.para.after, own.after)), pieces, mark, label)
        }
    }

    private fun bullet(l: Level, first: RunLook, depth: Int, counts: IntArray, kinds: Array<String?>): Para.Label? {
        val b = l.bullet?.takeIf { it.name != "buNone" }
        val kind = if (b?.name == "buAutoNum") "${b["type"]} ${b["startAt"]}" else null
        for (i in depth + 1..8) kinds[i] = null
        if (kinds[depth] != kind) counts[depth] = 0
        kinds[depth] = kind
        if (b == null) return null
        var look = first.copy(underline = false, strike = false, raised = 0, ground = null, caps = false, small = false, gap = 0f)
        l.colour?.let { c -> if (c.name == "buClr") look = look.copy(colour = inks.colour(c) ?: look.colour) }
        when (l.size?.name) {
            "buSzPct" -> l.size["val"]?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100) else v.toFloatOrNull()?.div(100_000) }?.takeIf { it.isFinite() }?.let { look = look.copy(size = look.size * it.coerceIn(0.25f, 4f)) }
            "buSzPts" -> l.size.float("val")?.let { look = look.copy(size = (it / 100).coerceIn(1f, 400f)) }
        }
        if (l.font?.name == "buFont") look = font(look.copy(signs = null), l.font["typeface"])
        val text = when (b.name) {
            "buChar" -> WordStyles.signs(b["char"].orEmpty(), look.signs)
            "buAutoNum" -> numbered((b.int("startAt") ?: 1).coerceIn(1, 32_767) + counts[depth]++, b["type"].orEmpty())
            else -> "•"
        }
        // The signs of another font can be wider than those that were meant, and would push the words away.
        val room = -l.para.first - 1.5f
        if (b.name == "buChar" && room > 0) setter.width(text, look).let { w -> if (w > room) look = look.copy(size = look.size * (room / w).coerceAtLeast(0.5f)) }
        // The first line stands as far to the left as the sign, and its words where the others are.
        return Para.Label(text, look, if (l.para.first < 0) 't' else 'n', Side.LEFT)
    }

    private fun numbered(n: Int, type: String): String {
        val kind = when {
            type.startsWith("arabic") && !type.startsWith("arabicDb") && !type.startsWith("arabic1") && !type.startsWith("arabic2") -> "decimal"
            type.startsWith("alphaLc") -> "lowerLetter"
            type.startsWith("alphaUc") -> "upperLetter"
            type.startsWith("romanLc") -> "lowerRoman"
            type.startsWith("romanUc") -> "upperRoman"
            type.startsWith("circleNum") -> "decimalEnclosedCircle"
            else -> throw NotSimpleException("numbers: $type")
        }
        val s = WordStyles.number(n, kind)
        return when { type.endsWith("ParenBoth") -> "($s)"; type.endsWith("ParenR") -> "$s)"; type.endsWith("Period") -> "$s."; else -> s }
    }

    private fun lines(all: List<Para>, width: Float): Lines {
        val out = ArrayList<Line>()
        var y = 0f
        var after = 0f
        for ((i, p) in all.withIndex()) {
            if (i > 0) y += p.look.before + after
            val tokens = setter.tokens(p)
            var at = 0
            do {
                val l = setter.line(p, tokens, at, p.look.left + if (at == 0) max(p.look.first, -p.look.left) else 0f, max(width - p.look.right, 1f))
                out += Line(setter.strip(p, tokens, l, emptyList()), y, l.height, l.wide, i)
                y += l.height
                at = l.to
                if (out.size > MOST) throw NotSimpleException("size")
            } while (at < tokens.size || l.end == 'l')
            after = p.look.after
        }
        return Lines(out, y)
    }

    /** How high the words of a cell are, which is [width] wide. */
    fun height(body: Node, usual: Usual, width: Float) = lines(paragraphs(body, usual, 1f, 0f), width).height

    /**
     * Lays words out in a box of [w] × [h].
     * @param said looks for something among those that say how the box is, from the nearest one on
     * @param pads how far they stay away from its sides, when nobody says it
     */
    fun box(body: Node, usual: Usual, w: Float, h: Float, room: FloatArray, said: (String) -> String?, fit: Node?): Written? {
        if (body.all("p").none { p -> p.children.any { it.name != "pPr" && it.name != "endParaRPr" } }) return null
        val turn = when (said("vert")) { null, "horz" -> 0; "vert" -> 90; "vert270" -> 270; else -> throw NotSimpleException("text direction") } + (said("rot")?.toFloatOrNull() ?: 0f) / 60_000
        fun pad(key: String, usual: Float) = said(key)?.toFloatOrNull()?.div(Inks.EMU)?.coerceIn(-5000f, 5000f) ?: usual
        var left = room[0] + pad("lIns", 9.6f)
        var top = room[1] + pad("tIns", 4.8f)
        var wide = room[2] - pad("rIns", 9.6f) - left
        var high = room[3] - pad("bIns", 4.8f) - top
        val x = left + wide / 2
        val y = top + high / 2
        if (turn % 180 != 0f && turn % 90 == 0f) {
            // The box is turned back for its words, around the same middle.
            val (a, b) = wide to high
            wide = b
            high = a
            left = x - wide / 2
            top = y - high / 2
        }
        val scale = fit?.takeIf { it.name == "normAutofit" }
        fun share(key: String) = scale?.get(key)?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100) else v.toFloatOrNull()?.div(100_000) }
        val all = paragraphs(body, usual, share("fontScale")?.takeIf { it.isFinite() }?.coerceIn(0.05f, 1f) ?: 1f, share("lnSpcReduction")?.takeIf { it.isFinite() }?.coerceIn(0f, 0.9f) ?: 0f)
        val columns = (said("numCol")?.toIntOrNull() ?: 1).coerceIn(1, 16)
        val gap = pad("spcCol", 0f)
        val lines: Lines
        val places = ArrayList<Pair<Float, Float>>()
        if (said("wrap") == "none") {
            val most = lines(all.map { Para(it.look.copy(side = Side.LEFT, spread = false), it.pieces, it.mark, it.label) }, FAR).all.maxOfOrNull { it.wide } ?: 0f
            lines = lines(all, most + 0.2f)
            val x = when (all[0].look.side) { Side.CENTRE -> (wide - most) / 2; Side.RIGHT -> wide - most; else -> 0f }
            for (l in lines.all) places += x to l.y
        } else {
            val width = max((wide - gap * (columns - 1)) / columns, 1f)
            lines = lines(all, width)
            var column = 0
            var from = 0f
            for (l in lines.all) {
                if (column < columns - 1 && l.y + l.high - from > high + 0.5f && l.y > from) { column++; from = l.y }
                places += column * (width + gap) to l.y - from
            }
        }
        val tall = lines.all.indices.maxOfOrNull { places[it].second + lines.all[it].high } ?: 0f
        val first = top + when (said("anchor")) { "ctr" -> (high - tall) / 2; "b" -> high - tall; else -> 0f }
        val placed = lines.all.mapIndexed { i, l -> Placed(l.strip, left + places[i].first, first + places[i].second) }
        val ways = if (turn != 0f) emptyList() else placed.flatMap { p -> p.strip.ways.map { Way(p.x + it.left, p.y + it.top, p.x + it.right, p.y + it.bottom, it.to) } }
        val bands = if (turn != 0f || columns > 1) emptyList() else lines.all.indices.groupBy { lines.all[it].para }.toSortedMap().values.map { l -> placed[l.first()].y..placed[l.last()].y + lines.all[l.last()].high }
        return Written(ways, bands) { pen, _, _ ->
            if (turn == 0f) placed.forEach { it.draw(pen) } else pen.at(x - w / 2, y - h / 2, w, h, turn) { for (p in placed) p.draw(pen, w / 2 - x, h / 2 - y) }
        }
    }

    private companion object {
        const val MOST = 20_000
        const val FAR = 100_000f

        /** The same without what it says about letters. */
        fun Node(name: String, of: Node) = Node(name, of.keys, of.values, of.children.filter { it.name != "defRPr" }, of.text)
    }
}
