package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.ChartReader
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.DrawingReader
import az.odlaryurdu.fdp.table.Figure
import az.odlaryurdu.fdp.table.Ground
import az.odlaryurdu.fdp.table.Inks
import az.odlaryurdu.fdp.table.Letters
import az.odlaryurdu.fdp.table.Level
import az.odlaryurdu.fdp.table.Picture
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.XmlScanner.Node
import az.odlaryurdu.fdp.table.ZipParts
import az.odlaryurdu.fdp.table.realFloat
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Reads a Word document for looking at it only. Nothing in it is ever run or fetched. What it does not know, and what would
 * not come out right, ends in a [NotSimpleException]: then the whole of Word's formatting is needed.
 * @param box draws what is written in a shape: the text, its distance from the edges and whether it is at the top, in the middle or at the bottom
 */
internal class WordReader(file: File, private val width: (String, Letters) -> Float, private val box: (List<Block>, FloatArray, Level) -> Drawing.Content) {
    private val files = ZipParts(file)
    private lateinit var styles: WordStyles
    private var theme = Styles.USUAL_THEME
    val parts = ArrayList<Part>()
    /** Different first and other pages have their own ones, which is only true when this says so. */
    var evenPages = false
        private set
    var tabs = 48f
        private set
    /** Since 2013 Word lets the edges of tables stand where those of the text are, and not their words. */
    var edgesInLine = false
        private set
    /** The space after a paragraph and that before the next one both count, and not only the larger one. */
    var addsSpaces = false
        private set
    /** The colour of all paper, when it has one. */
    var ground: Int? = null
        private set
    val endnotes = ArrayList<Footnote>()
    private var blocks = 0

    init {
        ZipFile(file).use { zip ->
            val main = files.links(zip, "").values.firstOrNull { it.type.endsWith("/officeDocument") }?.path ?: "word/document.xml"
            val links = files.links(zip, main)
            fun part(type: String) = links.values.firstOrNull { it.type.endsWith(type) && !it.outside }?.path
            fun tree(type: String) = files.open(zip, part(type), ::knows)?.use { it.tree() }
            part("/theme")?.let { p -> files.open(zip, p)?.use { theme = Styles.theme(it) } }
            styles = WordStyles(tree("/styles"), tree("/numbering"), tree("/theme"))
            val settings = tree("/settings")
            evenPages = settings?.yes("evenAndOddHeaders") == true
            edgesInLine = settings?.child("compat")?.all("compatSetting").orEmpty().any { it["name"] == "compatibilityMode" && (it.int("val") ?: 0) >= 15 }
            addsSpaces = settings?.child("compat")?.yes("doNotUseHTMLParagraphAutoSpacing") == true
            settings?.value("defaultTabStop")?.let { v -> WordStyles.twips(v).takeIf { it >= 4 }?.let { tabs = it } }
            Story(zip, main, links, notes(tree("/footnotes")), notes(tree("/endnotes")), part("/footnotes"), part("/endnotes")).read(settings?.yes("displayBackgroundShape") == true)
        }
        if (parts.isEmpty()) throw IOException("No pages")
    }

    private fun knows(way: String) = way.split(' ').all { it.startsWith("cx") || it in KNOWN }

    private fun notes(all: Node?): Map<String, Node> = all?.children.orEmpty().filter { it["type"].let { t -> t == null || t == "normal" } }.associateBy { it["id"].orEmpty() }

