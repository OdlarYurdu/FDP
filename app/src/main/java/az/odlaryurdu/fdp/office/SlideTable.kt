package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.Ground
import az.odlaryurdu.fdp.table.Inks
import az.odlaryurdu.fdp.table.Route
import az.odlaryurdu.fdp.table.Stroke
import az.odlaryurdu.fdp.table.XmlScanner.Node
import kotlin.math.max

/**
 * Lays a table of a slide out.
 * @param usual how words look on slides in general
 * @param style the "tblStyle" of the file, which only has those that somebody has changed or used
 */
internal class SlideTable(private val table: Node, private val inks: Inks, private val words: SlideWords, private val usual: Node?, style: Node?, private val goOn: () -> Unit) {
    /** How a part of the table looks. A side that is not named is as it was, and one without a line has none.
     *  @property letters null when it says nothing about them */
    private class Look(val fill: Ground?, val hasFill: Boolean, val sides: Map<String, Stroke?>, val letters: ((RunLook) -> RunLook)?)

    private val pr = table.child("tblPr")
    private val looks: Map<String, Look> = style?.let(::written) ?: known(pr?.child("tableStyleId")?.text?.trim().orEmpty())
    private val behind: Ground? = pr?.takeIf { p -> p.children.any { it.name == "solidFill" || it.name == "gradFill" } }?.let { inks.fill(it) } ?: style?.child("tblBg")?.let { b -> b.child("fill")?.let { inks.fill(it) } ?: b.child("fillRef")?.let(inks::colour)?.let(::Ground) } ?: looks["ground"]?.fill

    private fun written(style: Node): Map<String, Look> = style.children.filter { it.name != "tblBg" }.associate { n ->
        val cell = n.child("tcStyle")
        val fill = cell?.child("fill")
        val ref = cell?.child("fillRef")
        val text = n.child("tcTxStyle")
        n.name to Look(
            if (fill != null) inks.fill(fill) else ref?.takeIf { it["idx"] != "0" }?.let(inks::colour)?.let(::Ground), fill != null || ref != null,
            cell?.child("tcBdr")?.children.orEmpty().associate { s ->
                s.name to (s.child("ln")?.let { inks.line(it) } ?: s.child("lnRef")?.takeIf { it["idx"] != "0" }?.let { r -> inks.colour(r)?.let { Stroke(it, when (r["idx"]) { "1" -> 0.67f; "2" -> 1.33f; else -> 2f }) } })
            },
            text?.let { t -> { l -> l.copy(bold = t["b"]?.let { it == "on" } ?: l.bold, italic = t["i"]?.let { it == "on" } ?: l.italic, colour = inks.colour(t) ?: l.colour).let { words.font(it, when (t.child("fontRef")?.get("idx")) { "major" -> "+mj-lt"; "minor" -> "+mn-lt"; else -> null }) } } },
        )
    }

