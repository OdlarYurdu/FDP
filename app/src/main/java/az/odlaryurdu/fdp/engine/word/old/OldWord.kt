package az.odlaryurdu.fdp.engine.word.old

import az.odlaryurdu.fdp.engine.remembered
import az.odlaryurdu.fdp.engine.word.DocxWriter.Companion.escape
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min

/** Makes a DOCX of a document of Word 97 to 2003 (.doc). Both know nearly the same looks, so most of them are only named anew. */
object OldWord {
    /**
     * @throws OldWordLocked when it has a password
     * @throws TooOldWord when it is from before Word 97
     */
    @Throws(IOException::class)
    fun convert(source: File, target: File) = try {
        CompoundFile(source).use { file -> OldWordWriter(OldDocument(file)).let { w -> target.outputStream().buffered().use(w::write) } }
    } catch (e: RuntimeException) {
        // Whatever the file claims, it must not take the app with it.
        throw IOException("Damaged document", e)
    }

    /** Whether [file] is a document of the old Word, and not one of Excel or a DOCX with a password. */
    fun isOldWord(file: File): Boolean = try {
        CompoundFile(file).use { it.stream("WordDocument") != null }
    } catch (_: IOException) {
        false
    }
}

internal class OldWordWriter(private val doc: OldDocument) {
    private class Part(val name: String) {
        val xml = StringBuilder()
        val links = StringBuilder()
        var count = 0
        /** The look of the text that was written last, and where it ends. */
        var last: Pair<String, Int>? = null
    }

    private class Paragraph(val from: Int, val mark: Int, val look: ParagraphProperties) {
        val depth = if (look.inTable || (look.depth ?: 0) > 0) (look.depth ?: 1).coerceIn(1, 30) else 0
    }

    /** Text that stands for something, like the number of the page. */
    private class Field {
        val code = StringBuilder()
        var hasResult = false
        /** What it stands for has been written already. */
        var isDone = false
        var link: String? = null
        var data: Int? = null
        var embedded: Int? = null
        val isContents get() = hasResult && code.trimStart().startsWith("TOC", ignoreCase = true)
    }

    private val text = doc.text
    private val pictures = ArrayList<OldPicture>()
    private val ids = HashSet<String>().let { taken -> doc.styles.map { s -> if (s == null || s.kind !in 1..2) null else idOf(s).takeIf { taken.add(it.lowercase()) } ?: "S${s.number}".also { taken += it.lowercase() } } }

