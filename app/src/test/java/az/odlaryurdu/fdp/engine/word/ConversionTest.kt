package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.AnnotId
import az.odlaryurdu.fdp.engine.AnnotInfo
import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.Note
import az.odlaryurdu.fdp.engine.PRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Prints pages with letters of one width, turns them into Word and looks at what came out. */
class ConversionTest {
    private val black = 0x000000
    private val body = Look("Arial", bold = false, italic = false, color = black)
    private val strong = body.copy(bold = true)

    private inner class Paper(val width: Float = 595f, val height: Float = 842f) {
        val lines = ArrayList<List<SourceChar>>()
        val vectors = ArrayList<SourceVector>()
        val images = ArrayList<SourceImage>()
        val links = ArrayList<SourceLink>()

        fun line(text: String, x: Float, y: Float, size: Float = 11f, look: Look = body) {
            val w = size * 0.5f
            lines += text.mapIndexed { i, c -> SourceChar(c.code, x + i * w, x + (i + 1) * w, y, size, look) }
        }
        /** Breaks [text] into full lines like a word processor. */
        fun paragraph(text: String, x: Float, y: Float, columns: Int = 80, size: Float = 11f): Float {
            var at = y
            var rest = text
            while (rest.isNotEmpty()) {
                val part = if (rest.length <= columns) rest else rest.take(columns + 1).substringBeforeLast(' ')
                line(part, x, at, size)
                rest = rest.drop(part.length).trimStart()
                at += size * 1.3f
            }
            return at
        }
        fun rule(x0: Float, y0: Float, x1: Float, y1: Float) { vectors += SourceVector(PRect(x0, y0, x1, y1), black, stroked = true, rectangle = true) }
        fun page() = SourcePage(width, height, lines, vectors, images, links, render = { PIXEL })
    }

    private fun paper(draw: Paper.() -> Unit) = Paper().apply(draw)

