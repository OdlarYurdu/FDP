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

class SlidesLayoutTest {
    @get:Rule val folder = TemporaryFolder()

    /** Every letter is half as wide as it is high, so that a test can count them. */
    private fun pen(to: StringBuilder = StringBuilder()) = SvgPen(to, "a", HashSet(), { t, l -> t.length * (l.size * Pen.PX * 0.5f + l.gap) })

    /** Slides of 960 × 540 pixels with one layout and one master. */
    private fun pptx(vararg slides: String, layout: String = "", master: String = "", styles: String = "", more: String = "", size: String = "9144000", after: String = ""): File {
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val names = """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="$rel""""
        fun links(vararg all: Pair<String, String>) = "<Relationships>" + all.joinToString("") { (id, to) -> """<Relationship Id="$id" Type="$rel/${to.substringAfterLast('/').trimEnd { it.isDigit() }}" Target="$to.xml"/>""" } +
            """<Relationship Id="web" Type="$rel/hyperlink" Target="https://example.org/a" TargetMode="External"/></Relationships>"""
        fun sheet(kind: String, things: String, after: String = "") = "<p:$kind $names><p:cSld><p:spTree>$things</p:spTree></p:cSld>$after</p:$kind>"
        return folder.newFile().also { f ->
            ZipOutputStream(f.outputStream()).use { zip ->
                fun add(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.encodeToByteArray()); zip.closeEntry() }
                add("ppt/presentation.xml", """<p:presentation $names><p:sldIdLst>${slides.indices.joinToString("") { """<p:sldId id="${256 + it}" r:id="s$it"/>""" }}</p:sldIdLst><p:sldSz cx="$size" cy="5143500"/>$more</p:presentation>""")
                add("ppt/_rels/presentation.xml.rels", links(*slides.indices.map { "s$it" to "slides/slide${it + 1}" }.toTypedArray(), "m" to "slideMasters/slideMaster1"))
                add("ppt/slideMasters/slideMaster1.xml", sheet("sldMaster", master, "<p:txStyles>$styles</p:txStyles>"))
                add("ppt/slideMasters/_rels/slideMaster1.xml.rels", links("l" to "../slideLayouts/slideLayout1"))
                add("ppt/slideLayouts/slideLayout1.xml", sheet("sldLayout", layout))
                add("ppt/slideLayouts/_rels/slideLayout1.xml.rels", links("m" to "../slideMasters/slideMaster1"))
                for ((i, s) in slides.withIndex()) {
                    add("ppt/slides/slide${i + 1}.xml", sheet("sld", s, after))
                    add("ppt/slides/_rels/slide${i + 1}.xml.rels", links("l" to "../slideLayouts/slideLayout1", "next" to "slide${slides.size}"))
                }
            }
        }
    }

    /** A shape at a place in pixels, with letters of 8 × 16 unless said otherwise. */
    private fun shape(text: String, place: List<Int>? = listOf(96, 96, 192, 96), holder: String = "", body: String = "", fill: String = "", form: String = "rect") =
        """<p:sp><p:nvSpPr><p:cNvPr id="2" name="x"/><p:cNvSpPr/><p:nvPr>$holder</p:nvPr></p:nvSpPr><p:spPr>${place?.let { (x, y, w, h) -> """<a:xfrm><a:off x="${x * 9525}" y="${y * 9525}"/><a:ext cx="${w * 9525}" cy="${h * 9525}"/></a:xfrm><a:prstGeom prst="$form"><a:avLst/></a:prstGeom>""" }.orEmpty()}$fill</p:spPr><p:txBody><a:bodyPr lIns="0" tIns="0" rIns="0" bIns="0" $body/>$text</p:txBody></p:sp>"""
    private fun p(text: String, pr: String = "", size: String = """sz="1200"""", rp: String = "") = """<a:p>$pr<a:r><a:rPr $size>$rp</a:rPr><a:t>$text</a:t></a:r></a:p>"""

    private fun drawn(leaf: Leaf) = StringBuilder().also { leaf.draw(pen(it)) }.toString()
    /** What is written on each slide, as text with its place. */
    private fun pages(file: File): List<List<Triple<String, Float, Float>>> = SlidesLayout(file, pen()).leaves.map { l ->
        val moved = ArrayList(listOf(0f to 0f))
        Regex("""</g>|<g(?: transform="translate\(([-\d.]+) ([-\d.]+)\))?|<text x="([-\d.]+)" y="([-\d.]+)"[^>]*>([^<]*)<""").findAll(drawn(l)).mapNotNull { m ->
            val (dx, dy, x, y, words) = m.destructured
            val (left, top) = moved.last()
            when {
                m.value == "</g>" -> moved.removeAt(moved.size - 1)
                m.value.startsWith("<g") -> moved += left + (dx.toFloatOrNull() ?: 0f) to top + (dy.toFloatOrNull() ?: 0f)
                else -> return@mapNotNull Triple(words, left + x.toFloat(), top + y.toFloat())
            }
            null
        }.toList()
    }
    private fun text(page: List<Triple<String, Float, Float>>) = page.groupBy { it.third }.toSortedMap().values.map { l -> l.sortedBy { it.second }.joinToString("") { it.first }.trim() }

    @Test fun placesText() {
        val words = p(List(8) { "word" }.joinToString(" "))
        assertEquals(listOf("word word word word word", "word word word"), text(pages(pptx(shape(words))).single()))
        assertEquals(listOf(List(8) { "word" }.joinToString(" ")), text(pages(pptx(shape(words, body = """wrap="none""""))).single()))
        fun at(pr: String = "", body: String = "") = pages(pptx(shape(p("abcd", pr), body = body))).single().single()
        assertEquals(96f, at().second, 0.1f)
        assertEquals(96f + 80, at("""<a:pPr algn="ctr"/>""").second, 0.1f)
        assertEquals(288f - 32, at("""<a:pPr algn="r"/>""").second, 0.1f)
        assertTrue(at(body = """anchor="b"""").third in 180f..192f && at().third in 105f..115f)
        assertEquals((at().third + at(body = """anchor="b"""").third) / 2, at(body = """anchor="ctr"""").third, 0.6f)
    }

    /** A place to be filled in has its size, its letters and its bullets from the layout and the master. */
    @Test fun placeholdersInherit() {
        fun holder(type: String) = """<p:ph type="$type" idx="1"/>"""
        val file = pptx(
            shape(p("Slide", size = ""), null, holder("body")),
            layout = shape(p("Click here"), listOf(192, 96, 384, 96), holder("body")) + shape(p("Seen"), listOf(0, 480, 192, 48)),
            master = shape(p("Not here"), listOf(0, 0, 96, 96), holder("body")),
            styles = """<p:bodyStyle><a:lvl1pPr marL="457200" indent="-228600"><a:buChar char="*"/><a:defRPr sz="2400"/></a:lvl1pPr></p:bodyStyle>""",
        )
        val page = pages(file).single()
        assertEquals(listOf("*Slide", "Seen"), text(page))
        assertEquals(192f + 48, page.first { it.first == "Slide" }.second, 0.1f)
        assertEquals(192f + 24, page.first { it.first == "*" }.second, 0.1f)
        assertTrue("""font-size="32""" in drawn(SlidesLayout(file, pen()).leaves.single()))
    }

    @Test fun countsLists() {
        fun item(t: String, level: Int, kind: String) = p(t, """<a:pPr marL="${457200 * (level + 1)}" indent="-457200" lvl="$level"><a:buAutoNum type="$kind"/></a:pPr>""")
        val all = item("One", 0, "arabicPeriod") + item("Two", 1, "alphaLcParenR") + item("Three", 1, "alphaLcParenR") + item("Four", 0, "arabicPeriod") + item("Five", 1, "romanUcPeriod")
        assertEquals(listOf("1.One", "a)Two", "b)Three", "2.Four", "I.Five"), text(pages(pptx(shape(all, listOf(0, 0, 600, 400)))).single()))
    }

    /** A sign that is wider than its place must not push the words away. */
    @Test fun wideSignsFit() {
        val page = pages(pptx(shape(p("Text", """<a:pPr marL="95250" indent="-95250"><a:buChar char="##"/></a:pPr>""")))).single()
        assertEquals(106f, page.first { it.first == "Text" }.second, 0.1f)
    }

    @Test fun laysTablesOut() {
        fun cell(text: String, more: String = "") = """<a:tc $more><a:txBody><a:bodyPr/>${p(text)}</a:txBody><a:tcPr marL="0" marR="0" marT="0" marB="0"/></a:tc>"""
        val table = """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="3" name="t"/><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x="914400" y="914400"/><a:ext cx="1828800" cy="381000"/></p:xfrm><a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table"><a:tbl><a:tblPr/><a:tblGrid><a:gridCol w="914400"/><a:gridCol w="914400"/></a:tblGrid>
            <a:tr h="190500">${cell("Over both", """gridSpan="2"""")}${cell("", """hMerge="1"""")}</a:tr><a:tr h="190500">${cell("four words are here now")}${cell("b")}</a:tr><a:tr h="190500">${cell("c")}${cell("d")}</a:tr></a:tbl></a:graphicData></a:graphic></p:graphicFrame>"""
        val page = pages(pptx(table)).single()
        fun at(t: String) = page.first { it.first.startsWith(t) }
        assertEquals(96f, at("Over").second, 0.1f)
        assertEquals(192f, at("d").second, 0.1f)
        assertEquals(20f, at("four").third - at("Over").third, 0.1f)
        // The words need more lines than the row is high, so what is below makes room.
        assertTrue(at("c").third - at("four").third > 35f)
    }

    @Test fun knowsLinksAndTitles() {
        val link = p("Web", rp = """<a:hlinkClick r:id="web"/>""") + p("On", rp = """<a:hlinkClick r:id="next" action="ppaction://hlinksldjump"/>""")
        val leaves = SlidesLayout(pptx(shape(link), shape(p("Second  one"), holder = """<p:ph type="title"/>""")), pen()).leaves
        assertEquals(listOf("https://example.org/a", "#slide2"), leaves[0].ways.map { it.to })
        assertEquals(listOf("slide2" to null, "Second one" to 0), leaves[1].names.map { it.text to it.level })
    }

    @Test fun drawsWhatIsGroupedAndTurned() {
        val group = """<p:grpSp><p:nvGrpSpPr/><p:grpSpPr><a:xfrm><a:off x="952500" y="952500"/><a:ext cx="1905000" cy="952500"/><a:chOff x="0" y="0"/><a:chExt cx="952500" cy="952500"/></a:xfrm></p:grpSpPr>${shape(p("a"), listOf(50, 0, 50, 50))}</p:grpSp>"""
        assertEquals(200f, pages(pptx(group)).single().single().second, 0.1f)
        val red = drawn(SlidesLayout(pptx(shape("<a:p/>", fill = """<a:solidFill><a:srgbClr val="FF0000"/></a:solidFill>""", form = "ellipse")), pen()).leaves.single())
        assertTrue(red, "#ff0000" in red.lowercase())
    }

    /** What this cannot show as PowerPoint does is left to the longer way, and never shown wrongly. */
    /** Programs that make presentations write a line without a colour around every box, and PowerPoint shows none. */
    @Test fun drawsNoLineWithoutColour() {
        fun lines(line: String, layout: String = "", holder: String = "") = drawn(SlidesLayout(pptx(shape(p("abcd"), fill = line, holder = holder), layout = layout), pen()).leaves.single()).split("stroke=\"#").size - 1
        assertEquals(0, lines("<a:ln/>"))
        assertEquals(0, lines("""<a:ln w="12700"/>"""))
        assertEquals(1, lines("""<a:ln w="12700"><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></a:ln>"""))
        val holder = """<p:ph type="body" idx="1"/>"""
        assertEquals(1, lines("<a:ln/>", shape("", fill = """<a:ln><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></a:ln>""", holder = holder), holder))
    }

    /** What moves is a piece of its own, and paragraphs that come one by one are pieces too. */
    @Test fun takesSlidesApart() {
        fun effect(para: Int) = """<p:par><p:cTn><p:childTnLst><p:par><p:cTn presetID="10" presetClass="entr" nodeType="clickEffect"><p:childTnLst><p:animEffect filter="fade"><p:cBhvr><p:cTn dur="500"/><p:tgtEl><p:spTgt spid="2"><p:txEl><p:pRg st="$para" end="$para"/></p:txEl></p:spTgt></p:tgtEl></p:cBhvr></p:animEffect></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>"""
        val timing = """<p:timing><p:tnLst><p:par><p:cTn><p:childTnLst><p:seq><p:cTn nodeType="mainSeq"><p:childTnLst>${effect(0)}${effect(1)}</p:childTnLst></p:cTn></p:seq></p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>"""
        val moving = shape(p("ab") + p("cd"), fill = """<a:solidFill><a:srgbClr val="FF0000"/></a:solidFill>""")
        val file = pptx(moving.replace("id=\"2\"", "id=\"7\"") + moving + moving.replace("id=\"2\"", "id=\"8\""), "", after = timing)
        SlidesLayout(file, pen(), once = false).use { all ->
            assertEquals(2, all.count)
            val slide = all.shown(0)
            assertEquals(3, slide.steps.size)
            assertEquals(listOf(null, -1, 0, 1, null), slide.pieces.map { it.para })
            assertEquals(listOf(0, 0, 1, 1, 0), slide.pieces.map { it.moves(slide.steps).size })
            val (one, two) = slide.pieces.subList(2, 4).map { it.band!! }
            assertTrue(one.start == 0f && one.endInclusive <= two.start)
            assertTrue(all.shown(1).pieces.isEmpty())
        }
    }

    @Test fun setsEquations() {
        fun m(inside: String) = """<a:p><a:r><a:t>so </a:t></a:r><a14:m xmlns:a14="http://schemas.microsoft.com/office/drawing/2010/main" xmlns:m="m">$inside</a14:m></a:p>"""
        val run = """<m:r><a:rPr sz="2800"/><m:t>x=2</m:t></m:r>"""
        fun drawn(text: String) = StringBuilder().also { SlidesLayout(pptx(shape(text)), pen()).leaves.single().draw(pen(it)) }.toString()
        val beside = drawn(m("<m:oMath>$run</m:oMath>"))
        assertTrue(beside, "\uD835\uDC65" in beside && ">=<" in beside)
        // One with a line for itself stands below the words before it.
        val below = drawn(m("<m:oMathPara><m:oMath>$run</m:oMath></m:oMathPara>"))
        fun rows(s: String) = Regex("""<text [^>]* y="([-\d.]+)"""").findAll(s).map { it.groupValues[1] }.distinct().count()
        assertEquals(rows(beside) + 1, rows(below))
    }

    @Test fun leavesTheRestToTheRenderer() {
        fun warped(t: String) = shape(t).replace("bIns=\"0\" />", "bIns=\"0\"><a:prstTxWarp prst=\"textArchUp\"/></a:bodyPr>").also { assertTrue("textArchUp" in it) }
        for (file in listOf(
            pptx(warped(p("round"))), pptx(shape(p("\u05d0\u05d1"))), pptx(shape(p("down"), body = """vert="eaVert"""")),
            pptx(shape(p("a")), more = """<p:embeddedFontLst><p:embeddedFont/></p:embeddedFontLst>"""),
        )) assertThrows(NotSimpleException::class.java) { SlidesLayout(file, pen()).leaves }
    }

    /** Half a slide looks like a whole one, and what is missing would be missed too late. */
    @Test fun refusesWhatIsCutOff() {
        val file = folder.newFile()
        ZipFile("src/androidTest/assets/teqdimat.pptx").use { zip ->
            ZipOutputStream(file.outputStream()).use { out ->
                for (e in zip.entries()) zip.getInputStream(e).readBytes().let { b -> out.putNextEntry(ZipEntry(e.name)); out.write(if (e.name == "ppt/slides/slide4.xml") b.copyOf(b.size / 2) else b) }
            }
        }
        assertThrows(IOException::class.java) { SlidesLayout(file, pen()) }
        assertThrows(IOException::class.java) { SlidesLayout(pptx(shape(p("a")), size = "1e999"), pen()) }
    }

    @Test(timeout = 120_000) fun damagedPresentationsAreHarmless() {
        val random = Random(7)
        val parts = ZipFile(File("src/androidTest/assets/teqdimat.pptx")).use { zip -> zip.entries().asSequence().map { it.name to zip.getInputStream(it).readBytes() }.toList() }
        val hurt = parts.filter { (n, _) -> n.endsWith(".xml") && listOf("slides/", "slideLayouts/", "slideMasters/", "theme/", "charts/", "ppt/presentation").any { it in n } }.map { it.first }
        val pieces = listOf("-1", "99999999999", "0", "", "NaN", "1e30", "-2147483648", "nil", "<a:tbl>", "</a:p>", "<p:grpSp>", "%")
        repeat(150) {
            val file = folder.newFile()
            val which = setOf("ppt/slides/slide${random.nextInt(1, 7)}.xml", hurt.random(random))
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
                for (l in SlidesLayout(file, pen()) { if (System.nanoTime() > until) throw AssertionError("Too slow") }.leaves) l.draw(pen())
            } catch (_: IOException) {
            } catch (e: Exception) {
                throw AssertionError("round $it", e)
            }
            file.delete()
        }
    }
}