    /** Like Word makes them: "List Paragraph" is "ListParagraph". Editors show these where they do not know the name. */
    private fun idOf(s: OldDocument.Style) = if (s.number == 0) "Normal" else s.name.split(' ').joinToString("") { w -> w.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }.replaceFirstChar(Char::uppercaseChar) }.ifEmpty { "S${s.number}" }
    private val sections = doc.sections()
    private val sectionEnds = sections.associate { it }
    private val uses = doc.usedLists()?.let { it.i32(0).coerceIn(0, 2046) } ?: 0
    private val notes = listOf(marks(2), marks(46))
    private val stored by lazy { runCatching { doc.place(50)?.let { Drawings.pictures(it, doc::picture) } }.getOrNull().orEmpty() }
    private val shapes = Array(2) { n -> lazy { runCatching { doc.place(50)?.let { Drawings.shapes(it, n) } }.getOrNull().orEmpty() } }
    private val anchors = Array(2) { n -> lazy { doc.places(40 + n, 26)?.let { p -> (0 until p.count).associate { p.at[it] to p.info(it) } }.orEmpty() } }
    private val boxes = Array(2) { n -> lazy { textBoxes(n) } }
    private lateinit var part: Part
    private var fields = ArrayList<Field>()
    private var openLink: String? = null
    private var drawings = 0
    private var nesting = 0
    /** Pictures that keep the text off the lines beside them, in lines of their own around the paragraph that is being written. */
    private val above = StringBuilder()
    private val below = StringBuilder()
    /** 1 while headers are written, whose drawings are kept apart. */
    private var area = 0

    /** Where the marks of the footnotes or endnotes are, with their numbers. */
    private fun marks(n: Int): Map<Int, Int> = doc.places(n, 2)?.let { p -> (0 until p.count).associate { p.at[it] to it } }.orEmpty()

    private fun style(n: Int): String? = ids.getOrNull(n)
    private fun font(n: Int): String? = doc.fonts.getOrNull(n)?.let(::escape)?.ifEmpty { null }

    fun write(out: OutputStream) {
        val headers = ArrayList<Part>()
        val references = sections.indices.map { headers(it, headers) }
        val footnotes = notes(0, "footnote", 1, 3)
        val endnotes = notes(1, "endnote", 5, 47)
        val document = Part("document")
        part = document
        document.xml.append("<w:document $NAMES><w:body>")
        area = 0
        story(doc.part(0)) { mark -> sectionEnds[mark + 1]?.takeIf { it !== sections.last().second }?.let { s -> s.xml(references[sections.indexOfFirst { it.second === s }]) } }
        document.xml.append(sections.last().second.xml(references.last())).append("</w:body></w:document>")
        val extra = listOfNotNull(footnotes, endnotes)
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name).apply { time = 315_532_800_000L + 86_400_000L })
                zip.write(bytes)
                zip.closeEntry()
            }
            fun put(name: String, xml: String) = put(name, (HEAD + xml).toByteArray())
            put("[Content_Types].xml", types(headers, extra))
            put("_rels/.rels", """<Relationships xmlns="$PACKAGE/relationships"><Relationship Id="rId1" Type="$OFFICE/relationships/officeDocument" Target="word/document.xml"/></Relationships>""")
            val fixed = listOf("styles", "settings", "numbering").joinToString("") { """<Relationship Id="r_$it" Type="$OFFICE/relationships/$it" Target="$it.xml"/>""" } +
                (headers + extra).joinToString("") { """<Relationship Id="r_${it.name}" Type="$OFFICE/relationships/${it.name.trimEnd { c -> c.isDigit() }}" Target="${it.name}.xml"/>""" }
            put("word/document.xml", document.xml.toString())
            put("word/styles.xml", styles())
            put("word/numbering.xml", numbering())
            put("word/settings.xml", settings(footnotes != null, endnotes != null))
            for (p in headers + extra + document) {
                if (p !== document) put("word/${p.name}.xml", p.xml.toString())
                put("word/_rels/${p.name}.xml.rels", """<Relationships xmlns="$PACKAGE/relationships">${if (p === document) fixed else ""}${p.links}</Relationships>""")
            }
            pictures.forEachIndexed { i, p -> put("word/media/image${i + 1}.${p.type}", p.bytes) }
        }
    }

    // ---- Parts --------------------------------------------------------------------------------

    /** Writes the headers and footers of a section and tells how it names them. What it lacks is as in the section before. */
    private fun headers(section: Int, to: MutableList<Part>): String {
        val all = doc.places(11, 0) ?: return ""
        val base = doc.part(2)
        area = 1
        return buildString {
            for ((k, kind) in listOf("header" to "even", "header" to "default", "footer" to "even", "footer" to "default", "header" to "first", "footer" to "first").withIndex()) {
                val n = 6 + 6 * section + k
                if (n + 1 >= all.at.size) break
                val range = (base.first + all.at[n] until base.first + all.at[n + 1])
                if (range.isEmpty() || range.first < base.first || range.last > base.last) continue
                val tag = if (kind.first == "header") "hdr" else "ftr"
                val p = Part(kind.first + (to.size + 1))
                part = p
                p.xml.append("<w:$tag $NAMES>")
                story(range, guarded = true)
                p.xml.append("</w:$tag>")
                to += p
                append("""<w:${kind.first}Reference w:type="${kind.second}" r:id="r_${p.name}"/>""")
            }
        }
    }

    private fun notes(which: Int, name: String, texts: Int, places: Int): Part? {
        if (notes[which].isEmpty()) return null
        val all = doc.places(places, 0) ?: return null
        val base = doc.part(texts)
        area = 0
        val p = Part(name + "s")
        part = p
        p.xml.append("<w:${name}s $NAMES>")
        for ((i, kind) in listOf("separator", "continuationSeparator").withIndex()) p.xml.append("""<w:$name w:type="$kind" w:id="$i"><w:p><w:r><w:$kind/></w:r></w:p></w:$name>""")
        for (n in 0 until notes[which].size) {
            p.xml.append("""<w:$name w:id="${n + 2}">""")
            val range = if (n + 1 < all.at.size) (base.first + all.at[n] until min(base.first + all.at[n + 1], base.last + 1)) else IntRange.EMPTY
            if (range.isEmpty()) p.xml.append("<w:p/>") else story(range)
            p.xml.append("</w:$name>")
        }
        p.xml.append("</w:${name}s>")
        return p
    }

    /** The texts of text boxes, by the numbers of their shapes. */
    private fun textBoxes(which: Int): Map<Int, IntRange> {
        val base = doc.part(6 + which)
        val all = doc.places(if (which == 0) 56 else 58, 22) ?: return emptyMap()
        val found = HashMap<Int, IntRange>()
        for (i in 0 until all.count) {
            val range = base.first + all.at[i] until min(base.first + all.at[i + 1], base.last + 1)
            val reusable = all.info(i).u16(8) != 0
            if (!reusable && !range.isEmpty() && range.first >= base.first) found[all.info(i).i32(14)] = range
        }
        return found
    }

    // ---- Paragraphs and tables ------------------------------------------------------------------

    /**
     * Writes a part of the text.
     * @param guarded one more empty paragraph stands at the end, which does not belong to it
     * @param end what the paragraph that ends at a place has at its end
     */
    private fun story(range: IntRange, guarded: Boolean = false, end: (Int) -> String? = { null }) {
        val (outer, link) = fields to openLink
        fields = ArrayList()
        openLink = null
        val all = ArrayList<Paragraph>()
        var from = range.first
        for (i in range) {
            val c = text[i]
            if (c == '\r' || c == CELL || c == PAGE && i + 1 in sectionEnds && range.first == 0 || i == range.last) {
                all += Paragraph(from, if (c == '\r' || c == CELL || c == PAGE) i else i + 1, doc.paragraphAt(i))
                from = i + 1
            }
        }
        if (guarded && all.size > 1 && all.last().let { it.from == it.mark && it.depth == 0 }) all.removeAt(all.lastIndex)
        blocks(all, 0, end)
        if (all.isEmpty() || all.last().depth > 0) part.xml.append("<w:p/>")
        fields = outer
        openLink = link
    }

    private fun blocks(all: List<Paragraph>, depth: Int, end: (Int) -> String? = { null }) {
        var i = 0
        while (i < all.size) {
            if (all[i].depth <= depth) {
                paragraph(all[i], end(all[i].mark))
                i++
            } else {
                var to = i
                while (to < all.size && all[to].depth > depth) to++
                table(all.subList(i, to), depth + 1)
                i = to
            }
        }
    }

    private class Row(val look: RowProperties, val cells: List<List<Paragraph>>)

    private fun table(all: List<Paragraph>, depth: Int) {
        val rows = ArrayList<Row>()
        var cells = ArrayList<List<Paragraph>>()
        var cell = ArrayList<Paragraph>()
        for (p in all) {
            val here = p.depth == depth
            if (here && (if (depth == 1) p.look.endsRow else p.look.endsInnerRow)) {
                if (cell.isNotEmpty()) cells += cell
                rows += Row(doc.rowAt(p.mark), cells)
                cells = ArrayList()
                cell = ArrayList()
            } else {
                cell += p
                if (here && (if (depth == 1) text.getOrNull(p.mark) == CELL else p.look.endsInnerCell)) {
                    cells += cell
                    cell = ArrayList()
                }
            }
        }
        // Without its end nothing is known about a row, but its text must not get lost.
        val left = cells.flatten() + cell
        if (rows.isNotEmpty()) grid(rows, depth)
        if (left.isNotEmpty()) blocks(left, 30)
    }

    private fun grid(rows: List<Row>, depth: Int) {
        for (r in rows) if (r.look.edges.size < 2 || r.look.cells.size + 1 != r.look.edges.size) r.look.apply(even(r.cells.size.coerceIn(1, 63)))
        // Rows have their own cells. All places where one begins make the columns; hardly different ones are the same.
        val edges = ArrayList<Int>()
        for (e in rows.flatMap { it.look.edges.asIterable() }.sorted()) if (edges.isEmpty() || e - edges.last() > NEAR) edges += e
        if (edges.size < 2) edges += edges.last() + 720
        fun column(edge: Int) = edges.indexOfLast { it <= edge }.coerceAtLeast(0)
        val x = part.xml
        val margin = rows[0].look.margin
        x.append("""<w:tbl><w:tblPr><w:tblW w:w="${edges.last() - edges[0]}" w:type="dxa"/>""")
        when (rows[0].look.align) { 1 -> x.append("<w:jc w:val=\"center\"/>"); 2 -> x.append("<w:jc w:val=\"right\"/>") }
        x.append("""<w:tblInd w:w="${edges[0]}" w:type="dxa"/><w:tblLayout w:type="fixed"/><w:tblCellMar><w:left w:w="$margin" w:type="dxa"/><w:right w:w="$margin" w:type="dxa"/></w:tblCellMar></w:tblPr><w:tblGrid>""")
        for (i in 1 until edges.size) x.append("""<w:gridCol w:w="${edges[i] - edges[i - 1]}"/>""")
        x.append("</w:tblGrid>")
        for ((n, row) in rows.withIndex()) {
            val look = row.look
            val first = column(look.edges.first())
            val last = column(look.edges.last())
            x.append("<w:tr><w:trPr>")
            if (first > 0) x.append("""<w:gridBefore w:val="$first"/><w:wBefore w:w="${edges[first] - edges[0]}" w:type="dxa"/>""")
            if (last < edges.lastIndex) x.append("""<w:gridAfter w:val="${edges.lastIndex - last}"/><w:wAfter w:w="${edges.last() - edges[last]}" w:type="dxa"/>""")
            if (look.isWhole) x.append("<w:cantSplit/>")
            if (look.height != 0) x.append("""<w:trHeight w:val="${kotlin.math.abs(look.height)}" w:hRule="${if (look.height < 0) "exact" else "atLeast"}"/>""")
            if (look.isHead) x.append("<w:tblHeader/>")
            x.append("</w:trPr>")
            var i = 0
            while (i < look.cells.size) {
                var to = i
                while (to < look.cells.lastIndex && (look.cells[to + 1].isMerged || column(look.edges[to + 1]) == column(look.edges[i]))) to++
                // What is left over belongs to the last one.
                val inside = (i..if (to == look.cells.lastIndex) max(to, row.cells.lastIndex) else to).flatMap { row.cells.getOrNull(it).orEmpty() }
                cell(look, i, to, column(look.edges[i]), column(look.edges[to + 1]), edges, inside, n == 0, n == rows.lastIndex, depth)
                i = to + 1
            }
            x.append("</w:tr>")
        }
        x.append("</w:tbl>")
    }

    private fun cell(look: RowProperties, i: Int, last: Int, from: Int, to: Int, edges: List<Int>, inside: List<Paragraph>, isTop: Boolean, isBottom: Boolean, depth: Int) {
        val x = part.xml
        val c = look.cells[i]
        val right = max(to, from + 1).coerceAtMost(edges.lastIndex)
        x.append("""<w:tc><w:tcPr><w:tcW w:w="${edges[right] - edges[from]}" w:type="dxa"/>""")
        if (right - from > 1) x.append("""<w:gridSpan w:val="${right - from}"/>""")
        if (c.down != 0) x.append(if (c.down == 1) "<w:vMerge w:val=\"restart\"/>" else "<w:vMerge/>")
        x.append("<w:tcBorders>")
        for ((side, name) in listOf(0 to "top", 1 to "left", 2 to "bottom", 3 to "right")) {
            x.append(look.border(if (side == 3) last else i, last, side, isTop, isBottom)?.xml(name, cell = true) ?: """<w:$name w:val="nil"/>""")
        }
        x.append("</w:tcBorders>")
        if (c.shade.isNotEmpty()) x.append("""<w:shd w:val="clear" w:color="auto" w:fill="${c.shade}"/>""")
        when (c.turned) { 1, 5 -> x.append("<w:textDirection w:val=\"tbRl\"/>"); 3 -> x.append("<w:textDirection w:val=\"btLr\"/>") }
        when (c.align) { 1 -> x.append("<w:vAlign w:val=\"center\"/>"); 2 -> x.append("<w:vAlign w:val=\"bottom\"/>") }
        x.append("</w:tcPr>")
        blocks(inside, depth)
        if (inside.isEmpty() || inside.last().depth > depth) x.append("<w:p/>")
        x.append("</w:tc>")
    }

    /** Says that a row has [n] cells of one width. */
    private fun even(n: Int): Bytes {
        val bytes = java.nio.ByteBuffer.allocate(5 + 2 * (n + 1)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bytes.putShort(T_DEF_TABLE.toShort()).putShort((2 + 2 * (n + 1)).toShort()).put(n.toByte())
        for (i in 0..n) bytes.putShort((9000 * i / n).toShort())
        return Bytes(bytes.array())
    }

    private fun paragraph(p: Paragraph, end: String?) {
        val x = part.xml
        val start = x.length
        val mark = if (p.mark < text.size) doc.lettersAt(p.mark).first.xml(::font, ::style, { doc.styled(it, p.look.style, null) }) else ""
        x.append("<w:p>").append(p.look.xml(::style, uses, mark + end.orEmpty()))
        runs(p.from, p.mark, p.look.style)
        closeLink()
        x.append("</w:p>")
        part.last = null
        if (nesting == 0) {
            x.insert(start, above).append(below)
            above.setLength(0)
            below.setLength(0)
        }
    }

    // ---- Letters ------------------------------------------------------------------------------

    private fun closeLink() {
        if (openLink != null) part.xml.append("</w:hyperlink>")
        openLink = null
    }

    private fun run(look: String, inside: String) {
        val link = fields.firstNotNullOfOrNull { it.link }
        if (link != openLink) {
            closeLink()
            if (link != null) part.xml.append("""<w:hyperlink r:id="$link">""")
            openLink = link
        }
        // Word cuts a text wherever it was changed once. Pieces that look the same become one again.
        if (part.last == look to part.xml.length && inside.startsWith(TEXT)) {
            part.xml.setLength(part.xml.length - "</w:t></w:r>".length)
            part.xml.append(inside, TEXT.length, inside.length)
        } else part.xml.append("<w:r>").append(look).append(inside)
        part.xml.append("</w:r>")
        part.last = if (inside.endsWith("</w:t>") && inside.lastIndexOf("<w:t") == inside.lastIndexOf(TEXT)) look to part.xml.length else null
    }

    private fun runs(from: Int, to: Int, style: Int?) {
        var at = from
        while (at < to) {
            val (look, next) = doc.lettersAt(at)
            val end = min(next, to)
            // Word shows the lines of a table of contents without the look of links.
            val inContents = fields.any { it.isContents }
            val xml = look.xml(::font, { n -> style(n).takeUnless { inContents && doc.styles[n]?.name.equals("Hyperlink", ignoreCase = true) } }, { doc.styled(it, style, look.style) })
            val signs = look.letterFont?.let(doc.fonts::getOrNull)?.takeIf(OldSigns::isSigns)
            val inside = StringBuilder()
            val letters = StringBuilder()
            fun settle() {
                if (letters.isNotEmpty()) inside.append(TEXT).append(escape(letters.toString())).append("</w:t>")
                letters.clear()
            }
            fun flush() {
                settle()
                if (inside.isNotEmpty()) run(xml, inside.toString())
                inside.clear()
            }
            for (i in at until end) {
                val c = text[i]
                if (c in FIELD_BEGIN..FIELD_END) {
                    flush()
                    field(c, look, xml)
                    continue
                }
                val field = fields.lastOrNull()
                if (field != null && !field.hasResult) {
                    if (look.isData) field.data = look.place else field.code.append(c)
                    continue
                }
                if (look.isDeleted || fields.any { !it.hasResult || it.isDone }) continue
                val symbol = look.symbol
                if (symbol != null && (look.special || c == '(')) {
                    sign(doc.fonts.getOrNull(symbol.first) ?: "Symbol", symbol.second).let { (plain, xml) -> if (plain != null) letters.append(plain) else { settle(); inside.append(xml) } }
                } else if (look.special && c.code < 32 && c.code !in NORMAL) {
                    flush()
                    when (c.code) {
                        1 -> if (!look.isData) look.place?.let { if (look.isObject) objectPicture(it, xml) else picture(it, xml) }
                        8 -> drawing(i)
                        2 -> note(i, xml)
                    }
                } else when (c.code) {
                    9 -> { settle(); inside.append("<w:tab/>") }
                    11 -> { settle(); inside.append("<w:br/>") }
                    12 -> { settle(); inside.append("<w:br w:type=\"page\"/>") }
                    14 -> { settle(); inside.append("<w:br w:type=\"column\"/>") }
                    30 -> { settle(); inside.append("<w:noBreakHyphen/>") }
                    31 -> { settle(); inside.append("<w:softHyphen/>") }
                    else -> letters.append(signs?.let { OldSigns.meaning(it, c.code) } ?: c)
                }
            }
            flush()
            at = end
        }
    }

    /** A sign of an old font as a letter, or as it is when nobody knows what it means. */
    private fun sign(font: String, code: Int): Pair<String?, String> =
        OldSigns.meaning(font, code) to """<w:sym w:font="${escape(font)}" w:char="%04X"/>""".format((if (code < 256) 0xF000 or code else code) and 0xFFFF)

    private fun note(at: Int, look: String) {
        val which = notes.indexOfFirst { at in it }
        when {
            at in doc.part(0) && which >= 0 -> run(look, """<w:${NOTES[which]}Reference w:id="${notes[which].getValue(at) + 2}"/>""")
            at in doc.part(1) -> run(look, "<w:footnoteRef/>")
            at in doc.part(5) -> run(look, "<w:endnoteRef/>")
        }
    }

    // ---- Fields -------------------------------------------------------------------------------

    private fun field(c: Char, look: RunProperties, xml: String) {
        if (c == FIELD_BEGIN) {
            fields += Field()
            return
        }
        val field = fields.lastOrNull() ?: return
        if (c == FIELD_RESULT) {
            if (field.hasResult) return
            if (look.isObject) field.embedded = look.place
            // Of a field in the code of another one nothing is seen.
            if (fields.none { it !== field && (!it.hasResult || it.isDone) }) begin(field, xml, look.height)
            field.hasResult = true
            return
        }
        if (!field.hasResult && fields.none { it !== field && (!it.hasResult || it.isDone) }) {
            begin(field, xml, look.height)
            if (!field.isDone) alone(field, xml)
        }
        fields.removeAt(fields.lastIndex)
        // The code of a field may be made by another one.
        if (openLink != null && fields.none { it.link != null }) closeLink()
    }

    private fun words(code: String) = WORDS.findAll(code).map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }.toList()

    private fun begin(field: Field, look: String, size: Int?) {
        val words = words(field.code.toString())
        when (val name = words.firstOrNull()?.uppercase()) {
            "PAGE", "NUMPAGES", "SECTIONPAGES" -> {
                for (inside in listOf("""<w:fldChar w:fldCharType="begin"/>""", """<w:instrText xml:space="preserve"> $name </w:instrText>""", """<w:fldChar w:fldCharType="separate"/>""", "<w:t>1</w:t>", """<w:fldChar w:fldCharType="end"/>""")) run(look, inside)
                field.isDone = true
            }
            "HYPERLINK" -> field.link = words.drop(1).firstOrNull()?.takeIf { !it.startsWith("\\") }?.let(::link)
            "EMBED" -> if (words.getOrNull(1)?.startsWith("Equation", ignoreCase = true) == true) {
                val equation = field.embedded?.let { doc.embedded(it, "Equation Native") }?.let(OldEquation::read)
                if (equation != null) {
                    closeLink()
                    part.xml.append("<m:oMath>").append(equation.omml(size?.let { """<w:sz w:val="$it"/><w:szCs w:val="$it"/>""" }.orEmpty())).append("</m:oMath>")
                    field.isDone = true
                }
            }
        }
    }

    /** A field without a result, which Word works out whenever it is shown. */
    private fun alone(field: Field, look: String) {
        val words = words(field.code.toString())
        when (words.firstOrNull()?.uppercase()) {
            "FORMCHECKBOX" -> run(look, "<w:t>${if (isChecked(field.data)) "☒" else "☐"}</w:t>")
            "SYMBOL" -> {
                val code = words.getOrNull(1)?.let { if (it.startsWith("0x", ignoreCase = true)) it.drop(2).toIntOrNull(16) else it.toIntOrNull() } ?: return
                val font = words.indexOfFirst { it.equals("\\f", ignoreCase = true) }.takeIf { it > 0 }?.let { words.getOrNull(it + 1) } ?: "Symbol"
                sign(font, code).let { (plain, xml) -> run(look, if (plain != null) "<w:t>${escape(plain)}</w:t>" else xml) }
            }
            "MACROBUTTON", "GOTOBUTTON" -> run(look, "<w:t>${escape(field.code.toString().trim().split(Regex("\\s+"), 3).getOrElse(2) { "" })}</w:t>")
            // A formula from before there were better ones. What was written is better than nothing.
            "EQ" -> run(look, "<w:t xml:space=\"preserve\">${escape(field.code.toString().trim().drop(2).trim())}</w:t>")
        }
    }

    private fun isChecked(place: Int?): Boolean = runCatching {
        val all = doc.data.from(place ?: return false)
        val form = all.from(all.u16(4))
        val state = form.u8(4) shr 2 and 31
        // 25 stands for the value it has at first, which is behind its name.
        if (state != 25) state == 1 else form.u16(10 + (form.u16(10) + 1) * 2 + 2) == 1
    }.getOrDefault(false)

    private fun link(address: String): String? {
        if (SCHEMES.none { address.startsWith(it, ignoreCase = true) }) return null
        val valid = NOT_IN_LINKS.replace(address.trim()) { m -> m.value.toByteArray().joinToString("") { "%%%02X".format(it.toInt() and 0xFF) } }
        if (runCatching { URI(valid) }.isFailure) return null
        val id = "l${++part.count}"
        part.links.append("""<Relationship Id="$id" Type="$OFFICE/relationships/hyperlink" Target="${escape(valid)}" TargetMode="External"/>""")
        return id
    }

    // ---- Pictures and shapes --------------------------------------------------------------------

    private fun stored(picture: OldPicture): String {
        var n = pictures.indexOfFirst { it === picture }
        if (n < 0) { n = pictures.size; pictures += picture }
        val id = "p${++part.count}"
        part.links.append("""<Relationship Id="$id" Type="$OFFICE/relationships/image" Target="media/image${n + 1}.${picture.type}"/>""")
        return id
    }

    private val pictureOf = HashMap<Int, OldPicture?>()

    private fun picture(place: Int, look: String) {
        val head = runCatching { doc.data.from(place).let { it.part(0, it.i32(0)) } }.getOrNull() ?: return
        if (head.size < 68) return
        val (kind, from) = head.u16(6) to head.u16(4)
        val (picture, shape) = runCatching { Drawings.inLine(head.from(if (kind == 0x66) from + 1 + head.u8(from) else from)) }.getOrNull() ?: return
        if (picture == null) return
        fun scaled(size: Int, scale: Int) = size.toLong() * (if (scale == 0) 1000 else scale) / 1000 * EMU
        val cut = List(4) { (shape?.value(256 + it) ?: 0) / 65536.0 }
        val width = (scaled(head.u16(28), head.u16(32)) * (1 - cut[2] - cut[3])).toLong().coerceIn(EMU, MOST)
        val height = (scaled(head.u16(30), head.u16(34)) * (1 - cut[0] - cut[1])).toLong().coerceIn(EMU, MOST)
        inline(picture, shape, width, height, look)
    }

    /** What an object of another program looks like, when the text itself does not have it. */
    private fun objectPicture(number: Int, look: String) {
        val stored = doc.embedded(number, "\u0003META") ?: return
        val size = doc.embedded(number, "\u0003PIC") ?: return
        if (stored.size < 26 || size.size < 52) return
        // Twentieths of a point and thousandths.
        fun side(at: Int) = (size.i32(at) * 635L * (size.i32(at + 24).takeIf { it in 1..100_000 } ?: 1000) / 1000).coerceIn(EMU, MOST)
        val width = side(20)
        val height = side(24)
        val picture = OldPicture(Drawings.placeable(stored.from(8).copy(), (width / EMU).toInt(), (height / EMU).toInt()), "wmf")
        inline(picture, null, width, height, look)
    }

    private fun inline(picture: OldPicture, shape: Shape?, width: Long, height: Long, look: String) {
        val n = ++drawings
        run(look, """<w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent cx="$width" cy="$height"/><wp:docPr id="$n" name="Picture $n"/><wp:cNvGraphicFramePr/>${graphic(picture, shape, width, height, n)}</wp:inline></w:drawing>""")
    }

    private fun graphic(picture: OldPicture, shape: Shape?, width: Long, height: Long, n: Int): String {
        val cut = listOf(258 to "l", 256 to "t", 259 to "r", 257 to "b").mapNotNull { (id, side) -> shape?.value(id)?.takeIf { it != 0 }?.let { """ $side="${it * 100000L / 65536}"""" } }.joinToString("")
        val line = if (shape != null && shape.flag(0x1FF, 3) == true) line(shape) else ""
        return """<a:graphic xmlns:a="$DRAWING/main"><a:graphicData uri="$DRAWING/picture"><pic:pic xmlns:pic="$DRAWING/picture"><pic:nvPicPr><pic:cNvPr id="$n" name="Picture $n"/><pic:cNvPicPr/></pic:nvPicPr>""" +
            """<pic:blipFill><a:blip r:embed="${stored(picture)}"/>${if (cut.isEmpty()) "" else "<a:srcRect$cut/>"}<a:stretch><a:fillRect/></a:stretch></pic:blipFill>""" +
            """<pic:spPr>${place(shape, width, height)}<a:prstGeom prst="rect"><a:avLst/></a:prstGeom>$line</pic:spPr></pic:pic></a:graphicData></a:graphic>"""
    }

    private fun place(shape: Shape?, width: Long, height: Long): String {
        val turn = shape?.value(4)?.let { (it / 65536 % 360 + 360) % 360 * 60000 } ?: 0
        return "<a:xfrm${if (turn != 0) " rot=\"$turn\"" else ""}${if (shape?.turnedOver == true) " flipH=\"1\"" else ""}${if (shape?.upsideDown == true) " flipV=\"1\"" else ""}><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$width\" cy=\"$height\"/></a:xfrm>"
    }

    private fun line(shape: Shape) = """<a:ln w="${(shape.value(0x1CB) ?: 9525).coerceIn(0, 1_000_000)}"><a:solidFill><a:srgbClr val="${shape.colour(0x1C0) ?: "000000"}"/></a:solidFill>${
        listOf(0x1D0 to "headEnd", 0x1D1 to "tailEnd").joinToString("") { (id, name) -> if ((shape.value(id) ?: 0) != 0) "<a:$name type=\"triangle\"/>" else "" }
    }</a:ln>"""

    /** What stands beside the text and is fixed at the letter at [at]. */
    private fun drawing(at: Int) {
        if (nesting > 2) return
        val part = doc.part(if (area == 0) 0 else 2)
        val info = anchors[area].value[at - part.first] ?: return
        val group = shapes[area].value[info.i32(0)] ?: return
        // Such a field says that the drawing stands in the line like a letter.
        val inLine = fields.lastOrNull()?.code?.trim()?.startsWith("SHAPE") == true && group.shapes.size == 1
        val box = IntArray(4) { info.i32(4 + 4 * it) }
        val from = group.area
        for (shape in group.shapes) {
            // Shapes in a group have places of their own in it.
            val place = shape.area?.takeIf { from != null }?.let { a ->
                IntArray(4) { k ->
                    val (low, high) = if (k % 2 == 0) 0 to 2 else 1 to 3
                    box[low] + ((a[k] - from!![low]).toLong() * (box[high] - box[low]) / (from[high] - from[low]).coerceAtLeast(1)).toInt()
                }
            } ?: box
            anchored(shape, place, info.u16(20), inGroup = from != null, inLine)
        }
    }

    private fun anchored(shape: Shape, place: IntArray, flags: Int, inGroup: Boolean, inLine: Boolean) {
        val n = ++drawings
        val width = ((place[2] - place[0]) * EMU).coerceIn(0, MOST)
        val height = ((place[3] - place[1]) * EMU).coerceIn(0, MOST)
        val number = shape.value(0x104)
        val picture = number?.let { pictureOf.remembered(it) { stored.getOrNull(it - 1)?.invoke() } }
        val inside = when {
            picture != null -> graphic(picture, shape, width, height, n)
            else -> drawn(shape, width, height) ?: return
        }
        if (inLine) {
            run("", """<w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent cx="$width" cy="$height"/><wp:docPr id="$n" name="Shape $n"/><wp:cNvGraphicFramePr/>$inside</wp:inline></w:drawing>""")
            return
        }
        // Such a picture has the width of the page for itself, as if it stood in a line of its own.
        val from = shape.value(0x392) ?: (flags shr 3 and 3)
        if (flags shr 5 and 15 == 1 && !inGroup && area == 0 && nesting == 0 && from >= 2 && (shape.value(0x391) ?: 0) == 0 && place[1] > -NEAR_LINE) {
            val side = when (shape.value(0x38F) ?: 0) { 2 -> "<w:jc w:val=\"center\"/>"; 3 -> "<w:jc w:val=\"right\"/>"; 1 -> ""; else -> if ((shape.value(0x390) ?: (flags shr 1 and 3)) == 1) "" else """<w:ind w:left="${place[0].coerceIn(0, 12000)}"/>""" }
            (if (place[1] < NEAR_LINE) above else below).append("""<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/>$side</w:pPr><w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent cx="$width" cy="$height"/><wp:docPr id="$n" name="Shape $n"/><wp:cNvGraphicFramePr/>$inside</wp:inline></w:drawing></w:r></w:p>""")
            return
        }
        val behind = flags shr 14 and 1 != 0 || shape.flag(0x3BF, 5) == true
        fun position(tag: String, how: Int?, from: Int?, plain: Int, offset: Int): String {
            val base = listOf("margin", "page", if (tag == "positionH") "column" else "paragraph").getOrElse(from ?: plain) { if (tag == "positionH") "column" else "line" }
            val align = if (inGroup) null else (if (tag == "positionH") listOf(null, "left", "center", "right") else listOf(null, "top", "center", "bottom")).getOrNull(how ?: 0)
            return """<wp:$tag relativeFrom="$base">${if (align != null) "<wp:align>$align</wp:align>" else "<wp:posOffset>${offset * EMU}</wp:posOffset>"}</wp:$tag>"""
        }
        val wrap = when (flags shr 5 and 15) { 1 -> "<wp:wrapTopAndBottom/>"; 3 -> "<wp:wrapNone/>"; else -> if (inGroup || behind) "<wp:wrapNone/>" else """<wp:wrapSquare wrapText="bothSides"/>""" }
        run("", """<w:drawing><wp:anchor distT="0" distB="0" distL="114300" distR="114300" simplePos="0" relativeHeight="$n" behindDoc="${if (behind) 1 else 0}" locked="0" layoutInCell="1" allowOverlap="1"><wp:simplePos x="0" y="0"/>""" +
            position("positionH", shape.value(0x38F), shape.value(0x390), flags shr 1 and 3, place[0]) + position("positionV", shape.value(0x391), shape.value(0x392), flags shr 3 and 3, place[1]) +
            """<wp:extent cx="$width" cy="$height"/><wp:effectExtent l="0" t="0" r="0" b="0"/>$wrap<wp:docPr id="$n" name="Shape $n"/><wp:cNvGraphicFramePr/>$inside</wp:anchor></w:drawing>""")
    }

    /** A text box or simple lines. Null for what cannot be drawn. */
    private fun drawn(shape: Shape, width: Long, height: Long): String? {
        val range = boxes[area].value[shape.number]
        val word = shape.text(Drawings.TEXT)
        val form = FORMS[shape.kind] ?: if (range != null || word != null) "rect" else return null
        val isLine = form in LINES
        val hasLine = word == null && (shape.flag(0x1FF, 3) ?: true)
        val fill = if (isLine || word != null || shape.flag(0x1BF, 4) == false) null else shape.colour(0x181) ?: "FFFFFF"
        val text = when {
            range != null -> {
                // The text goes into the shape, so it is written on its own first.
                val outer = part.xml.length
                nesting++
                story(range, guarded = true)
                nesting--
                part.xml.substring(outer).also { part.xml.setLength(outer) }
            }
            // It is as large as its shape; the letters of most fonts are about half as wide as high.
            word != null -> {
                val size = min(height / 12700.0 * 0.8, width / 12700.0 / max(1, word.length) * 1.7).toInt().coerceIn(4, 400) * 2
                // Such words mostly stand behind the text and let the paper through. It is white here.
                val share = (shape.value(0x182) ?: 0x10000).coerceIn(0, 0x10000)
                val colour = (shape.colour(0x181) ?: "000000").chunked(2).joinToString("") { "%02X".format(255 - (255 - it.toInt(16)) * share / 0x10000) }
                """<w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:rPr><w:color w:val="$colour"/><w:sz w:val="$size"/><w:szCs w:val="$size"/></w:rPr><w:t xml:space="preserve">${escape(word)}</w:t></w:r></w:p>"""
            }
            else -> null
        }
        fun space(id: Int, usual: Int) = (shape.value(id) ?: usual).coerceIn(0, 2_000_000)
        return """<a:graphic xmlns:a="$DRAWING/main"><a:graphicData uri="$SHAPES"><wps:wsp>${if (text != null) "<wps:cNvSpPr txBox=\"1\"/>" else "<wps:cNvSpPr/>"}<wps:spPr>${place(shape, width, height)}<a:prstGeom prst="$form"><a:avLst/></a:prstGeom>""" +
            (if (fill != null) """<a:solidFill><a:srgbClr val="$fill"/></a:solidFill>""" else "<a:noFill/>") + (if (hasLine) line(shape) else "<a:ln><a:noFill/></a:ln>") + "</wps:spPr>" +
            (if (text != null) "<wps:txbx><w:txbxContent>$text</w:txbxContent></wps:txbx>" else "") +
            """<wps:bodyPr lIns="${space(0x81, 91440)}" tIns="${space(0x82, 45720)}" rIns="${space(0x83, 91440)}" bIns="${space(0x84, 45720)}"${if (word != null) " anchor=\"ctr\"" else ""}/></wps:wsp></a:graphicData></a:graphic>"""
    }

    // ---- Lists --------------------------------------------------------------------------------

    private fun numbering(): String {
        val lists = StringBuilder()
        val used = StringBuilder()
        runCatching {
            val heads = doc.lists() ?: return@runCatching
            val levels = doc.levels() ?: return@runCatching
            var at = 0
            val numbers = HashMap<Int, Int>()
            for (n in 0 until heads.u16(0)) {
                val head = heads.part(2 + 28 * n, 28)
                val inside = StringBuilder()
                for (level in 0 until if (head.u8(26) and 1 != 0) 1 else 9) at += level(levels.from(at), level, head.u16(8 + 2 * level), inside)
                numbers[head.i32(0)] = n
                lists.append("""<w:abstractNum w:abstractNumId="$n"><w:multiLevelType w:val="${if (head.u8(26) and 1 != 0) "singleLevel" else "hybridMultilevel"}"/>$inside</w:abstractNum>""")
            }
            val all = doc.usedLists() ?: return@runCatching
            var more = 4 + 16 * uses
            for (n in 0 until uses) {
                val one = all.part(4 + 16 * n, 16)
                val inside = StringBuilder()
                if (more + 4 <= all.size) {
                    more += 4
                    repeat(one.u8(12)) {
                        val flags = all.i32(more + 4)
                        val level = flags and 15
                        val change = StringBuilder()
                        val start = all.i32(more)
                        more += 8
                        if (flags and 0x20 != 0) more += level(all.from(more), level, 0xFFF, change)
                        else if (flags and 0x10 != 0) change.append("""<w:startOverride w:val="$start"/>""")
                        if (change.isNotEmpty()) inside.append("""<w:lvlOverride w:ilvl="$level">$change</w:lvlOverride>""")
                    }
                }
                used.append("""<w:num w:numId="${n + 1}"><w:abstractNumId w:val="${numbers[one.i32(0)] ?: continue}"/>$inside</w:num>""")
            }
        }
        return "<w:numbering $NAMES>$lists$used</w:numbering>"
    }

    /** Writes one level of a list and tells how many bytes it had. */
    private fun level(v: Bytes, level: Int, style: Int, to: StringBuilder): Int {
        val paragraph = ParagraphProperties()
        val run = RunProperties()
        val sizeOfRun = v.u8(24)
        val sizeOfParagraph = v.u8(25)
        paragraph.apply(v.part(28, sizeOfParagraph)) { null }
        run.apply(v.part(28 + sizeOfParagraph, sizeOfRun))
        val at = 28 + sizeOfParagraph + sizeOfRun
        val letters = v.u16(at)
        val label = v.utf16(at + 2, letters).map { if (it.code < 9) "%${it.code + 1}" else it.toString() }.joinToString("")
        val flags = v.u8(5)
        to.append("""<w:lvl w:ilvl="$level"><w:start w:val="${v.i32(0).coerceIn(0, 32767)}"/><w:numFmt w:val="${NUMBERS[v.u8(4)] ?: "decimal"}"/>""")
        if (flags and 8 != 0) to.append("""<w:lvlRestart w:val="${v.u8(26).coerceAtMost(9)}"/>""")
        if (style != 0xFFF) style(style)?.let { to.append("""<w:pStyle w:val="$it"/>""") }
        if (flags and 4 != 0) to.append("<w:isLgl/>")
        when (v.u8(15)) { 1 -> to.append("<w:suff w:val=\"space\"/>"); 2 -> to.append("<w:suff w:val=\"nothing\"/>") }
        to.append("""<w:lvlText w:val="${escape(label)}"/><w:lvlJc w:val="${listOf("left", "center", "right").getOrElse(flags and 3) { "left" }}"/>""")
        to.append(paragraph.xml({ null }, uses, inStyle = true)).append(run.xml(::font, { null }, { false })).append("</w:lvl>")
        return at + 2 + letters * 2
    }

    // ---- Styles and settings ------------------------------------------------------------------

    private fun styles() = buildString {
        val (ascii, east, other) = doc.standardFonts.map { font(it) ?: "Times New Roman" }
        append("""<w:styles $NAMES><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="$ascii" w:hAnsi="$other" w:eastAsia="$east" w:cs="$ascii"/><w:sz w:val="20"/><w:szCs w:val="20"/></w:rPr></w:rPrDefault><w:pPrDefault/></w:docDefaults>""")
        val names = HashSet<String>()
        for (s in doc.styles) {
            val id = s?.let { ids[it.number] } ?: continue
            val isParagraph = s.kind == OldDocument.PARAGRAPH
            var name = s.name
            while (!names.add(name.lowercase())) name += " 2"
            append("""<w:style w:type="${if (isParagraph) "paragraph" else "character"}"${if (s.number == 0 || s.name == PLAIN) " w:default=\"1\"" else ""} w:styleId="$id"><w:name w:val="${escape(name)}"/>""")
            // Styles that are based on each other in a circle would never end.
            if (leads(s)) doc.styles.getOrNull(s.basedOn)?.takeIf { it.kind == s.kind }?.let { append("""<w:basedOn w:val="${ids[it.number]}"/>""") }
            if (isParagraph) style(s.next)?.takeIf { doc.styles[s.next]?.kind == s.kind }?.let { append("""<w:next w:val="$it"/>""") }
            append("<w:qFormat/>")
            if (isParagraph) append(s.paragraph.xml(::style, uses, inStyle = true))
            append(s.run.xml(::font, { null }, { doc.styled(it, s.basedOn, null) })).append("</w:style>")
        }
        if (names.add("normal")) append("""<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style>""")
        append("""<w:style w:type="table" w:default="1" w:styleId="TableNormal"><w:name w:val="Normal Table"/><w:tblPr><w:tblInd w:w="0" w:type="dxa"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr></w:style></w:styles>""")
    }

    private fun leads(s: OldDocument.Style): Boolean {
        var n = s.basedOn
        repeat(doc.styles.size) { n = doc.styles.getOrNull(n)?.basedOn ?: return true }
        return false
    }

    private fun settings(footnotes: Boolean, endnotes: Boolean) = buildString {
        append("<w:settings $NAMES><w:zoom w:percent=\"100\"/><w:defaultTabStop w:val=\"${doc.tabWidth}\"/>")
        if (doc.twoSided) append("<w:evenAndOddHeaders/>")
        append("<w:characterSpacingControl w:val=\"doNotCompress\"/>")
        for ((name, has) in listOf("footnote" to footnotes, "endnote" to endnotes)) if (has) append("""<w:${name}Pr><w:$name w:id="0"/><w:$name w:id="1"/></w:${name}Pr>""")
        append("""<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat></w:settings>""")
    }

    private fun types(headers: List<Part>, extra: List<Part>) = buildString {
        append("""<Types xmlns="$PACKAGE/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>""")
        pictures.map { it.type }.distinct().forEach { append("""<Default Extension="$it" ContentType="image/${if (it == "emf" || it == "wmf") "x-$it" else it}"/>""") }
        append("""<Override PartName="/word/document.xml" ContentType="$TYPE.document.main+xml"/>""")
        for (name in listOf("styles", "settings", "numbering") + (headers + extra).map { it.name }) append("""<Override PartName="/word/$name.xml" ContentType="$TYPE.${name.trimEnd { it.isDigit() }}+xml"/>""")
        append("</Types>")
    }

    private companion object {
        const val TEXT = "<w:t xml:space=\"preserve\">"
        const val CELL = '\u0007'
        const val PAGE = '\u000C'
        const val FIELD_BEGIN = '\u0013'
        const val FIELD_RESULT = '\u0014'
        const val FIELD_END = '\u0015'
        const val PLAIN = "Default Paragraph Font"
        /** Letters below the space that mean the same wherever they stand. */
        val NORMAL = setOf(9, 11, 12, 14, 30, 31)
        val NOTES = listOf("footnote", "endnote")
        val WORDS = Regex(""""([^"]*)"|(\S+)""")
        val SCHEMES = listOf("http://", "https://", "mailto:")
        val NOT_IN_LINKS = Regex("""[\s"<>\\^`{|}\p{Cntrl}]|%(?![0-9A-Fa-f]{2})""")

        /** An English metric unit is a twentieth of a point divided by this. */
        const val EMU = 635L
        const val MOST = 20_000_000L
        /** Edges of cells that are as near as this, in twentieths of a point, are one. */
        /** As far as this from the top of its paragraph a picture still stands above its text. */
        const val NEAR_LINE = 600
        const val NEAR = 20

        val FORMS = mapOf(
            1 to "rect", 2 to "roundRect", 3 to "ellipse", 4 to "diamond", 5 to "triangle", 6 to "rtTriangle", 7 to "parallelogram", 8 to "trapezoid", 9 to "hexagon", 10 to "octagon",
            11 to "plus", 12 to "star5", 13 to "rightArrow", 20 to "line", 32 to "straightConnector1", 66 to "leftArrow", 67 to "downArrow", 68 to "upArrow", 69 to "leftRightArrow",
            70 to "upDownArrow", 87 to "leftBrace", 88 to "rightBrace", 85 to "leftBracket", 86 to "rightBracket", 109 to "flowChartProcess", 110 to "flowChartDecision", 202 to "rect",
        )
        val LINES = setOf("line", "straightConnector1", "leftBrace", "rightBrace", "leftBracket", "rightBracket")

        const val HEAD = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" + "\n"
        const val PACKAGE = "http://schemas.openxmlformats.org/package/2006"
        const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006"
        const val DRAWING = "http://schemas.openxmlformats.org/drawingml/2006"
        const val SHAPES = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
        const val TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml"
        const val NAMES = """xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="$OFFICE/relationships" xmlns:wp="$DRAWING/wordprocessingDrawing" xmlns:m="$OFFICE/math" xmlns:wps="$SHAPES""""
    }
}