    /** One file of text: the document itself, the head of a page, or notes. */
    private inner class Story(
        private val zip: ZipFile, private val path: String, private val links: Map<String, ZipParts.Link>,
        private val foot: Map<String, Node> = emptyMap(), private val end: Map<String, Node> = emptyMap(), private val footPath: String? = null, private val endPath: String? = null,
        private val noteMark: String = "",
    ) {
        private val drawings by lazy {
            DrawingReader(Inks(theme), { id -> links[id]?.takeIf { !it.outside }?.path }, { p -> files.open(zip, p)?.use { ChartReader(theme) { null }.read(it.tree()) } }, files::bytes, { n, _, _, _ -> written(n) })
        }
        private var papers: Paper? = null
        private val heads = HashMap<String, List<Block>>()
        private val feet = HashMap<String, List<Block>>()
        private var now = ArrayList<Block>()
        private var feetCount = 0
        private var endCount = 0

        fun read(hasGround: Boolean) {
            (files.open(zip, path, ::knows) ?: throw IOException("No document")).use { xml ->
                xml.begin()
                xml.inside { name ->
                    if (name == "background" && hasGround) ground = WordStyles.colour(xml.attr("color"))
                    if (name == "body") xml.inside {
                        val n = xml.here()
                        if (n.name == "sectPr") section(n) else {
                            block(n, now, emptyList())
                            n.at("pPr", "sectPr")?.let(::section)
                        }
                    }
                }
                xml.finish()
            }
            if (now.isNotEmpty() || parts.isEmpty()) section(Node("sectPr", emptyArray(), emptyArray(), emptyList(), ""))
        }

        // ---- Paper --------------------------------------------------------------------------------

        private fun section(n: Node) {
            rest(now, emptyList())
            for (r in n.children) {
                val all = when (r.name) { "headerReference" -> heads; "footerReference" -> feet; else -> continue }
                val p = links[r["id"]]?.takeIf { !it.outside }?.path ?: continue
                all[r["type"] ?: "default"] = files.open(zip, p, ::knows)?.use { Story(zip, p, files.links(zip, p)).all(it.tree()) }.orEmpty()
            }
            if (n.value("textDirection").let { it != null && it != "lrTb" }) throw NotSimpleException("text direction")
            val size = n.child("pgSz")
            val edge = n.child("pgMar")
            fun one(of: Node?, key: String, usual: Float) = of?.get(key)?.let { WordStyles.twips(it) } ?: usual
            val width = one(size, "w", 816f).coerceIn(48f, 6000f)
            val height = one(size, "h", 1056f).coerceIn(48f, 6000f)
            var left = one(edge, "left", 96f).coerceAtLeast(0f) + one(edge, "gutter", 0f)
            var right = one(edge, "right", 96f).coerceAtLeast(0f)
            if (width - left - right < 24) { left = width * 0.1f; right = left }
            val room = width - left - right
            val c = n.child("cols")
            val own = c?.all("col").orEmpty()
            val columns = ArrayList<Pair<Float, Float>>()
            if (own.size > 1 && c?.flag("equalWidth") != true) {
                var x = 0f
                for (o in own.take(MOST_COLUMNS)) { val w = one(o, "w", 48f).coerceIn(12f, room); columns += x to w; x += w + one(o, "space", 0f) }
            } else {
                val count = (c?.int("num") ?: 1).coerceIn(1, MOST_COLUMNS)
                val space = one(c, "space", 48f).coerceIn(0f, room / count / 2)
                val w = (room - space * (count - 1)) / count
                repeat(count) { columns += it * (w + space) to w }
            }
            val numbers = n.child("pgNumType")
            val around = n.child("pgBorders")
            papers = Paper(
                width, height, left, one(edge, "top", 96f), right, one(edge, "bottom", 96f), one(edge, "header", 48f), one(edge, "footer", 48f), columns, c?.flag("sep") == true, n.value("type") ?: "nextPage",
                HashMap(heads), HashMap(feet), n.yes("titlePg") == true, numbers?.int("start"), numbers?.get("fmt"),
                when (n.value("vAlign")) { "center" -> 'm'; "bottom" -> 'b'; else -> 't' }, WordStyles.borders(around), around?.get("offsetFrom") == "page",
            )
            parts += Part(now, papers!!)
            now = ArrayList()
        }

        // ---- Blocks -------------------------------------------------------------------------------

        /** Everything in a file or in a cell. */
        fun all(of: Node?, table: List<Node> = emptyList()): List<Block> = ArrayList<Block>().also { to ->
            of?.children?.forEach { block(it, to, table) }
            rest(to, table)
        }

        /** What is left of paragraphs whose end somebody has deleted. It belongs to the next one. */
        private var carried: List<Node> = emptyList()

        private fun rest(to: MutableList<Block>, table: List<Node>) {
            if (carried.isEmpty()) return
            val p = made("p", carried)
            carried = emptyList()
            Line(table).read(p)?.takeIf { it.pieces.isNotEmpty() }?.let(to::add)
        }

        private fun made(name: String, of: List<Node>) = Node(name, emptyArray(), emptyArray(), of, "")

        private var frame: Node? = null

        /** Paragraphs with the same frame, one after the other, stand in it together. */
        private fun framed(pr: Node, p: Para, to: MutableList<Block>) {
            val last = to.lastOrNull() as? Framed
            val same = last != null && frame?.let { f -> FRAME.all { f[it] == pr[it] } } == true
            frame = pr
            if (same) { to[to.lastIndex] = Framed(last!!.blocks + p, last.width, last.height, last.exact, last.fromX, last.sideX, last.x, last.fromY, last.sideY, last.y, last.space); return }
            val h = WordStyles.twips(pr["hSpace"])
            val v = WordStyles.twips(pr["vSpace"])
            val drop = pr["dropCap"].let { it == "drop" || it == "margin" }
            to += Framed(
                listOf(p), pr["w"]?.let(WordStyles::twips)?.takeIf { it > 0 }, pr["h"]?.let(WordStyles::twips)?.takeIf { it > 0 }, pr["hRule"] == "exact", anchor(pr["hAnchor"] ?: "text", false), pr["xAlign"], WordStyles.twips(pr["x"]),
                if (drop) "paragraph" else anchor(pr["vAnchor"] ?: "text", true), pr["yAlign"]?.takeIf { it != "inline" }, WordStyles.twips(pr["y"]), floatArrayOf(h, v, h, v),
            )
        }

        private fun anchor(name: String, down: Boolean) = if (name != "text") name else if (down) "paragraph" else "column"

        private fun block(n: Node, to: MutableList<Block>, table: List<Node>) {
            if (++blocks > MOST_BLOCKS) throw NotSimpleException("size")
            if (n.name == "tbl") rest(to, table)
            when (n.name) {
                "p" -> {
                    val own = n.children.filter { it.name != "pPr" }
                    if (n.at("pPr", "rPr")?.children.orEmpty().any { it.name == "del" || it.name == "moveFrom" }) { carried = carried + own; return }
                    val whole = if (carried.isEmpty()) n else made("p", listOfNotNull(n.child("pPr")) + carried + own)
                    carried = emptyList()
                    val pr = n.at("pPr", "framePr")
                    Line(table).read(whole)?.let { if (pr != null) framed(pr, it, to) else to += it }
                }
                "tbl" -> table(n)?.let { t ->
                    val at = n.at("tblPr", "tblpPr")
                    to += if (at == null) t else Framed(
                        listOf(t), null, null, false, anchor(at["horzAnchor"] ?: "text", false), at["tblpXSpec"], WordStyles.twips(at["tblpX"]), anchor(at["vertAnchor"] ?: "page", true), at["tblpYSpec"], WordStyles.twips(at["tblpY"]),
                        FloatArray(4) { WordStyles.twips(at[listOf("leftFromText", "topFromText", "rightFromText", "bottomFromText")[it]]).coerceIn(0f, 200f) },
                    )
                }
                "sdt" -> n.child("sdtContent")?.children?.forEach { block(it, to, table) }
                "customXml", "smartTag" -> n.children.forEach { block(it, to, table) }
                // The document is shown as it is with all changes in it.
                "ins", "moveTo" -> n.children.forEach { block(it, to, table) }
                "oMathPara", "oMath" -> block(made("p", listOf(n)), to, table)
                "altChunk" -> throw NotSimpleException(n.name)
            }
        }

        private fun table(n: Node): Table? {
            val pr = n.child("tblPr")
            if (pr?.yes("bidiVisual") == true) throw NotSimpleException("table")
            val style = styles.table(pr?.value("tblStyle"))
            fun <T> last(of: (Node) -> T?): T? = pr?.let(of) ?: style.asReversed().firstNotNullOfOrNull { s -> s.child("tblPr")?.let(of) }
            var edges = Borders()
            for (s in style) edges = edges.under(WordStyles.borders(s.at("tblPr", "tblBorders")))
            edges = edges.under(WordStyles.borders(pr?.child("tblBorders")))
            val pads = floatArrayOf(7.2f, 0f, 7.2f, 0f)
            fun pads(of: Node?, to: FloatArray) = of?.children?.forEach { m ->
                val i = when (m.name) { "left", "start" -> 0; "top" -> 1; "right", "end" -> 2; "bottom" -> 3; else -> return@forEach }
                if (m["type"] != "pct") to[i] = WordStyles.twips(m["w"]).coerceIn(0f, 500f)
            }
            for (s in style) pads(s.at("tblPr", "tblCellMar"), pads)
            pads(pr?.child("tblCellMar"), pads)
            val seen = pr?.child("tblLook")
            val bits = seen?.get("val")?.toIntOrNull(16) ?: 0x4A0
            fun seen(key: String, bit: Int) = seen?.flag(key) ?: (bits and bit != 0)
            val special = style.flatMap { it.all("tblStylePr") }.groupBy { it["type"].orEmpty() }
            val bandRows = last { it.value("tblStyleRowBandSize")?.toIntOrNull() }?.coerceAtLeast(1) ?: 1
            val bandColumns = last { it.value("tblStyleColBandSize")?.toIntOrNull() }?.coerceAtLeast(1) ?: 1
            val firstRow = seen("firstRow", 0x20)
            val lastRow = seen("lastRow", 0x40)
            val firstColumn = seen("firstColumn", 0x80)
            val lastColumn = seen("lastColumn", 0x100)
            val lines = !seen("noHBand", 0x200)
            val stripes = !seen("noVBand", 0x400)
            val rows = ArrayList<Node>()
            fun rows(of: Node) { for (c in of.children) when (c.name) { "tr" -> if (c.at("trPr", "del") == null) rows += c; "sdt" -> c.child("sdtContent")?.let(::rows); "ins", "moveTo" -> rows(c) } }
            rows(n)
            if (rows.isEmpty()) return null
            val grid = n.child("tblGrid")?.all("gridCol").orEmpty().map { WordStyles.twips(it["w"]).coerceAtLeast(0f) }.take(MOST_CELLS)
            val out = rows.mapIndexed { r, row ->
                val rp = row.child("trPr")
                val cells = ArrayList<Node>()
                fun cells(of: Node) { for (c in of.children) when (c.name) { "tc" -> if (c.child("tcPr")?.children.orEmpty().any { it.name == "cellDel" || it.name == "cellMerge" }) throw NotSimpleException("changes") else cells += c; "sdt" -> c.child("sdtContent")?.let(::cells) } }
                cells(row)
                val skip = (rp?.value("gridBefore")?.toIntOrNull() ?: 0).coerceIn(0, MOST_CELLS)
                var column = skip
                val total = maxOf(grid.size, cells.sumOf { it.child("tcPr")?.value("gridSpan")?.toIntOrNull() ?: 1 } + skip)
                val made = cells.take(MOST_CELLS).map { c ->
                    val p = c.child("tcPr")
                    if (p?.value("textDirection").let { it != null && it != "lrTb" }) throw NotSimpleException("text direction")
                    val span = (p?.value("gridSpan")?.toIntOrNull() ?: 1).coerceIn(1, MOST_CELLS)
                    val isFirst = firstColumn && column == 0
                    val isLast = lastColumn && column + span >= total
                    val top = firstRow && r == 0
                    val low = lastRow && r == rows.size - 1 && r > 0
                    val kinds = buildList {
                        add("wholeTable")
                        if (stripes && !isFirst && !isLast) add(if ((column - (if (firstColumn) 1 else 0)) / bandColumns % 2 == 0) "band1Vert" else "band2Vert")
                        if (lines && !top && !low) add(if ((r - (if (firstRow) 1 else 0)) / bandRows % 2 == 0) "band1Horz" else "band2Horz")
                        if (isFirst) add("firstCol")
                        if (isLast) add("lastCol")
                        if (top) add("firstRow")
                        if (low) add("lastRow")
                        if (top && isFirst) add("nwCell")
                        if (top && isLast) add("neCell")
                        if (low && isFirst) add("swCell")
                        if (low && isLast) add("seCell")
                    }
                    var own = Borders(
                        if (column == 0) edges.left else edges.down, if (r == 0) edges.top else edges.across, if (column + span >= total) edges.right else edges.down, if (r == rows.size - 1) edges.bottom else edges.across,
                    )
                    var ground = style.firstNotNullOfOrNull { it.at("tcPr", "shd")?.let(WordStyles::shade) }
                    var level = 't'
                    val looks = ArrayList<Node>(style)
                    fun apply(tc: Node, group: String?) {
                        tc.child("tcBorders")?.let(WordStyles::borders)?.let { b ->
                            // Within a group of cells its inner lines are the edges of the cells.
                            val wide = group == "firstRow" || group == "lastRow" || group?.endsWith("Horz") == true || group == "wholeTable"
                            val tall = group == "firstCol" || group == "lastCol" || group?.endsWith("Vert") == true || group == "wholeTable"
                            own = own.under(
                                if (group == null) b else Borders(
                                    if (wide && column > 0) b.down else b.left, if (tall && r > 0) b.across else b.top, if (wide && column + span < total) b.down else b.right, if (tall && r < rows.size - 1) b.across else b.bottom,
                                ),
                            )
                        }
                        tc.child("shd")?.let { ground = WordStyles.shade(it) }
                        tc.value("vAlign")?.let { level = if (it == "center") 'm' else if (it == "bottom") 'b' else 't' }
                    }
                    for (k in kinds) for (s in special[k].orEmpty()) { looks += s; s.child("tcPr")?.let { apply(it, k) } }
                    p?.let { apply(it, null) }
                    val room = pads.copyOf().also { pads(p?.child("tcMar"), it) }
                    val merge = p?.child("vMerge")
                    val goesOn = merge != null && merge["val"] != "restart"
                    val w = p?.child("tcW")
                    column += span
                    Table.Cell(
                        if (goesOn) emptyList() else all(c, looks), span, w?.takeIf { it["type"].let { t -> t == null || t == "dxa" } }?.let { WordStyles.twips(it["w"]) }?.takeIf { it > 0 }, w?.takeIf { it["type"] == "pct" }?.get("w")?.let(::share),
                        goesOn, merge != null && !goesOn, own, ground, room, level,
                    )
                }
                val high = rp?.child("trHeight")
                Table.Row(made, skip, WordStyles.twips(high?.get("val")).coerceIn(0f, 5000f), high?.get("hRule") == "exact", rp?.yes("cantSplit") == true, rp?.yes("tblHeader") == true)
            }
            val w = last { it.child("tblW") }
            return Table(
                grid, out, last { it.child("tblInd") }?.takeIf { it["type"] != "pct" }?.let { WordStyles.twips(it["w"]) } ?: 0f, WordStyles.side(last { it.value("jc") }), last { it.child("tblLayout") }?.get("type") == "fixed",
                w?.takeIf { it["type"] == "dxa" }?.let { WordStyles.twips(it["w"]) }?.takeIf { it > 0 }, w?.takeIf { it["type"] == "pct" }?.get("w")?.let(::share),
            )
        }

        /** Fiftieths of a hundredth, or a number with its sign. */
        private fun share(v: String) = (if (v.endsWith("%")) v.dropLast(1).realFloat()?.div(100) else v.realFloat()?.div(5000))?.takeIf { it > 0 }?.coerceAtMost(3f)

        // ---- Lines --------------------------------------------------------------------------------

        private inner class Line(private val table: List<Node>) {
            private val pieces = ArrayList<Piece>()
            private val names = ArrayList<String>()
            private var usual = styles.usual
            /** Fields that are open: what they ask for, whether their result has begun, and where it leads. */
            private val fields = ArrayList<Field>()

            private inner class Field { val asks = StringBuilder(); var answers = false; var link: String? = null; var silent = false }

            private val equation = Equation(width) { r -> styles.run(usual, r.all("rPr").lastOrNull()) }

            fun read(n: Node): Para? {
                val pr = n.child("pPr")
                val (base, letters) = styles.paragraph(pr?.value("pStyle"), table)
                val look = styles.para(base, pr)
                usual = letters
                val end = pr?.child("rPr")
                val mark = styles.run(letters, end)
                for (c in n.children) piece(c, null)
                // A paragraph that is hidden with its end is not there at all.
                if (mark.hidden && pieces.isEmpty()) return null
                return Para(Equation.side(n)?.let { look.copy(side = it, first = 0f) } ?: look, pieces, mark, styles.label(look, mark), names)
            }

            private fun piece(n: Node, link: String?) {
                when (n.name) {
                    "r" -> run(n, link)
                    "hyperlink" -> { val to = n["anchor"]?.let { "#$it" } ?: links[n["id"]]?.takeIf { it.outside }?.path; for (c in n.children) piece(c, to ?: link) }
                    "smartTag", "customXml", "dir", "bdo" -> for (c in n.children) piece(c, link)
                    "sdt" -> n.child("sdtContent")?.children?.forEach { piece(it, link) }
                    "bookmarkStart" -> n["name"]?.let { if (names.size < 100) names += it }
                    "fldSimple" -> {
                        val f = Field().apply { asks.append(n["instr"]) }
                        fields += f
                        answer(f, usual)
                        for (c in n.children) piece(c, link)
                        fields.removeLastOrNull()
                    }
                    "ins", "moveTo" -> for (c in n.children) piece(c, link)
                    "oMath" -> pieces += equation.pieces(n, wide = false)
                    "oMathPara" -> equation.lines(n, pieces)
                    "ruby" -> throw NotSimpleException(n.name)
                }
            }

            /** The result of a field comes, or its own one is put there. */
            private fun answer(f: Field, look: RunLook) {
                f.answers = true
                val words = f.asks.trim().split(Regex("\\s+"))
                when (words[0].uppercase()) {
                    "PAGE", "NUMPAGES", "SECTIONPAGES" -> {
                        val total = words[0].uppercase() != "PAGE"
                        val format = words.indexOf("\\*").let { i -> if (i < 0) null else when (words.getOrNull(i + 1)) { "roman" -> "lowerRoman"; "ROMAN", "Roman" -> "upperRoman"; "alphabetic" -> "lowerLetter"; "ALPHABETIC" -> "upperLetter"; "Arabic", "arabic" -> "decimal"; else -> null } }
                        if (fields.none { it.silent }) pieces += Piece.Number(total, format, look)
                        f.silent = true
                    }
                    "HYPERLINK" -> {
                        val to = Regex("\"([^\"]*)\"").findAll(f.asks).map { it.groupValues[1] }.toList()
                        f.link = if ("\\l" in words) to.lastOrNull()?.let { "#$it" } else to.firstOrNull()
                    }
                    "PAGEREF", "REF" -> if ("\\h" in words) f.link = words.getOrNull(1)?.let { "#$it" }
                    "EQ" -> throw NotSimpleException("field")
                }
            }

            private fun run(n: Node, outer: String?) {
                val look = styles.run(usual, n.child("rPr"))
                for (c in n.children) {
                    if (c.name == "fldChar") {
                        when (c["fldCharType"]) {
                            "begin" -> { if (fields.size > 50) throw NotSimpleException("fields"); fields += Field(); c.child("ffData")?.child("checkBox")?.let { b -> pieces += Piece.Words(if ((b.yes("checked") ?: b.yes("default")) == true) "☒" else "☐", look) } }
                            "separate" -> fields.lastOrNull()?.let { answer(it, look) }
                            "end" -> { fields.lastOrNull()?.let { if (!it.answers && it.asks.isNotEmpty()) answer(it, look) }; fields.removeLastOrNull() }
                        }
                        continue
                    }
                    if (c.name == "instrText") { fields.lastOrNull()?.let { if (it.asks.length < 5000) it.asks.append(c.text) }; continue }
                    if (look.hidden || fields.any { !it.answers || it.silent }) continue
                    val link = fields.lastOrNull { it.link != null }?.link ?: outer
                    when (c.name) {
                        "t" -> words(c.text, look, link)
                        "tab", "ptab" -> pieces += Piece.Tab(look, link)
                        "br" -> pieces += Piece.Break(when (c["type"]) { "page" -> 'p'; "column" -> 'c'; else -> 'l' }, look)
                        "cr" -> pieces += Piece.Break('l', look)
                        "noBreakHyphen" -> words("\u2011", look, link)
                        "sym" -> {
                            val font = c["font"].orEmpty()
                            val code = c["char"]?.toIntOrNull(16) ?: continue
                            words(WordStyles.signs((code and 0xFFFF).toChar().toString(), font), look.copy(signs = null), link)
                        }
                        "footnoteReference" -> note(foot, footPath, c, ++feetCount, look, false)
                        "endnoteReference" -> note(end, endPath, c, ++endCount, look, true)
                        "footnoteRef", "endnoteRef" -> words(noteMark, look, link)
                        "drawing" -> c.children.forEach { drawing(it, look, link) }
                        "pict", "object" -> old(c, look)
                        "ruby" -> throw NotSimpleException(c.name)
                    }
                }
            }

            private fun words(text: String, look: RunLook, link: String?) {
                if (text.isEmpty()) return
                if (text.any { it.code in 0x590..0x8FF || it.code in 0xFB1D..0xFDFF || it.code in 0xFE70..0xFEFE }) throw NotSimpleException("from right to left")
                pieces += Piece.Words(if (look.signs != null) WordStyles.signs(text, look.signs) else text, look, link)
            }

            private fun note(all: Map<String, Node>, path: String?, n: Node, count: Int, look: RunLook, atEnd: Boolean) {
                val own = all[n["id"]] ?: return
                val mark = if (n.flag("customMarkFollows") == true) "" else WordStyles.number(count, if (atEnd) "lowerRoman" else null)
                val note = Footnote(mark, Story(zip, path.orEmpty(), path?.let { files.links(zip, it) }.orEmpty(), noteMark = mark).all(own))
                if (atEnd) { endnotes += note; words(mark, look, null) } else pieces += Piece.Note(note, look)
            }

            // ---- Drawings -------------------------------------------------------------------------

            private fun drawing(n: Node, look: RunLook, link: String?) {
                val size = n.child("extent") ?: return
                val w = px(size["cx"]).coerceIn(0f, 5000f)
                val h = px(size["cy"]).coerceIn(0f, 5000f)
                val thing = n.at("graphic", "graphicData")?.children?.firstOrNull() ?: return
                if (thing.name !in THINGS) throw NotSimpleException(thing.name)
                if (n.child("docPr")?.flag("hidden") == true) return
                val parts = drawings.one(thing)
                if (parts.isEmpty()) return
                if (n.name == "inline") { pieces += Piece.Picture(parts, w, h, look, n.at("docPr", "hlinkClick")?.get("id")?.let { links[it] }?.takeIf { it.outside }?.path ?: link); return }
                val x = n.child("positionH")
                val y = n.child("positionV")
                fun at(p: Node?) = px(p?.child("posOffset")?.text?.trim())
                if (x?.child("pctPosHOffset") != null || y?.child("pctPosVOffset") != null) throw NotSimpleException("place")
                val simple = n.flag("simplePos") == true
                val point = n.child("simplePos")
                val wrap = when {
                    n.child("wrapTopAndBottom") != null -> Afloat.Wrap.ABOVE
                    listOf("wrapSquare", "wrapTight", "wrapThrough").any { n.child(it) != null } -> Afloat.Wrap.AROUND
                    else -> Afloat.Wrap.NONE
                }
                pieces += Piece.Floating(
                    Afloat(
                        parts, w, h, if (simple) "page" else x?.get("relativeFrom") ?: "column", x?.child("align")?.text?.trim(), if (simple) px(point?.get("x")) else at(x), if (simple) "page" else y?.get("relativeFrom") ?: "paragraph", y?.child("align")?.text?.trim(),
                        if (simple) px(point?.get("y")) else at(y), wrap, FloatArray(4) { px(n[listOf("distL", "distT", "distR", "distB")[it]]).coerceIn(0f, 500f) }, n.flag("behindDoc") == true && wrap == Afloat.Wrap.NONE, n.flag("layoutInCell") != false,
                    ),
                    look,
                )
            }

            /** What Word drew before 2010. */
            private fun old(n: Node, look: RunLook) {
                val shapes = n.children.filter { it.name in OLD_SHAPES }
                for (s in shapes) {
                    val style = s["style"].orEmpty().split(';').associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim() }
                    if (s["hr"] == "t") {
                        val high = length(style["height"])?.coerceIn(1f, 50f) ?: 2f
                        val colour = s["fillcolor"]?.removePrefix("#")?.let(WordStyles::colour) ?: Inks.GREY
                        pieces += Piece.Picture(listOf(Drawing.Part(Figure("rect", Ground(colour), null))), length(style["width"])?.takeIf { it > 0 } ?: Float.MAX_VALUE, high, look)
                        continue
                    }
                    val data = s.child("imagedata") ?: throw NotSimpleException("old drawing")
                    if (style["position"] == "absolute" || s.name == "group") throw NotSimpleException("old drawing")
                    val path = links[data["id"]]?.takeIf { !it.outside }?.path ?: continue
                    val w = (length(style["width"]) ?: continue).coerceIn(0f, 5000f)
                    val h = (length(style["height"]) ?: continue).coerceIn(0f, 5000f)
                    fun cut(key: String) = data[key]?.let { v -> if (v.endsWith("f")) v.dropLast(1).realFloat()?.div(65536) else v.realFloat() }?.coerceIn(0f, 0.99f) ?: 0f
                    val cut = floatArrayOf(cut("cropleft"), cut("croptop"), cut("cropright"), cut("cropbottom")).takeIf { c -> c.any { it > 0 } }
                    pieces += Piece.Picture(listOf(Drawing.Part(Picture(path.substringAfterLast('.').lowercase(), cut) { files.bytes(path) })), w, h, look)
                }
            }

            private fun length(v: String?): Float? = v?.let { if (it.last().isDigit()) it.realFloat() else WordStyles.twips(it) }?.takeIf { it > 0 }
        }