    /** The styles that PowerPoint brings along, which it does not write into the file. */
    private fun known(id: String): Map<String, Look> {
        val key = id.trimStart('{').take(8).uppercase()
        val (name, line) = KNOWN.entries.firstNotNullOfOrNull { (n, ids) -> ids.split(' ').indexOf(key).takeIf { it >= 0 && key.length == 8 }?.let { n to it } } ?: return emptyMap()
        val accent = if (line == 0) null else "accent$line"
        fun colour(s: String): Int? {
            val base = s.takeWhile { it.isLetterOrDigit() }.let { when (it) { "A" -> accent ?: if (name.startsWith("Light") || name.startsWith("Themed")) "tx1" else "dk1"; "B" -> if (accent == null) "dk1" else "accent${line + 1}"; else -> it } }
            val c = inks.named(base) ?: return null
            val part = s.dropWhile { it.isLetterOrDigit() }
            val v = part.drop(1).toFloatOrNull()?.div(100) ?: return c
            return Inks.changed(c, listOf(when (part[0]) { '@' -> "alpha"; '<' -> "shade"; else -> "tint" } to v))
        }
        val all = HashMap<String, Look>()
        for (part in (STYLES["${name}Plain"].takeIf { accent == null } ?: STYLES.getValue(name)).split('|')) {
            val (names, text, fill, sides) = part.trim().split(';').map { it.trim() }
            val look = Look(if (fill.isEmpty()) null else colour(fill)?.let(::Ground), fill.isNotEmpty(), sides.split(' ').filter { it.isNotEmpty() }.flatMap { s ->
                val (which, c) = s.split('=')
                val wide = which.firstOrNull { it.isDigit() }?.digitToInt() ?: 1
                which.filter { it.isLetter() }.map { SIDES.getValue(it) to colour(c)?.let { k -> Stroke(k, wide * WordStyles.PT) } }
            }.toMap(), if (text.isEmpty()) null else { l -> l.copy(bold = l.bold || '*' in text, colour = text.trimEnd('*').takeIf { it.isNotEmpty() }?.let(::colour) ?: l.colour) })
            for (n in names.split(' ')) all[n] = look
        }
        return all
    }

    private class Cell(val node: Node, val row: Int, val column: Int, val down: Int, val across: Int, val look: List<Look>)

