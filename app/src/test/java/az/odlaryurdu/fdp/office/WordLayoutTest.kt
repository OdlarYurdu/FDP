package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.table.SvgPen
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WordLayoutTest {
    @get:Rule val folder = TemporaryFolder()

    /** Every letter is half as wide as it is high, so that a test can count them. */
    private fun pen(to: StringBuilder = StringBuilder()) = SvgPen(to, "a", HashSet(), { t, l -> t.length * (l.size * Pen.PX * 0.5f + l.gap) })

    private fun docx(body: String, vararg more: Pair<String, String>): File {
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val names = """xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="$rel""""
        val links = more.mapIndexed { i, (n, _) -> """<Relationship Id="r$i" Type="$rel/${n.trimEnd('1', '2')}" Target="$n.xml"/>""" }.joinToString("")
        return folder.newFile().also { f ->
            ZipOutputStream(f.outputStream()).use { zip ->
                fun add(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.encodeToByteArray()); zip.closeEntry() }
                add("_rels/.rels", """<Relationships><Relationship Id="a" Type="$rel/officeDocument" Target="word/document.xml"/></Relationships>""")
                add("word/_rels/document.xml.rels", """<Relationships>$links<Relationship Id="web" Type="$rel/hyperlink" Target="https://example.org/a" TargetMode="External"/></Relationships>""")
                add("word/document.xml", "<w:document $names><w:body>$body</w:body></w:document>")
                for ((n, x) in more) add("word/$n.xml", x.replaceFirst(">", " $names>"))
            }
        }
    }

    /** 400 × 400 pixels for text on a paper of 600 × 600, with letters of 8 × 16. */
    private fun paper(more: String = "") = """<w:sectPr>$more<w:pgSz w:w="9000" w:h="9000"/><w:pgMar w:top="1500" w:right="1500" w:bottom="1500" w:left="1500" w:header="300" w:footer="300" w:gutter="0"/></w:sectPr>"""
    private fun p(text: String, pr: String = "", rp: String = "") = """<w:p><w:pPr>$pr</w:pPr><w:r><w:rPr><w:sz w:val="24"/>$rp</w:rPr><w:t xml:space="preserve">$text</w:t></w:r></w:p>"""

    /** What is written on each page, as text with its place. */
    private fun pages(file: File): List<List<Triple<String, Float, Float>>> = WordLayout(file, pen()).leaves.map { l ->
        val out = StringBuilder().also { l.draw(pen(it)) }
        Regex("""<text x="([-\d.]+)" y="([-\d.]+)"[^>]*>([^<]*)<""").findAll(out).map { m -> Triple(m.groupValues[3], m.groupValues[1].toFloat(), m.groupValues[2].toFloat()) }.toList()
    }
    private fun text(page: List<Triple<String, Float, Float>>) = page.groupBy { it.third }.toSortedMap().values.map { l -> l.sortedBy { it.second }.joinToString("") { it.first }.trim() }

    @Test fun breaksLinesAndPages() {
        val words = p(List(100) { "word" }.joinToString(" ")) + paper()
        val page = pages(docx(words)).single()
        // Ten times five letters are wide enough for a line of fifty.
        assertEquals(List(10) { List(10) { "word" }.joinToString(" ") }, text(page))
        assertEquals(100f, page.minOf { it.second }, 0.1f)
        val many = pages(docx(List(60) { p("Line $it") }.joinToString("") + paper()))
        assertEquals((0 until 60).map { "Line $it" }, many.flatMap(::text))
        assertTrue(many.size in 3..4 && many.all { l -> l.all { it.third in 100f..500f } })
        // A heading goes with what follows it, and an empty line at the end needs no page.
        val full = text(many[0]).size
        val head = pages(docx(List(full - 1) { p("Line $it") }.joinToString("") + p("Head", "<w:keepNext/>") + p("Text") + paper()))
        assertEquals(listOf("Head", "Text"), text(head[1]))
        assertEquals(1, pages(docx(List(full) { p("Line $it") }.joinToString("") + "<w:p/>" + paper())).size)
        assertEquals(listOf(listOf("One"), listOf("Two")), pages(docx(p("One") + """<w:p><w:r><w:br w:type="page"/></w:r></w:p>""" + p("Two") + paper())).map(::text))
    }

    @Test fun placesLines() {
        fun at(pr: String) = pages(docx(p("abcd", pr) + paper())).single().single().second
        assertEquals(500f - 32, at("""<w:jc w:val="right"/>"""), 0.1f)
        assertEquals(300f - 16, at("""<w:jc w:val="center"/>"""), 0.1f)
        assertEquals(148f, at("""<w:ind w:left="720"/>"""), 0.1f)
        assertEquals(124f, at("""<w:ind w:left="720" w:hanging="360"/>"""), 0.1f)
        // Of two spaces between paragraphs the larger one counts, and none between those of one kind that want it so.
        fun step(one: String, two: String) = pages(docx(p("a", one) + p("b", two) + paper())).single().let { it[1].third - it[0].third }
        val line = step("", "")
        assertEquals(line + 16, step("""<w:spacing w:after="240"/>""", """<w:spacing w:before="120"/>"""), 0.1f)
        assertEquals(line, step("""<w:contextualSpacing/><w:spacing w:after="240"/>""", """<w:contextualSpacing/><w:spacing w:before="120"/>"""), 0.1f)
        val tab = pages(docx("""<w:p><w:pPr><w:tabs><w:tab w:val="right" w:leader="dot" w:pos="6000"/></w:tabs></w:pPr><w:r><w:rPr><w:sz w:val="24"/></w:rPr><w:t>One</w:t><w:tab/><w:t>12</w:t></w:r></w:p>""" + paper())).single()
        assertEquals(500f - 16, tab.first { it.first == "12" }.second, 0.1f)
        assertTrue(tab.any { "..." in it.first })
    }

    @Test fun countsLists() {
        fun level(i: Int, kind: String, text: String) = """<w:lvl w:ilvl="$i"><w:start w:val="1"/><w:numFmt w:val="$kind"/><w:lvlText w:val="$text"/><w:pPr><w:ind w:left="${720 * (i + 1)}" w:hanging="360"/></w:pPr></w:lvl>"""
        val numbering = """<w:numbering><w:abstractNum w:abstractNumId="0">${level(0, "decimal", "%1.")}${level(1, "lowerLetter", "%1.%2)")}</w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num></w:numbering>"""
        fun item(i: Int, t: String) = p(t, """<w:numPr><w:ilvl w:val="$i"/><w:numId w:val="1"/></w:numPr>""")
        val page = pages(docx(item(0, "One") + item(1, "Two") + item(1, "Three") + item(0, "Four") + item(1, "Five") + paper(), "numbering" to numbering)).single()
        assertEquals(listOf("1.One", "1.a)Two", "1.b)Three", "2.Four", "2.a)Five"), text(page))
        assertEquals(148f, page.first { it.first == "One" }.second, 0.1f)
    }

    @Test fun laysTablesOut() {
        fun cell(text: String, pr: String = "") = """<w:tc><w:tcPr>$pr</w:tcPr>${p(text)}</w:tc>"""
        val head = """<w:tr><w:trPr><w:tblHeader/></w:trPr>${cell("Head")}${cell("No")}</w:tr>"""
        val rows = List(40) { "<w:tr>${cell("Row $it")}${cell("$it")}</w:tr>" }.joinToString("")
        fun table(rows: String) = """<w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="3000"/><w:gridCol w:w="1500"/></w:tblGrid>$rows</w:tbl>"""
        val all = pages(docx(table(head + rows) + "<w:p/>" + paper()))
        assertTrue(all.size > 1 && all.all { text(it).first() == "HeadNo" })
        assertEquals((0 until 40).map { "Row $it$it" }, all.flatMap { text(it).drop(1) })
        assertEquals(200f, all[0].first { it.first == "No" }.second - all[0].first { it.first == "Head" }.second, 0.1f)
        // A row that is longer than the page goes on after it, whatever is beside it.
        val long = pages(docx(table("<w:tr><w:tc>${List(50) { p("Line $it") }.joinToString("")}</w:tc>${cell("x")}</w:tr>") + "<w:p/>" + paper()))
        assertTrue(long.size > 1 && long.all { l -> l.all { it.third < 505f } })
        assertEquals((0 until 50).map { "Line $it" }, long.flatMap { l -> l.filter { it.second < 250f }.let(::text) })
    }

    @Test fun writesHeadsNumbersAndNotes() {
        val field = """<w:p><w:r><w:t xml:space="preserve">Page </w:t></w:r><w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r><w:r><w:fldChar w:fldCharType="separate"/></w:r><w:r><w:t>9</w:t></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r><w:fldSimple w:instr="NUMPAGES"><w:r><w:t>9</w:t></w:r></w:fldSimple></w:p>"""
        val note = """<w:p><w:r><w:t>See</w:t></w:r><w:r><w:footnoteReference w:id="2"/></w:r></w:p>"""
        val file = docx(
            note + """<w:p><w:r><w:br w:type="page"/></w:r></w:p>""" + p("Two") + paper("""<w:footerReference w:type="default" r:id="r0"/>"""),
            "footer1" to "<w:ftr>$field</w:ftr>", "footnotes" to """<w:footnotes><w:footnote w:type="separator" w:id="0"/><w:footnote w:id="2"><w:p><w:r><w:t>Note</w:t></w:r></w:p></w:footnote></w:footnotes>""",
        )
        val all = pages(file)
        assertEquals(listOf(listOf("See1", "Note", "Page 12"), listOf("Two", "Page 22")), all.map { l -> text(l).map { it.replace(Regex("\\s+"), " ") } }.map { l -> if (l.size == 4) listOf(l[0] + l[1], l[2], l[3]) else l })
        assertTrue(all[0].first { it.first == "Note" }.third in 480f..500f)
    }

    @Test fun knowsLinksAndHeadings() {
        val file = docx(
            """<w:p><w:hyperlink w:anchor="end"><w:r><w:t>Go</w:t></w:r></w:hyperlink><w:hyperlink r:id="web"><w:r><w:t>Web</w:t></w:r></w:hyperlink></w:p>""" + p("Chapter", """<w:pageBreakBefore/><w:outlineLvl w:val="0"/>""") +
                """<w:p><w:bookmarkStart w:id="1" w:name="end"/><w:r><w:t>End</w:t></w:r></w:p>""" + paper(),
        )
        val leaves = WordLayout(file, pen()).leaves
        assertEquals(listOf("#end", "https://example.org/a"), leaves[0].ways.map { it.to })
        assertEquals(listOf("Chapter" to 0, "end" to null), leaves[1].names.map { it.text to it.level })
    }

    /** What this cannot show as Word does is left to the longer way, and never shown wrongly. */
    @Test fun leavesTheRestToSuperDoc() {
        for (body in listOf(
            "<w:p><w:ins w:id=\"1\"><w:r><w:t>new</w:t></w:r></w:ins></w:p>", "<w:p><m:oMath xmlns:m=\"m\"><m:r><m:t>x</m:t></m:r></m:oMath></w:p>", "<w:altChunk r:id=\"r0\"/>",
            "<w:p><w:pPr><w:bidi/></w:pPr><w:r><w:t>\u05d0\u05d1</w:t></w:r></w:p>",
        )) assertThrows(NotSimpleException::class.java) { WordLayout(docx(body + paper()), pen()) }
    }

    /** Half a document looks like a whole one, and what is missing would be missed too late. */
    @Test fun refusesWhatIsCutOff() {
        val file = folder.newFile()
        ZipFile("src/androidTest/assets/hesabat.docx").use { zip ->
            ZipOutputStream(file.outputStream()).use { out ->
                for (e in zip.entries()) zip.getInputStream(e).readBytes().let { b -> out.putNextEntry(ZipEntry(e.name)); out.write(if (e.name == "word/document.xml") b.copyOf(b.size / 2) else b) }
            }
        }
        assertThrows(IOException::class.java) { WordLayout(file, pen()) }
    }

    @Test(timeout = 120_000) fun damagedDocumentsAreHarmless() {
        val random = Random(7)
        val whole = File("src/androidTest/assets/hesabat.docx")
        val parts = ZipFile(whole).use { zip -> zip.entries().asSequence().map { it.name to zip.getInputStream(it).readBytes() }.toList() }
        val hurt = parts.filter { it.first.endsWith(".xml") }.map { it.first }
        val pieces = listOf("-1", "99999999999", "0", "", "NaN", "1e30", "-2147483648", "nil", "<w:tbl>", "</w:p>", "<w:p>", "%")
        repeat(150) {
            val file = folder.newFile()
            val which = setOf("word/document.xml", hurt.random(random))
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((n, b) in parts) {
                    var text = if (n in which) b.decodeToString() else ""
                    if (n in which) repeat(random.nextInt(1, 40)) {
                        val numbers = Regex("\"-?\\d+\"").find(text, random.nextInt(text.length))
                        text = if (numbers != null && random.nextInt(4) > 0) text.replaceRange(numbers.range, "\"${pieces.random(random).replace("<", "")}\"")
                        else random.nextInt(text.length).let { at -> text.replaceRange(at, minOf(text.length, at + random.nextInt(3)), pieces.random(random)) }
                    }
                    zip.putNextEntry(ZipEntry(n)); zip.write(if (n in which) text.encodeToByteArray() else b); zip.closeEntry()
                }
            }
            val until = System.nanoTime() + 5_000_000_000
            try {
                for (l in WordLayout(file, pen()) { if (System.nanoTime() > until) throw AssertionError("Too slow") }.leaves) l.draw(pen())
            } catch (_: IOException) {
            } catch (e: Exception) {
                throw AssertionError("round $it", e)
            }
            file.delete()
        }
    }
}