        private fun px(v: String?) = ((v?.toDoubleOrNull() ?: 0.0) / Inks.EMU).toFloat().coerceIn(-20_000f, 20_000f)

        private fun written(shape: Node): Drawing.Content? {
            val text = shape.at("txbx", "txbxContent") ?: return null
            val pr = shape.child("bodyPr")
            if (pr?.get("vert").let { it != null && it != "horz" }) throw NotSimpleException("text direction")
            fun pad(key: String, usual: Float) = pr?.get(key)?.let(::px)?.coerceIn(0f, 500f) ?: usual
            return box(all(text), floatArrayOf(pad("lIns", 9.6f), pad("tIns", 4.8f), pad("rIns", 9.6f), pad("bIns", 4.8f)), when (pr?.get("anchor")) { "ctr" -> Level.MIDDLE; "b" -> Level.BOTTOM; else -> Level.TOP })
        }
    }

    private companion object {
        /** Newer ways to draw that are understood here. */
        val KNOWN = setOf("wps", "wpg", "w14", "w15", "a14")
        val THINGS = setOf("pic", "chart", "wsp", "wgp")
        val OLD_SHAPES = setOf("shape", "rect", "group", "line", "oval", "roundrect", "polyline")
        val CHANGES = setOf("ins", "del", "moveFrom", "moveTo")
        val FRAME = listOf("w", "h", "hRule", "x", "y", "xAlign", "yAlign", "hAnchor", "vAnchor", "wrap", "dropCap")
        const val MOST_COLUMNS = 20
        const val MOST_CELLS = 200
        const val MOST_BLOCKS = 200_000
    }
}