    /** @return the table with its corner in that of its frame, which is [w] wide */
    fun content(w: Float): Written {
        val widths = table.child("tblGrid")?.all("gridCol").orEmpty().take(MOST).map { ((it.float("w") ?: 0f) / Inks.EMU).coerceIn(0f, 10_000f) }
        val rows = table.all("tr").take(MOST)
        if (widths.isEmpty() || rows.isEmpty()) return Written(emptyList()) { _, _, _ -> }
        val xs = FloatArray(widths.size + 1)
        for (i in widths.indices) xs[i + 1] = xs[i] + widths[i]
        // The frame says how wide the table is when its columns do not.
        if (xs.last() <= 0f) for (i in xs.indices) xs[i] = w * i / widths.size
        val cells = ArrayList<Cell>()
        for ((r, row) in rows.withIndex()) for ((c, n) in row.all("tc").withIndex()) {
            if (c >= widths.size || n.flag("hMerge") == true || n.flag("vMerge") == true) continue
            cells += Cell(n, r, c, (n.int("rowSpan") ?: 1).coerceIn(1, rows.size - r), (n.int("gridSpan") ?: 1).coerceIn(1, widths.size - c), regions(r, c, rows.size, widths.size).map { it.first })
        }
        val highs = FloatArray(rows.size) { ((rows[it].float("h") ?: 0f) / Inks.EMU).coerceIn(0f, 10_000f) }
        fun pad(c: Cell, key: String, usual: Float) = c.node.child("tcPr")?.float(key)?.div(Inks.EMU)?.coerceIn(0f, 1000f) ?: usual
        fun look(c: Cell) = Usual(listOf(usual ?: NOTHING)) { l -> c.look.fold(l) { a, b -> b.letters?.invoke(a) ?: a } }
        for (c in cells.sortedBy { it.down }) {
            goOn()
            val body = c.node.child("txBody") ?: continue
            if (c.node.child("tcPr")?.get("vert").let { it != null && it != "horz" }) continue
            val high = words.height(body, look(c), max(xs[c.column + c.across] - xs[c.column] - pad(c, "marL", 9.6f) - pad(c, "marR", 9.6f), 1f)) + pad(c, "marT", 4.8f) + pad(c, "marB", 4.8f)
            var there = 0f
            for (r in c.row until c.row + c.down) there += highs[r]
            if (high > there) highs[c.row + c.down - 1] += high - there
        }
        val ys = FloatArray(rows.size + 1)
        for (i in highs.indices) ys[i + 1] = ys[i] + highs[i]

        val marks = ArrayList<Mark>()
        val ways = ArrayList<Way>()
        behind?.let { g -> marks += Mark { pen, x, y -> pen.draw(Route().rect(x, y, x + xs.last(), y + ys.last()), g, null) } }
        // The lines between cells belong to both of them. What the cells say themselves counts more than their style.
        val across = HashMap<Pair<Int, Int>, Stroke?>()
        val down = HashMap<Pair<Int, Int>, Stroke?>()
        for (r in rows.indices) for (c in widths.indices) for ((look, area) in regions(r, c, rows.size, widths.size)) {
            fun side(name: String, inner: String, isEdge: Boolean, to: () -> Unit) { val s = if (isEdge) name else inner; if (s in look.sides) to() }
            side("top", "insideH", r == area[0]) { across[r to c] = look.sides[if (r == area[0]) "top" else "insideH"] }
            side("bottom", "insideH", r == area[1]) { across[r + 1 to c] = look.sides[if (r == area[1]) "bottom" else "insideH"] }
            side("left", "insideV", c == area[2]) { down[r to c] = look.sides[if (c == area[2]) "left" else "insideV"] }
            side("right", "insideV", c == area[3]) { down[r to c + 1] = look.sides[if (c == area[3]) "right" else "insideV"] }
        }
        val said = HashSet<Pair<Boolean, Pair<Int, Int>>>()
        for (c in cells) {
            for (r in c.row until c.row + c.down) for (k in c.column + 1 until c.column + c.across) down.remove(r to k)
            for (r in c.row + 1 until c.row + c.down) for (k in c.column until c.column + c.across) across.remove(r to k)
            val own = c.node.child("tcPr") ?: continue
            fun put(tag: String, isAcross: Boolean, places: List<Pair<Int, Int>>) {
                val n = own.child(tag)?.takeIf { it.children.isNotEmpty() || it["w"] != null } ?: return
                if (n.children.none { it.name.endsWith("Fill") }) return
                val line = inks.line(Node("ln", n.keys, n.values, n.children, ""))
                for (p in places) if (said.add(isAcross to p) || line != null) (if (isAcross) across else down)[p] = line
            }
            put("lnL", false, (c.row until c.row + c.down).map { it to c.column })
            put("lnR", false, (c.row until c.row + c.down).map { it to c.column + c.across })
            put("lnT", true, (c.column until c.column + c.across).map { c.row to it })
            put("lnB", true, (c.column until c.column + c.across).map { c.row + c.down to it })
        }
        for (c in cells) {
            val x = xs[c.column]
            val y = ys[c.row]
            val cw = xs[c.column + c.across] - x
            val ch = ys[c.row + c.down] - y
            val own = c.node.child("tcPr")
            if (own?.child("blipFill") != null) throw NotSimpleException("picture in a cell")
            val styled = c.look.lastOrNull { it.hasFill }?.fill
            val fill = if (own?.children.orEmpty().any { it.name in FILLS }) inks.fill(own) else styled
            if (fill != null) marks += Mark { pen, dx, dy -> pen.at(dx + x, dy + y, cw, ch) { pen.draw(Route().rect(0f, 0f, cw, ch), fill, null) } }
            val body = c.node.child("txBody") ?: continue
            val text = words.box(body, look(c), cw, ch, floatArrayOf(0f, 0f, cw, ch), { key ->
                when (key) { "lIns" -> own?.get("marL"); "rIns" -> own?.get("marR"); "tIns" -> own?.get("marT"); "bIns" -> own?.get("marB"); "anchor", "vert" -> own?.get(key); else -> null }
            }, null) ?: continue
            marks += Mark { pen, dx, dy -> pen.at(dx + x, dy + y, cw, ch) { text.draw(pen, cw, ch) } }
            ways += text.ways.map { Way(x + it.left, y + it.top, x + it.right, y + it.bottom, it.to) }
        }
        for ((p, line) in across) if (line != null) marks += Mark { pen, x, y -> pen.draw(Route().move(x + xs[p.second], y + ys[p.first]).line(x + xs[p.second + 1], y + ys[p.first]), null, line) }
        for ((p, line) in down) if (line != null) marks += Mark { pen, x, y -> pen.draw(Route().move(x + xs[p.second], y + ys[p.first]).line(x + xs[p.second], y + ys[p.first + 1]), null, line) }
        return Written(ways) { pen, _, _ -> for (m in marks) m.draw(pen, 0f, 0f) }
    }

