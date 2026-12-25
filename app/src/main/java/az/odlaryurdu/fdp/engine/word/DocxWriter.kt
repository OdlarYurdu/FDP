package az.odlaryurdu.fdp.engine.word

import java.io.OutputStream
import java.net.URI
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Writes the content as a Word document (WordprocessingML in a ZIP file). */
internal class DocxWriter(private val content: WordContent, private val title: String = "") {

    private class Part(val name: String) {
        val xml = StringBuilder()
        val relations = StringBuilder()
        var count = 0
    }

    private val pictures = ArrayList<Pair<String, Picture>>()
    private val pictureNames = HashMap<Picture, String>()
    private val lists = StringBuilder()
    private val instances = StringBuilder()
    private var listCount = 0
    private var drawingCount = 0
    private lateinit var part: Part
    private val addresses = HashMap<Pair<Part, String>, String>()

    fun write(out: OutputStream) {
        val document = Part("document")
        val running = content.running
        val stories = listOf(
            Triple("header1", "default", running.header), Triple("footer1", "default", running.footer),
            Triple("header2", "even", running.evenHeader.orEmpty()), Triple("footer2", "even", running.evenFooter.orEmpty()),
        ).filter { it.third.isNotEmpty() }.map { (name, pages, blocks) -> story(name, if (name.startsWith("header")) "hdr" else "ftr", blocks) to pages }
        part = document
        body(document, stories)
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val e = ZipEntry(name)
                e.time = 315_532_800_000L + 86_400_000L
                if (stored) {
                    e.method = ZipEntry.STORED
                    e.size = bytes.size.toLong()
                    e.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(e)
                zip.write(bytes)
                zip.closeEntry()
            }
            fun put(name: String, xml: String) = put(name, (HEAD + xml).toByteArray())
            put("[Content_Types].xml", contentTypes(stories.map { it.first.name }))
            put("_rels/.rels", """<Relationships xmlns="$PACKAGE/relationships"><Relationship Id="rId1" Type="$OFFICE/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="rId2" Type="$PACKAGE/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>""")
            put("docProps/core.xml", """<cp:coreProperties xmlns:cp="$PACKAGE/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>${escape(title)}</dc:title><dc:creator></dc:creator></cp:coreProperties>""")
            put("word/document.xml", document.xml.toString())
            put("word/styles.xml", styles())
            put("word/settings.xml", """<w:settings $NAMESPACES><w:zoom w:percent="100"/><w:defaultTabStop w:val="720"/>${if (content.hyphenate) "<w:autoHyphenation/>" else ""}${if (running.evenHeader != null) "<w:evenAndOddHeaders/>" else ""}<w:characterSpacingControl w:val="doNotCompress"/><w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat></w:settings>""")
            put("word/numbering.xml", """<w:numbering $NAMESPACES>$lists$instances</w:numbering>""")
            val fixed = StringBuilder()
            listOf("styles", "settings", "numbering").forEach { fixed.append("""<Relationship Id="r_$it" Type="$OFFICE/relationships/$it" Target="$it.xml"/>""") }
            stories.map { it.first }.forEach { fixed.append("""<Relationship Id="r_${it.name}" Type="$OFFICE/relationships/${it.name.dropLast(1)}" Target="${it.name}.xml"/>""") }
            put("word/_rels/document.xml.rels", """<Relationships xmlns="$PACKAGE/relationships">$fixed${document.relations}</Relationships>""")
            for ((p, _) in stories) {
                put("word/${p.name}.xml", p.xml.toString())
                put("word/_rels/${p.name}.xml.rels", """<Relationships xmlns="$PACKAGE/relationships">${p.relations}</Relationships>""")
            }
            for ((name, picture) in pictures) put("word/media/$name", picture.bytes, stored = true)
        }
    }

    // ---- Parts --------------------------------------------------------------------------------

    private fun story(name: String, tag: String, blocks: List<Block>): Part {
        val p = Part(name)
        part = p
        p.xml.append("<w:$tag $NAMESPACES>")
        blocks(blocks, end = true)
        p.xml.append("</w:$tag>")
        return p
    }

    private fun body(p: Part, stories: List<Pair<Part, String>>) {
        p.xml.append("<w:document $NAMESPACES><w:body>")
        content.sections.forEachIndexed { i, s ->
            val last = i == content.sections.lastIndex
            blocks(s.blocks, end = true, properties = if (last) null else properties(s, i, stories))
            if (last) p.xml.append(properties(s, i, stories))
        }
        p.xml.append("</w:body></w:document>")
    }

    /** @param stories headers and footers, and which pages they are for */
    private fun properties(s: Section, index: Int, stories: List<Pair<Part, String>>) = buildString {
        append("<w:sectPr>")
        for ((p, pages) in stories) append("""<w:${p.name.dropLast(1)}Reference w:type="$pages" r:id="r_${p.name}"/>""")
        append("""<w:type w:val="${if (s.newPage) "nextPage" else "continuous"}"/>""")
        append("""<w:pgSz w:w="${twips(min(s.width, LARGEST))}" w:h="${twips(min(s.height, LARGEST))}"${if (s.width > s.height) " w:orient=\"landscape\"" else ""}/>""")
        val m = s.margins
        val head = content.running.header.let { if (it.isEmpty()) 36f else minOf(m.top * 0.5f, 36f) }
        append("""<w:pgMar w:top="${twips(m.top)}" w:right="${twips(m.right)}" w:bottom="${twips(m.bottom)}" w:left="${twips(m.left)}" w:header="${twips(head)}" w:footer="${twips(minOf(m.bottom * 0.5f, 30f))}" w:gutter="0"/>""")
        val number = content.running.firstNumber
        if (index == 0 && number != null && number != 1 && number >= 0) append("""<w:pgNumType w:start="$number"/>""")
        if (s.columns.size > 1) {
            append("""<w:cols w:num="${s.columns.size}" w:equalWidth="0">""")
            s.columns.forEach { append("""<w:col w:w="${twips(it.width)}" w:space="${twips(it.space)}"/>""") }
            append("</w:cols>")
        } else append("""<w:cols w:space="708"/>""")
        if (index == 0 && !content.running.onFirstPage) append("<w:titlePg/>")
        append("</w:sectPr>")
    }

    /** [properties] belong to the section that ends here; Word keeps them in its last paragraph. */
    private fun blocks(blocks: List<Block>, end: Boolean, properties: String? = null, keep: Boolean = false) {
        var columnBreak = false
        blocks.forEachIndexed { i, b ->
            val next = blocks.getOrNull(i + 1)
            val last = i == blocks.lastIndex
            when (b) {
                is ColumnBreak -> columnBreak = true
                is ParagraphBlock -> {
                    paragraph(b, after = (next as? TableBlock)?.before ?: 0f, columnBreak, if (last) properties else null, keep = keep || belongs(b, next))
                    columnBreak = false
                }
                is TableBlock -> {
                    if (columnBreak) spacer(columnBreak = true) else if (i == 0 && b.before > 1f) spacer(b.before)
                    columnBreak = false
                    table(b)
                    // Tables that touch would become one, and a cell or a section has to end with a paragraph.
                    if (next is TableBlock || last && end) spacer((next as? TableBlock)?.before ?: 0f, properties = if (last) properties else null)
                }
            }
        }
        if (blocks.lastOrNull() is ColumnBreak || blocks.isEmpty()) spacer(properties = properties)
    }

    /** The name above a picture or a table, and a picture with the text below it, must not end up on two pages. */
    private fun belongs(b: ParagraphBlock, next: Block?): Boolean {
        if (b.exact) return false
        fun pictures(p: ParagraphBlock) = p.runs.any { it is PictureRun && it.float == null && it.drop == 0f } && p.text.isBlank()
        if (next is TableBlock) return b.lineCount < 4 && !pictures(b)
        return next is ParagraphBlock && !next.startsPage && (pictures(b) && next.lineCount < 6 || b.lineCount == 1 && !pictures(b) && pictures(next))
    }

    private fun spacer(height: Float = 0f, columnBreak: Boolean = false, properties: String? = null) {
        part.xml.append("""<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="${twips(height.coerceIn(1f, 500f))}" w:lineRule="exact"/><w:rPr><w:sz w:val="2"/></w:rPr>${properties.orEmpty()}</w:pPr>${if (columnBreak) "<w:r><w:br w:type=\"column\"/></w:r>" else ""}</w:p>""")
    }

    // ---- Paragraphs ---------------------------------------------------------------------------

    private fun paragraph(p: ParagraphBlock, after: Float, columnBreak: Boolean, properties: String?, keep: Boolean = false) {
        val x = part.xml
        val base = content.headings[p.heading] ?: content.body
        x.append("<w:p><w:pPr>")
        if (p.heading > 0) x.append("""<w:pStyle w:val="Heading${p.heading}"/>""")
        if (keep) x.append("<w:keepNext/>")
        if (p.pageBreak) x.append("<w:pageBreakBefore/>")
        p.mark?.let { x.append("""<w:numPr><w:ilvl w:val="0"/><w:numId w:val="${list(it, p)}"/></w:numPr>""") }
        p.ruleBelow?.let { x.append("""<w:pBdr><w:bottom w:val="single" w:sz="${(it.thick * 8).roundToInt().coerceIn(4, 48)}" w:space="${it.gap.roundToInt().coerceIn(0, 31)}" w:color="${hex(it.color)}"/></w:pBdr>""") }
        p.background?.let { x.append("""<w:shd w:val="clear" w:color="auto" w:fill="${hex(it)}"/>""") }
        val tabs = p.tabs.distinctBy { twips(it.at) }.sortedBy { it.at }.filter { it.at > 0 }
        if (tabs.isNotEmpty()) {
            x.append("<w:tabs>")
            tabs.forEach { x.append("""<w:tab w:val="${if (it.align == Align.RIGHT) "right" else "left"}"${if (it.dots) " w:leader=\"dot\"" else ""} w:pos="${twips(it.at)}"/>""") }
            x.append("</w:tabs>")
        }
        x.append("<w:spacing w:before=\"${twips(p.before.coerceAtMost(500f) * (if (p.exact) 1f else 0.94f))}\" w:after=\"${twips(after.coerceAtMost(500f))}\"")
        val text = p.runs.filterIsInstance<TextRun>().maxByOrNull { it.text.length }?.look
        if (p.leading != null && text != null && p.runs.none { it is PictureRun && it.float == null && it.drop == 0f }) {
            // Slightly closer than printed, as other fonts and missing hyphens can make a page a line longer.
            val multiple = (if (p.exact) 1f else 0.985f) * p.leading / (p.size * FontNames.lineHeight(text.look.font))
            x.append(""" w:line="${((if (abs(multiple - 1) < 0.04f) 1f else multiple.coerceIn(0.75f, 3f)) * 240).roundToInt()}" w:lineRule="auto"""")
        } else x.append(""" w:line="240" w:lineRule="auto"""")
        x.append("/>")
        val left = twips(p.left)
        val first = twips(p.first)
        if (left != 0 || first != 0 || p.right > 0 || p.mark != null) x.append("""<w:ind w:left="$left" w:right="${twips(p.right)}" ${if (first < 0) "w:hanging=\"${-first}\"" else "w:firstLine=\"$first\""}/>""")
        val align = when (p.align) { Align.LEFT -> null; Align.CENTER -> "center"; Align.RIGHT -> "right"; Align.JUSTIFY -> "both" }
        align?.let { x.append("""<w:jc w:val="$it"/>""") }
        if (p.runs.all { it is PictureRun && it.float != null }) x.append("""<w:rPr><w:sz w:val="${(p.size * 2).roundToInt().coerceAtLeast(2)}"/></w:rPr>""")
        properties?.let(x::append)
        x.append("</w:pPr>")
        if (columnBreak) x.append("<w:r><w:br w:type=\"column\"/></w:r>")
        val lastLook = text ?: base
        for (r in p.runs) when (r) {
            is TextRun -> {
                val link = r.look.link?.let(::link)
                if (link != null) x.append("""<w:hyperlink r:id="$link">""")
                x.append("<w:r>").append(look(r.look, base)).append("<w:t xml:space=\"preserve\">").append(escape(r.text)).append("</w:t></w:r>")
                if (link != null) x.append("</w:hyperlink>")
            }
            is TabRun -> x.append("<w:r><w:tab/></w:r>")
            is PageNumber -> {
                val l = look(lastLook, base)
                x.append("""<w:r>$l<w:fldChar w:fldCharType="begin"/></w:r><w:r>$l<w:instrText xml:space="preserve"> PAGE </w:instrText></w:r><w:r>$l<w:fldChar w:fldCharType="separate"/></w:r><w:r>$l<w:t>1</w:t></w:r><w:r>$l<w:fldChar w:fldCharType="end"/></w:r>""")
            }
            is PictureRun -> picture(r)
            is MathRun -> {
                val size = (r.formula.size * 2).roundToInt()
                val look = (if (r.formula.color != content.body.look.color) """<w:color w:val="${hex(r.formula.color)}"/>""" else "") +
                    """<w:sz w:val="$size"/><w:szCs w:val="$size"/>"""
                val equation = "<m:oMath>${r.formula.omml(look)}</m:oMath>"
                x.append(if (!r.alone) equation else """<m:oMathPara><m:oMathParaPr><m:jc m:val="${if (p.align == Align.CENTER) "center" else "left"}"/></m:oMathParaPr>$equation</m:oMathPara>""")
            }
        }
        x.append("</w:p>")
    }

    private fun look(l: RunLook, base: RunLook) = buildString {
        if (l.look.font != base.look.font) append(fonts(l.look.font))
        if (l.look.bold != base.look.bold) append(if (l.look.bold) "<w:b/><w:bCs/>" else "<w:b w:val=\"0\"/><w:bCs w:val=\"0\"/>")
        if (l.look.italic != base.look.italic) append(if (l.look.italic) "<w:i/><w:iCs/>" else "<w:i w:val=\"0\"/><w:iCs w:val=\"0\"/>")
        if (l.strike) append("<w:strike/>")
        if (l.look.color != base.look.color) append("""<w:color w:val="${hex(l.look.color)}"/>""")
        if (l.stretch != 100) append("""<w:w w:val="${l.stretch}"/>""")
        if (l.size != base.size) (l.size * 2).roundToInt().coerceIn(2, 3276).let { append("""<w:sz w:val="$it"/><w:szCs w:val="$it"/>""") }
        if (l.underline) append("<w:u w:val=\"single\"/>")
        l.background?.let { append("""<w:shd w:val="clear" w:color="auto" w:fill="${hex(it)}"/>""") }
        if (l.lift != Lift.NONE) append("""<w:vertAlign w:val="${if (l.lift == Lift.SUPER) "superscript" else "subscript"}"/>""")
    }.let { if (it.isEmpty()) "" else "<w:rPr>$it</w:rPr>" }

    private fun fonts(name: String) = escape(name).let { """<w:rFonts w:ascii="$it" w:hAnsi="$it" w:eastAsia="$it" w:cs="$it"/>""" }

    private fun link(address: String): String? {
        if (LINKS.none { address.startsWith(it, ignoreCase = true) }) return null
        // Word calls a document damaged when a single address in it is none.
        val valid = LETTERS.replace(address.trim()) { m -> m.value.toByteArray().joinToString("") { "%" + (it.toInt() and 0xFF or 0x100).toString(16).drop(1).uppercase() } }
        if (runCatching { URI(valid) }.isFailure) return null
        return addresses.getOrPut(part to address) {
            val id = "l${++part.count}"
            part.relations.append("""<Relationship Id="$id" Type="$OFFICE/relationships/hyperlink" Target="${escape(valid)}" TargetMode="External"/>""")
            id
        }
    }

    // ---- Lists --------------------------------------------------------------------------------

    private class OpenList(val mark: ListMark, val left: Float, val id: Int, var number: Int?)
    private val open = ArrayList<OpenList>()

    private fun list(mark: ListMark, p: ParagraphBlock): Int {
        val same = open.lastOrNull { it.mark.matches(mark) && abs(it.left - p.left) < 5f && (mark.number == null || it.number == mark.number - 1) }
        if (same != null) {
            same.number = mark.number
            // A new outer item ends the lists inside the one before.
            if (mark.number != null) open.removeAll { it.left > p.left + 5f && it.mark.number != null }
            return same.id
        }
        val id = ++listCount
        open += OpenList(mark, p.left, id, mark.number)
        lists.append("""<w:abstractNum w:abstractNumId="$id"><w:multiLevelType w:val="hybridMultilevel"/>""")
        for (level in 0..8) {
            val format = if (level == 0) mark.format else if (mark.number == null) NumberFormat.BULLET else listOf(NumberFormat.DECIMAL, NumberFormat.LOWER_LETTER, NumberFormat.LOWER_ROMAN)[level % 3]
            val text = if (format == NumberFormat.BULLET) (if (level == 0) mark.prefix else listOf("•", "◦", "▪")[level % 3]) else if (level == 0) "${mark.prefix}%1${mark.suffix}" else "%${level + 1}."
            val left = twips(p.left) + level * 360
            val look = if (level == 0) look(mark.look.copy(background = null, link = null), content.body) else ""
            lists.append("""<w:lvl w:ilvl="$level"><w:start w:val="${if (level == 0) max(mark.number ?: 1, 0) else 1}"/><w:numFmt w:val="${format.word}"/><w:lvlText w:val="${escape(text)}"/><w:lvlJc w:val="left"/><w:pPr><w:ind w:left="$left" w:hanging="${twips(-p.first).coerceAtLeast(0)}"/></w:pPr>$look</w:lvl>""")
        }
        lists.append("</w:abstractNum>")
        instances.append("""<w:num w:numId="$id"><w:abstractNumId w:val="$id"/></w:num>""")
        return id
    }

    // ---- Pictures -----------------------------------------------------------------------------

    private fun picture(r: PictureRun) {
        val name = pictureNames.getOrPut(r.picture) { "image${pictures.size + 1}.${r.picture.type}".also { pictures += it to r.picture } }
        val id = "p${++part.count}"
        part.relations.append("""<Relationship Id="$id" Type="$OFFICE/relationships/image" Target="media/$name"/>""")
        val n = ++drawingCount
        val size = """cx="${emu(r.width)}" cy="${emu(r.height)}""""
        val graphic = """<a:graphic xmlns:a="$DRAWING/main"><a:graphicData uri="$DRAWING/picture"><pic:pic xmlns:pic="$DRAWING/picture"><pic:nvPicPr><pic:cNvPr id="$n" name="$name"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="$id"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext $size/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic>"""
        part.xml.append(if (r.drop > 0.5f) "<w:r><w:rPr><w:position w:val=\"-${(r.drop * 2).roundToInt()}\"/></w:rPr><w:drawing>" else "<w:r><w:drawing>")
        val f = r.float
        if (f == null) part.xml.append("""<wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent $size/><wp:docPr id="$n" name="$name"/><wp:cNvGraphicFramePr/>$graphic</wp:inline>""")
        else part.xml.append(
            """<wp:anchor distT="0" distB="0" distL="114300" distR="114300" simplePos="0" relativeHeight="$n" behindDoc="${if (f.behind) 1 else 0}" locked="0" layoutInCell="1" allowOverlap="1"><wp:simplePos x="0" y="0"/><wp:positionH relativeFrom="${if (f.page) "page" else "column"}"><wp:posOffset>${emu(f.x)}</wp:posOffset></wp:positionH><wp:positionV relativeFrom="${if (f.page) "page" else "paragraph"}"><wp:posOffset>${emu(f.y)}</wp:posOffset></wp:positionV><wp:extent $size/><wp:effectExtent l="0" t="0" r="0" b="0"/>${if (f.behind) "<wp:wrapNone/>" else "<wp:wrapSquare wrapText=\"bothSides\"/>"}<wp:docPr id="$n" name="$name"/><wp:cNvGraphicFramePr/>$graphic</wp:anchor>""",
        )
        part.xml.append("</w:drawing></w:r>")
    }

    // ---- Tables -------------------------------------------------------------------------------

    private fun table(t: TableBlock) {
        val x = part.xml
        fun border(name: String, color: Int?) = if (color == null) """<w:$name w:val="nil"/>""" else """<w:$name w:val="single" w:sz="4" w:space="0" w:color="${hex(color)}"/>"""
        x.append("""<w:tbl><w:tblPr><w:tblW w:w="${twips(t.columns.sum())}" w:type="dxa"/><w:tblInd w:w="${twips(t.left)}" w:type="dxa"/><w:tblLayout w:type="fixed"/><w:tblCellMar><w:left w:w="${twips(t.margin)}" w:type="dxa"/><w:right w:w="${twips(t.margin)}" w:type="dxa"/></w:tblCellMar></w:tblPr><w:tblGrid>""")
        t.columns.forEach { x.append("""<w:gridCol w:w="${twips(it)}"/>""") }
        x.append("</w:tblGrid>")
        // A small table stays on one page. In a large one at least the first rows do, so that its head is not left alone.
        val together = if (t.rows.sum() < SMALL_TABLE) t.rows.lastIndex else min(3, t.rows.lastIndex)
        for (r in t.rows.indices) {
            val keep = r < together
            x.append("""<w:tr><w:trPr><w:cantSplit/><w:trHeight w:val="${twips(t.rows[r])}" w:hRule="atLeast"/></w:trPr>""")
            for (c in t.cells.filter { r in it.row until it.row + it.rows }.sortedBy { it.column }) {
                x.append("""<w:tc><w:tcPr><w:tcW w:w="${twips((c.column until c.column + c.columns).sumOf { t.columns[it].toDouble() }.toFloat())}" w:type="dxa"/>""")
                if (c.columns > 1) x.append("""<w:gridSpan w:val="${c.columns}"/>""")
                if (c.rows > 1) x.append(if (r == c.row) "<w:vMerge w:val=\"restart\"/>" else "<w:vMerge/>")
                x.append("<w:tcBorders>")
                x.append(border("top", if (r == c.row) c.borders.top else null)).append(border("left", c.borders.left))
                x.append(border("bottom", if (r == c.row + c.rows - 1) c.borders.bottom else null)).append(border("right", c.borders.right))
                x.append("</w:tcBorders>")
                c.background?.let { x.append("""<w:shd w:val="clear" w:color="auto" w:fill="${hex(it)}"/>""") }
                if (c.middle) x.append("<w:vAlign w:val=\"center\"/>")
                x.append("</w:tcPr>")
                if (r == c.row && c.blocks.isNotEmpty()) blocks(c.blocks, end = true, keep = keep) else {
                    // Empty cells must not make a low row higher.
                    val size = (t.rows[r] / 1.3f).coerceIn(1f, content.body.size)
                    x.append("""<w:p><w:pPr>${if (keep) "<w:keepNext/>" else ""}<w:spacing w:before="0" w:after="0"/><w:rPr><w:sz w:val="${(size * 2).roundToInt()}"/></w:rPr></w:pPr></w:p>""")
                }
                x.append("</w:tc>")
            }
            x.append("</w:tr>")
        }
        x.append("</w:tbl>")
    }

    // ---- Styles -------------------------------------------------------------------------------

    private fun styles() = buildString {
        val b = content.body
        append("""<w:styles $NAMESPACES><w:docDefaults><w:rPrDefault><w:rPr>${fonts(b.look.font)}<w:sz w:val="${(b.size * 2).roundToInt()}"/><w:szCs w:val="${(b.size * 2).roundToInt()}"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>""")
        append("""<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style>""")
        append("""<w:style w:type="character" w:default="1" w:styleId="DefaultParagraphFont"><w:name w:val="Default Paragraph Font"/><w:uiPriority w:val="1"/><w:semiHidden/></w:style>""")
        append("""<w:style w:type="table" w:default="1" w:styleId="TableNormal"><w:name w:val="Normal Table"/><w:uiPriority w:val="99"/><w:semiHidden/><w:tblPr><w:tblInd w:w="0" w:type="dxa"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr></w:style>""")
        append("""<w:style w:type="numbering" w:default="1" w:styleId="NoList"><w:name w:val="No List"/><w:semiHidden/></w:style>""")
        for (level in 1..5) {
            val l = content.headings[level] ?: b.copy(look = b.look.copy(bold = true), size = max(b.size, b.size * (1.7f - level * 0.15f)).let { (it * 2).roundToInt() / 2f })
            append("""<w:style w:type="paragraph" w:styleId="Heading$level"><w:name w:val="heading $level"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:uiPriority w:val="9"/><w:qFormat/><w:pPr><w:keepNext/><w:outlineLvl w:val="${level - 1}"/></w:pPr>${look(l, b)}</w:style>""")
        }
        append("""<w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:uiPriority w:val="10"/><w:qFormat/>${look(b.copy(size = (b.size * 2.2f).roundToInt().toFloat()), b)}</w:style>""")
        append("""<w:style w:type="paragraph" w:styleId="Quote"><w:name w:val="Quote"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:uiPriority w:val="29"/><w:qFormat/><w:pPr><w:ind w:left="567" w:right="567"/></w:pPr>${look(b.copy(look = b.look.copy(italic = true)), b)}</w:style>""")
        append("</w:styles>")
    }

    private fun contentTypes(stories: List<String>) = buildString {
        append("""<Types xmlns="$PACKAGE/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="png" ContentType="image/png"/><Default Extension="jpeg" ContentType="image/jpeg"/>""")
        append("""<Override PartName="/word/document.xml" ContentType="$TYPE.document.main+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>""")
        listOf("styles", "settings", "numbering").forEach { append("""<Override PartName="/word/$it.xml" ContentType="$TYPE.$it+xml"/>""") }
        stories.forEach { append("""<Override PartName="/word/$it.xml" ContentType="$TYPE.${it.dropLast(1)}+xml"/>""") }
        append("</Types>")
    }

    companion object {
        private const val HEAD = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" + "\n"
        private const val PACKAGE = "http://schemas.openxmlformats.org/package/2006"
        private const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006"
        private const val DRAWING = "http://schemas.openxmlformats.org/drawingml/2006"
        private const val TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml"
        private const val NAMESPACES = """xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="$OFFICE/relationships" xmlns:wp="$DRAWING/wordprocessingDrawing" xmlns:m="$OFFICE/math""""
        /** What has no place in an address: spaces, quotes, and per cent signs that stand for nothing. */
        private val LETTERS = Regex("""[\s"<>\\^`{|}\p{Cntrl}]|%(?![0-9A-Fa-f]{2})""")
        private val LINKS = listOf("http://", "https://", "mailto:")

        /** Points: 22 inches, more is an error for Word. */
        private const val LARGEST = 1584f

        /** Points; about a third of a page. */
        private const val SMALL_TABLE = 260f

        private fun twips(points: Float) = (points * 20).roundToInt()
        private fun emu(points: Float) = (points * 12700).roundToInt()
        private fun hex(color: Int) = "%06X".format(color and 0xFFFFFF)

        /** Text safe for XML: control characters are not allowed in it at all. */
        fun escape(text: String) = buildString(text.length) {
            var i = 0
            while (i < text.length) {
                val c = text.codePointAt(i)
                i += Character.charCount(c)
                when {
                    c == '&'.code -> append("&amp;")
                    c == '<'.code -> append("&lt;")
                    c == '>'.code -> append("&gt;")
                    c == '"'.code -> append("&quot;")
                    c == 9 || c in 0x20..0xD7FF || c in 0xE000..0xFFFD || c > 0xFFFF -> appendCodePoint(c)
                }
            }
        }
    }
}