    private class Word(val parts: Map<String, ByteArray>) {
        fun xml(name: String): Document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(parts.getValue(name)))
        val document = xml("word/document.xml")
        fun all(tag: String, from: Element = document.documentElement) = from.getElementsByTagName(tag).let { l -> List(l.length) { l.item(it) as Element } }
        fun text(e: Element) = all("w:t", e).joinToString("") { it.textContent }
        val paragraphs get() = all("w:p").map(::text).filter { it.isNotBlank() }
        fun paragraph(start: String) = all("w:p").first { text(it).startsWith(start) }
        fun has(e: Element, tag: String) = e.getElementsByTagName(tag).length > 0
    }

    private fun convert(vararg pages: Paper): Word {
        val out = ByteArrayOutputStream()
        DocxWriter(WordDocument(pages.map { PageReader.read(it.page()) }).build(), "Sınaq <1> & \"2\"").write(out)
        val parts = unpack(out.toByteArray())
        val word = Word(parts)
        // Word refuses a file with a single broken part.
        parts.keys.filter { it.endsWith(".xml") || it.endsWith(".rels") }.forEach { assertNotNull(it, word.xml(it).documentElement) }
        val names = parts.keys
        for (rel in word.all("Relationship", word.xml("word/_rels/document.xml.rels").documentElement)) {
            if (rel.getAttribute("TargetMode") != "External") assertTrue(rel.getAttribute("Target"), "word/" + rel.getAttribute("Target") in names)
        }
        return word
    }

    private val first = "Qaldırıcı qüvvə qanadın üst və alt səthlərindəki təzyiq fərqindən yaranır və onun qiyməti hava axınının sürətindən, " +
        "qanadın sahəsindən və hücum bucağından asılıdır, buna görə də uçuş zamanı bu kəmiyyətlər daim ölçülür."
    private val second = "Ölçmələrin nəticələri bort kompüterinə ötürülür, orada süzgəcdən keçir və pilotun cihazlarında göstərilir. " +
        "Sensorlardan biri sıradan çıxsa, digərlərinin məlumatı ilə davam edilir."

    @Test fun joinsPrintedLinesToParagraphs() {
        val word = convert(paper { paragraph(second, 57f, paragraph(first, 57f, 100f) + 8f) })
        assertEquals(listOf(first, second), word.paragraphs)
    }

    @Test fun joinsHyphenatedWords() {
        val word = convert(paper {
            paragraph("$first Sensorlardan alınan bu dəyərlər yoxlanılır və müqayisə olunur.", 57f, 100f)
            line("Bu sətir elə uzundur ki, sonuncu söz burada iki hissəyə bölünür və davam sen-", 57f, 200f)
            line("sorlardan gələn siqnal kimi növbəti sətirdə tamamlanır, sonra isə abzas bitir.", 57f, 214.3f)
        })
        assertTrue(word.paragraphs.toString(), word.paragraphs.any { "davam sensorlardan gələn" in it })
    }

    @Test fun findsHeadings() {
        val word = convert(paper {
            line("Aerodinamika", 57f, 90f, 20f, strong)
            paragraph(first, 57f, 130f)
            line("Ölçmələr", 57f, 240f, 14f, strong)
            paragraph(second, 57f, 270f)
        })
        fun style(start: String) = word.all("w:pStyle", word.paragraph(start)).firstOrNull()?.getAttribute("w:val")
        assertEquals("Heading1", style("Aerodinamika"))
        assertEquals("Heading2", style("Ölçmələr"))
        assertEquals(null, style("Qaldırıcı"))
    }

    @Test fun findsLists() {
        val word = convert(paper {
            paragraph(first, 57f, 100f)
            listOf("Giroskop", "Akselerometr", "Barometr").forEachIndexed { i, s -> line("${i + 1}. $s", 75f, 180f + i * 15) }
            listOf("Qanad", "Quyruq", "Mühərrik").forEachIndexed { i, s -> line("• $s", 75f, 250f + i * 15) }
        })
        for (item in listOf("Giroskop", "Akselerometr", "Barometr", "Qanad", "Quyruq", "Mühərrik")) {
            assertTrue("$item in ${word.paragraphs}", item in word.paragraphs)
            assertTrue(item, word.has(word.paragraph(item), "w:numPr"))
        }
        assertFalse(word.has(word.paragraph("Qaldırıcı"), "w:numPr"))
    }

    @Test fun aNumberInsideASentenceStartsNoList() {
        val text = "Bu iş üç mərhələdən ibarət idi və hər biri ayrıca yoxlanıldı, burada birinci " +
            "(1) ölçmələr aparıldı və cədvələ yazıldı, ikinci (2) onlar müqayisə edildi, üçüncü (3) hesabat tərtib olundu."
        val word = convert(paper { paragraph(text, 57f, paragraph(first, 57f, 100f) + 8f) })
        assertTrue(word.paragraphs.toString(), text in word.paragraphs)
    }

    @Test fun readsRuledTables() {
        val rows = listOf(listOf("Sensor", "Ölçü", "Xəta"), listOf("Giroskop", "bucaq sürəti", "0,1"), listOf("Barometr", "təzyiq", "0,5"))
        val word = convert(paper {
            paragraph(first, 57f, 100f)
            for (r in 0..3) rule(57f, 200f + r * 24, 417f, 200.5f + r * 24)
            for (c in 0..3) rule(57f + c * 120, 200f, 57.5f + c * 120, 272.5f)
            rows.forEachIndexed { r, row -> row.forEachIndexed { c, s -> line(s, 63f + c * 120, 216f + r * 24) } }
        })
        val table = word.all("w:tbl").single()
        assertEquals(rows, word.all("w:tr", table).map { r -> word.all("w:tc", r).map(word::text) })
    }

    /** The lines of a chart look like those of a table. */
    @Test fun aChartStaysAPicture() {
        val word = convert(paper {
            paragraph(first, 57f, 100f)
            for (r in 0..5) rule(80f, 200f + r * 30, 420f, 200.5f + r * 30)
            for (c in 0..4) rule(80f + c * 85, 200f, 80.5f + c * 85, 350.5f)
            listOf(90f, 47f, 118f, 71f).forEachIndexed { i, h ->
                vectors += SourceVector(PRect(105f + i * 85, 350f - h, 140f + i * 85, 350f), 0xF2545B, stroked = false, rectangle = true)
                line("${h.toInt()}", 112f + i * 85, 346f - h, 8f)
                line("Rüb ${i + 1}", 108f + i * 85, 362f, 8f)
            }
            paragraph(second, 57f, 420f)
        })
        assertEquals(0, word.all("w:tbl").size)
        assertEquals(1, word.all("w:drawing").size)
        assertEquals(listOf(first, second), word.paragraphs)
    }

    /** Below the title it would push everything else down, at worst off the page. */
    @Test fun aPictureBesideATitleStaysBesideIt() {
        val word = convert(paper {
            line("Hesabat", 57f, 100f, 16f)
            images += SourceImage(PRect(350f, 75f, 500f, 125f)) { PIXEL }
            paragraph(first, 57f, 150f)
        })
        assertEquals(listOf("Hesabat", first), word.paragraphs)
        assertEquals(1, word.all("wp:anchor").size)
        assertEquals(0, word.all("wp:inline").size)
    }

    @Test fun aWordPrintedTwiceToLookBolderIsReadOnce() {
        val word = convert(paper {
            line("Aviasiya", 57f, 100f, 16f)
            line("Aviasiya", 57.6f, 100f, 16f)
            paragraph(first, 57f, 130f)
            line("Uçuşun qeydləri: 1100 və 2233", 57f, 200f)
        })
        assertEquals(listOf("Aviasiya", first, "Uçuşun qeydləri: 1100 və 2233"), word.paragraphs)
    }

    @Test fun arrowsBeginAListOnlyWithAGapBehindThem() {
        val word = convert(paper {
            paragraph(first, 57f, 100f)
            listOf("Qanad", "Quyruq").forEachIndexed { i, s -> line("→", 75f, 180f + i * 15); line(s, 90f, 180f + i * 15) }
            paragraph(second, 57f, 230f)
            line("Nümunə: opoepnnt", 57f, 300f)
            line("→", 57f, 330f); line("opponent.", 65f, 330f)
        })
        for (item in listOf("Qanad", "Quyruq")) assertTrue(item, word.has(word.paragraph(item), "w:numPr"))
        assertTrue(word.paragraphs.toString(), word.paragraphs.any { it.startsWith("→") })
    }

    @Test fun readsTwoColumns() {
        val word = convert(paper {
            for (k in 0..4) paragraph(first, 57f, 100f + k * 100, columns = 40)
            for (k in 0..4) paragraph(second, 315f, 100f + k * 100, columns = 40)
        })
        assertEquals(List(5) { first } + List(5) { second }, word.paragraphs)
        assertTrue(word.all("w:cols").any { it.getAttribute("w:num") == "2" })
    }

    @Test fun repeatedLinesBecomeHeaderAndFooter() {
        val word = convert(*Array(4) { n ->
            paper {
                line("Bort avadanlığı", 57f, 40f, 9f)
                paragraph(if (n % 2 == 0) first else second, 57f, 100f)
                line("Səhifə ${n + 1}", 270f, 810f, 9f)
            }
        })
        assertFalse(word.paragraphs.toString(), word.paragraphs.any { "avadanlığı" in it || "Səhifə" in it })
        val header = word.parts.filterKeys { "header" in it && it.endsWith(".xml") }.values.joinToString { it.decodeToString() }
        val footer = word.parts.filterKeys { "footer" in it && it.endsWith(".xml") }.values.joinToString { it.decodeToString() }
        assertTrue(header, "Bort avadanlığı" in header)
        assertTrue(footer, "Səhifə" in footer && " PAGE " in footer)
    }

    /** Left and right pages of a book have different headers, and what only some pages have at their edge is text. */
    @Test fun noHeaderIsLost() {
        val word = convert(*Array(12) { n ->
            paper {
                line(if (n % 2 == 0) "Uçuş mexanikası" else "Avionika kitabı", if (n % 2 == 0) 400f else 57f, 40f, 9f)
                if (n in 4..6) line("Fəsil barədə qeyd", 250f, 60f, 9f)
                paragraph(if (n % 2 == 0) first else second, 57f, 120f)
                line("${n + 1}", if (n % 2 == 0) 520f else 57f, 810f, 9f)
            }
        })
        fun part(name: String) = word.parts.getValue("word/$name.xml").decodeToString()
        assertTrue(part("header1"), "Uçuş mexanikası" in part("header1") && "Avionika" !in part("header1"))
        assertTrue(part("header2"), "Avionika kitabı" in part("header2") && "Uçuş" !in part("header2"))
        assertTrue("PAGE" in part("footer1") && "PAGE" in part("footer2"))
        assertTrue("evenAndOddHeaders" in part("settings"))
        assertEquals(1, word.all("w:headerReference").count { it.getAttribute("w:type") == "even" })
        val body = word.paragraphs.joinToString(" ")
        assertEquals(body, 3, Regex("Fəsil barədə qeyd").findAll(body).count())
        assertFalse(body, "Avionika kitabı" in body || "Uçuş mexanikası" in body)
    }

    @Test fun aHyphenAtTheEndOfALineTakesNoSpace() {
        val word = convert(paper { line("Bu layihə üzərində birlikdə işləyən tərəflər Azərbaycan-", 57f, 100f); line("Türkiyə universitetləridir, sınaqlar isə ən böyük Falcon-", 57f, 114f); line("9 raketi ilə aparılıb və uğurla başa çatıb.", 57f, 128f) })
        val text = word.paragraphs.joinToString(" ")
        assertTrue(text, "Azərbaycan-Türkiyə" in text && "Falcon-9" in text)
    }

    @Test fun pageNumbersMayBeginWithAZero() {
        val word = convert(*Array(4) { n -> paper { paragraph(if (n % 2 == 0) first else second, 57f, 100f); line("0${n + 1}", 520f, 810f, 9f) } })
        val footer = word.parts.filterKeys { "footer" in it && it.endsWith(".xml") }.values.joinToString { it.decodeToString() }
        assertTrue(footer, " PAGE " in footer)
        assertFalse(word.paragraphs.toString(), word.paragraphs.any { it.startsWith("0") })
    }

    @Test fun keepsLinksLinesAndPictures() {
        val word = convert(paper {
            paragraph(first, 57f, 100f)
            line("Mənbə: example.com saytı", 57f, 200f)
            links += SourceLink(PRect(57f + 7 * 5.5f, 188f, 57f + 18 * 5.5f, 203f), "https://example.com/?a=1&b=2")
            line("Vacib söz", 57f, 230f)
            rule(57f, 231.5f, 57f + 5 * 5.5f, 232.1f)
            images += SourceImage(PRect(150f, 300f, 400f, 450f)) { PIXEL }
        })
        val rels = word.parts.getValue("word/_rels/document.xml.rels").decodeToString()
        assertTrue(rels, "https://example.com/?a=1&amp;b=2" in rels)
        assertEquals("example.com", word.text(word.all("w:hyperlink").single()))
        assertEquals("Vacib", word.all("w:r").filter { word.has(it, "w:u") && word.all("w:hyperlink").none { l -> it.parentNode == l } }.joinToString("") { word.text(it) })
        assertEquals(1, word.all("w:drawing").size)
        assertTrue(word.parts.keys.toString(), word.parts.keys.any { it.startsWith("word/media/") })
    }

    @Test fun oddAddressesAndTinyPagesMakeNoBrokenDocument() {
        val word = convert(Paper(30f, 20f).apply { line("a b", 4f, 10f, 5f); links += SourceLink(PRect(0f, 0f, 30f, 20f), "https://example.org/a b?c=100%&d={1}") }, Paper(3000f, 2000f).apply { line("Plan of a large house", 100f, 100f, 20f) })
        val links = word.parts.getValue("word/_rels/document.xml.rels").decodeToString()
        assertTrue(links, "https://example.org/a%20b?c=100%25&amp;d=%7B1%7D" in links)
        assertTrue(word.all("w:pgSz").all { it.getAttribute("w:w").toInt() <= 31680 })
    }

    @Test fun aLinkThatIsNoWebAddressIsLeftOut() {
        val word = convert(paper {
            line("Bura toxunun və davam edin", 57f, 100f)
            links += SourceLink(PRect(57f, 88f, 200f, 103f), "javascript:alert(1)")
        })
        assertTrue(word.all("w:hyperlink").isEmpty())
        assertEquals(listOf("Bura toxunun və davam edin"), word.paragraphs)
    }

    /** Signs as a formula prints them, each with the place of its ink. */
    private fun Paper.signs(text: String, x: Float, y: Float, size: Float = 11f, sign: Float = 0.5f, up: Float = 0.7f, down: Float = 0f) {
        val w = size * sign
        lines += text.mapIndexed { i, c -> SourceChar(c.code, x + i * w, x + (i + 1) * w, y, size, body.copy(italic = c.isLetter()), math = true, ink = PRect(x + i * w + 0.3f, y - size * up, x + (i + 1) * w - 0.3f, y + size * down)) }
    }

    private fun Word.math(tag: String) = all("m:$tag").map { e -> all("m:t", e).joinToString("") { it.textContent } }

    @Test fun printedFormulasBecomeEquations() {
        val word = convert(paper {
            paragraph(first, 57f, 100f)
            // S = sum from k=1 to n of a over b, plus the root of x
            signs("S=", 200f, 200f)
            signs("∑", 215f, 204f, sign = 1.2f, up = 1.1f, down = 0.3f)
            signs("k=1", 215f, 215f, 7f)
            signs("n", 220f, 189f, 7f)
            signs("a", 232f, 192f)
            signs("b", 232f, 208f)
            rule(231f, 197.2f, 239f, 197.2f)
            signs("+", 243f, 200f)
            signs("√", 251f, 201f, sign = 0.8f, up = 1f, down = 0.1f)
            signs("x", 260f, 200f)
            rule(259.6f, 190f, 266f, 190f)
            paragraph(second, 57f, 240f)
        })
        assertEquals(listOf(first, second), word.paragraphs)
        assertEquals(1, word.all("m:oMath").size)
        assertEquals(listOf("ab"), word.math("f"))
        assertEquals(listOf("x"), word.math("rad"))
        assertEquals(1, word.all("m:nary").size)
        assertTrue(word.all("w:drawing").isEmpty())
    }

    /** A line over letters looks much like that of a fraction, but the text goes on at another height. */
    @Test fun tellsLinesOverLettersFromFractions() {
        val word = convert(paper {
            line("Verilmiş ", 57f, 100f)
            signs("AB", 108f, 100f)
            rule(108.2f, 91f, 118.8f, 91f)
            line("vətəri və ", 124f, 100f)
            signs("x", 181f, 96f, 7f)
            signs("y", 181f, 104.5f, 7f)
            rule(180.8f, 97.3f, 185f, 97.3f)
            line("nisbəti üçün bu bərabərlik doğrudur.", 190f, 100f)
        })
        assertEquals(listOf("AB"), word.math("bar"))
        assertEquals(listOf("xy"), word.math("f"))
        assertEquals("Verilmiş vətəri və nisbəti üçün bu bərabərlik doğrudur.", word.paragraphs.joinToString(" ").replace(Regex(" +"), " "))
    }

    @Test fun theLineOfARootDoesNotUnderlineTheWordsAboveIt() {
        val word = convert(paper {
            line("Silindrin radiusu verilmişdir və onun səthi boyunca", 57f, 100f)
            line("burada ", 57f, 113f)
            signs("√", 95f, 114f, sign = 0.8f, up = 1f, down = 0.1f)
            signs("x+y", 104f, 113f)
            rule(103.6f, 103f, 120.5f, 103f)
            line("sabit qalır və dəyişmir.", 124f, 113f)
        })
        assertEquals(listOf("x+y"), word.math("rad"))
        assertTrue(word.all("w:u").isEmpty())
    }

    @Test fun survivesLettersThatXmlForbids() {
        val word = convert(paper { line("a\u0001<b>&\"\uD800\uFFFF son", 57f, 100f) })
        assertTrue(word.paragraphs.toString(), word.paragraphs.single().let { it.startsWith("a") && "<b>&\"" in it && it.endsWith("son") })
    }

    @Test fun emptyPagesAndEmptyDocuments() {
        assertEquals(emptyList<String>(), convert(paper {}).paragraphs)
        assertEquals(listOf(first), convert(paper {}, paper { paragraph(first, 57f, 100f) }, paper {}).paragraphs)
        val out = ByteArrayOutputStream()
        DocxWriter(WordDocument.blank()).write(out)
        assertTrue(out.size() > 1000)
    }

    @Test fun notesBecomeADocumentOfTheirOwn() {
        fun note(page: Int, kind: AnnotKind, marked: String, comment: String, author: String = "") =
            Note(AnnotInfo(AnnotId(page, 1, 0), kind, PRect(0f, 0f, 1f, 1f), comment, author, 0xFFFF00, null, 1f, null, null, 0, false), marked)
        val notes = NotesDocument("Radar <1>", listOf(
            note(0, AnnotKind.HIGHLIGHT, "impuls & tezlik", "Bir\nİki", "Əli"), note(2, AnnotKind.STRIKEOUT, "köhnə", ""), note(2, AnnotKind.TEXT, "", "Qeyd"),
        ), { "Səhifə ${it + 1}" }, { it.name })
        assertEquals(
            "Radar <1>\n\nSəhifə 1\n\n“impuls & tezlik”\n→ Bir\nİki\n(Əli)\n\nSəhifə 3\n\n“köhnə”\n(STRIKEOUT)\n\nQeyd\n(TEXT)\n", notes.text(),
        )
        val file = File.createTempFile("notes", ".docx").apply { deleteOnExit() }
        notes.writeWord(file)
        val word = Word(unpack(file.readBytes()))
        assertEquals(listOf("Radar <1>", "Səhifə 1", "impuls & tezlik", "Bir", "İki", "Əli", "Səhifə 3", "köhnə", "STRIKEOUT", "Qeyd", "TEXT"), word.paragraphs)
        assertEquals(1, word.all("w:strike").size)
    }

    private fun unpack(file: ByteArray) = LinkedHashMap<String, ByteArray>().also { parts ->
        ZipInputStream(ByteArrayInputStream(file)).use { zip -> while (true) parts[(zip.nextEntry ?: break).name] = zip.readBytes() }
    }

    private companion object {
        val PIXEL = solid(0x336699)
    }
}