    private val on = setOf("firstRow", "lastRow", "firstCol", "lastCol", "bandRow", "bandCol").filter { pr?.flag(it) == true }.toSet()

    /** The parts of the table that a cell belongs to, those that count more at the end, each with its first and last row and column. */
    private fun regions(r: Int, c: Int, rows: Int, columns: Int): List<Pair<Look, IntArray>> {
        if (looks.isEmpty()) return emptyList()
        val out = ArrayList<Pair<Look, IntArray>>(4)
        fun add(name: String, top: Int, bottom: Int, left: Int, right: Int) { looks[name]?.let { out += it to intArrayOf(top, bottom, left, right) } }
        val top = if ("firstRow" in on) 1 else 0
        val bottom = rows - 1 - if ("lastRow" in on) 1 else 0
        val left = if ("firstCol" in on) 1 else 0
        val right = columns - 1 - if ("lastCol" in on) 1 else 0
        add("wholeTbl", 0, rows - 1, 0, columns - 1)
        if ("bandRow" in on && r in top..bottom) add(if ((r - top) % 2 == 0) "band1H" else "band2H", r, r, 0, columns - 1)
        if ("bandCol" in on && c in left..right) add(if ((c - left) % 2 == 0) "band1V" else "band2V", 0, rows - 1, c, c)
        if ("lastCol" in on && c == columns - 1) add("lastCol", 0, rows - 1, c, c)
        if ("firstCol" in on && c == 0) add("firstCol", 0, rows - 1, c, c)
        if ("lastRow" in on && r == rows - 1) add("lastRow", r, r, 0, columns - 1)
        if ("firstRow" in on && r == 0) add("firstRow", r, r, 0, columns - 1)
        val high = if (r == 0 && "firstRow" in on) "n" else if (r == rows - 1 && "lastRow" in on) "s" else return out
        if (c == 0 && "firstCol" in on) add("${high}wCell", r, r, c, c) else if (c == columns - 1 && "lastCol" in on) add("${high}eCell", r, r, c, c)
        return out
    }

    private companion object {
        const val MOST = 1000
        val NOTHING = Node("", emptyArray(), emptyArray(), emptyList(), "")
        val FILLS = setOf("noFill", "solidFill", "gradFill", "pattFill")
        val SIDES = mapOf('l' to "left", 'r' to "right", 't' to "top", 'b' to "bottom", 'h' to "insideH", 'v' to "insideV")

        /** The beginnings of the ids of PowerPoint's own styles: without a colour of the theme and with each of the six. */
        val KNOWN = mapOf(
            "Themed1" to "2D5ABB26 3C2FFA5D 284E427A 69C7853C 775DCB02 35758FB7 08FB837D", "Themed2" to "5940675A D113A9D2 18603FDC 306799F8 E269D01E 327F97BB 638B1855",
            "Light1" to "9D7B26C5 3B4B98B0 0E3FDE45 C083E6E3 D27102A9 5FD0F851 68D230F3", "Light2" to "7E9639D4 69012ECD 72833802 F2DE63D5 17292A2E 5A111915 912C8C85", "Light3" to "616DA210 BC89EF96 5DA37D80 8799B23B ED083AE6 BDBED569 E8B1032C",
            "Medium1" to "793D81CF B301B821 9DCAF9ED 1FECB4D8 1E171933 FABFCF23 10A1B5D5", "Medium2" to "073A0DAA 5C22544A 21E4AEA4 F5AB1C69 00A15C55 7DF18680 93296810",
            "Medium3" to "8EC20E35 6E25E649 85BE263C EB344D84 EB9631B5 74C1A8A3 2A488322", "Medium4" to "D7AC3CCA 69CF1AB2 8A107856 0505E3EF C4B1156A 22838BEF 16D9F66E",
            "Dark1" to "E8034E78 125E5076 37CE84F3 D03447BB E929F9F4 8FD4443E AF606853", "Dark2" to "5202B0CA 0660B408 - 91EBBBCC - 46F890A9 -",
        )

        /** Parts of the table; their letters, * for bold ones; their fill; their lines, 3 for a thick one. A is the colour of the style, %20 a light one, <20 a dark one, @20 one that shines through. */
        val STYLES = mapOf(
            "Themed1Plain" to "wholeTbl;tx1;;",
            "Themed1" to "wholeTbl;dk1;;lrtbhv=A | band1H band1V;;A@40; | firstRow;lt1*;A;lrt=A b=lt1 | lastRow;*;;lrtb=A | firstCol lastCol;*;;lrtbh=A",
            "Themed2Plain" to "wholeTbl;tx1;;lrtbhv=tx1",
            "Themed2" to "ground;;A; | wholeTbl;lt1;;lrtb=A%50 | band1H band1V;;lt1@20; | firstRow;lt1*;;b=lt1 | lastRow;*;;t=lt1 | firstCol;*;;r=lt1 | lastCol;*;;l=lt1",
            "Light1" to "wholeTbl;tx1;;tb=A | band1H band1V;;A@20; | firstRow;tx1*;;b=A | lastRow;tx1*;;t=A | firstCol lastCol;tx1*;;",
            "Light2" to "wholeTbl;tx1;;lrtb=A | band1H;;;tb=A | band1V band2V;;;lr=A | firstRow;bg1*;A; | lastRow;*;;t=A | firstCol lastCol;*;;",
            "Light3" to "wholeTbl;tx1;;lrtbhv=A | band1H band1V;;A@20; | firstRow;A*;;b2=A | lastRow;*;;t=A | firstCol lastCol;*;;",
            "Medium1" to "wholeTbl;dk1;lt1;lrtbh=A | band1H band1V;;A%20; | firstRow;lt1*;A; | lastRow;*;lt1;t=A | firstCol lastCol;*;;",
            "Medium2" to "wholeTbl;dk1;A%20;lrtbhv=lt1 | band1H band1V;;A%40; | firstRow;lt1*;A;b3=lt1 | lastRow;lt1*;A;t3=lt1 | firstCol lastCol;lt1*;A;",
            "Medium3" to "wholeTbl;dk1;lt1;tb2=dk1 | band1H band1V;;dk1%20; | firstRow;lt1*;A;b2=dk1 | lastRow;*;lt1;t=dk1 | firstCol lastCol;lt1*;A;",
            "Medium4" to "wholeTbl;dk1;A%20;lrtbhv=A | band1H band1V;;A%40; | firstRow;A*;A%20; | lastRow;*;A%20;t2=A | firstCol lastCol;*;;",
            "Dark1Plain" to "wholeTbl;dk1;A%20; | band1H band1V;;A%40; | firstRow;lt1*;dk1;b2=lt1 | lastRow;lt1*;A;t2=lt1 | firstCol;*;A%60;r2=lt1 | lastCol;*;A%60;l2=lt1",
            "Dark1" to "wholeTbl;lt1;A<20; | band1H band1V;;A<40; | firstRow;lt1*;dk1;b2=lt1 | lastRow;*;A;t2=lt1 | firstCol;*;A<60;r2=lt1 | lastCol;*;A<60;l2=lt1",
            "Dark2" to "wholeTbl;dk1;A%20; | band1H band1V;;A%40; | firstRow;lt1*;B; | lastRow;*;A%20;t2=dk1 | firstCol lastCol;*;;",
        )
    }
}
