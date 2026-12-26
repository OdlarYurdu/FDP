package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.StructuredTextWalker
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.File
import kotlin.math.abs

/** Whatever is written on a page, no letter may end up on top of another one, of a picture or of a drawing. */
class OverlapTest {
    private lateinit var dir: File
    private val open = ArrayList<PdfSession>()

    @get:Rule val engineThread = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                var failure: Throwable? = null
                PdfSession.newThread("engine-test") { failure = runCatching { base.evaluate() }.exceptionOrNull() }.apply { start(); join() }
                failure?.let { throw it }
            }
        }
    }

    @Before fun setUp() { dir = File(TestEnv.tempDir, "o${System.nanoTime()}").apply { mkdirs() } }

    @After fun tearDown() {
        open.forEach { it.close() }
        dir.deleteRecursively()
    }

    private fun session(file: File) = PdfSession.open(file, null, TestEnv.fonts).also { open += it }

    private fun jpeg(): ByteArray {
        val pix = Pixmap(ColorSpace.DeviceRGB, 0, 0, 60, 40, false)
        pix.clear(90)
        return pix.asJPEG(90, false).asByteArray()
    }

    private fun page(body: String, more: (PDFDocument, PDFPage) -> Unit = { _, _ -> }): PdfSession {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply {
            put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) })
            put("XObject", pdf.newDictionary().apply { put("Im", pdf.addImage(Image(jpeg()))) })
        }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, body))
        more(pdf, pdf.loadPage(0) as PDFPage)
        return session(File(dir, "p${System.nanoTime()}.pdf").also { pdf.save(it.path, ""); pdf.destroy() })
    }

    private fun text(x: Int, y: Int, vararg lines: String, size: Int = 12, leading: Int = 14) =
        lines.withIndex().joinToString("\n") { (i, t) -> "BT /F1 $size Tf $x ${y - i * leading} Td ($t) Tj ET" }

    private class Letter(val c: Int, val box: PRect)

    private fun PdfSession.letters(page: Int = 0): List<Letter> {
        val all = ArrayList<Letter>()
        structuredText(page).walk(object : StructuredTextWalker {
            override fun onChar(c: Int, origin: Point, font: Font, size: Float, q: Quad, argb: Int, flags: Int, bidi: Int) { if (c > 32) all += Letter(c, q.toPQuad().bounds) }
            override fun beginTextBlock(bbox: Rect?, flags: Int) = Unit
            override fun endTextBlock() = Unit
            override fun beginLine(bbox: Rect?, wmode: Int, dir: Point) = Unit
            override fun endLine() = Unit
            override fun onImageBlock(bbox: Rect?, transform: Matrix?, image: Image?) = Unit
            override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit
            override fun endStruct() = Unit
            override fun onVector(bbox: Rect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
        })
        return all
    }

    /** How often a letter covers the middle of another one. */
    private fun PdfSession.collisions(page: Int = 0): Int = letters(page).let { all ->
        all.indices.sumOf { i ->
            (i + 1 until all.size).count { k ->
                val a = all[i].box
                val b = all[k].box
                minOf(a.x1, b.x1) - maxOf(a.x0, b.x0) > minOf(a.width, b.width) * 0.45f && minOf(a.y1, b.y1) - maxOf(a.y0, b.y0) > minOf(a.height, b.height) * 0.45f
            }
        }
    }

    private fun PdfSession.lineOf(text: String) = this.text.lines(0).first { text in it.text }
    private fun PdfSession.words(page: Int = 0) = plainText(page).split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** Writes, and says whether there was room for it. Without room nothing may have changed. */
    private fun PdfSession.write(target: EditableText, text: String, o: StyleOverride = StyleOverride()): Boolean {
        val before = words()
        return try { this.text.replace(target, text, o); true } catch (_: NoRoomException) { assertEquals(before, words()); false }
    }

    private fun PdfSession.assertClearOf(box: PRect, what: String) {
        val inside = letters().filter { it.box.inset(1f).intersects(box) }
        assertTrue("$what is covered by ${inside.joinToString("") { String(Character.toChars(it.c)) }}", inside.isEmpty())
    }

    private val more = " and quite a few more words"

    private fun columns() = page(
        text(60, 700, "The left column has lines that", "are about as long as this one", "and the third one goes on so", "until it stops.") + "\n" +
            text(320, 700, "The right column has its own", "lines that nobody should see", "under the letters of the left", "one, not ever."),
    )

    @Test fun aLineWithAnotherSizeStaysInItsColumn() {
        for (size in listOf(11.5f, 12.1f, 9f)) {
            val s = columns()
            val line = s.lineOf("are about")
            s.write(line, line.text.trim() + more, StyleOverride(size = size))
            assertEquals("size $size", 0, s.collisions())
            assertTrue("The right column has its own" in s.plainText(0))
        }
    }

    @Test fun aLineBesideAPictureStaysClearOfIt() {
        val s = page(text(72, 700, "This paragraph has a picture", "right beside it, so there is", "not much room for more text.") + "\nq 150 0 0 120 260 600 cm /Im Do Q")
        val line = s.lineOf("right beside")
        s.write(line, line.text.trim() + more)
        s.assertClearOf(PRect(260f, 122f, 410f, 242f), "the picture")
        assertEquals(0, s.collisions())
    }

    @Test fun aLineStaysWithinItsCell() {
        val s = page("0 G 66 640 180 80 re S 246 640 180 80 re S\n" + text(72, 700, "This cell has a text that", "needs three lines, and the", "next one is empty."))
        val line = s.lineOf("needs three")
        s.write(line, line.text.trim() + more)
        assertTrue(s.letters().all { it.box.x1 < 247f })
        assertEquals(0, s.collisions())
    }

    @Test fun sidewaysTextStopsAtTheNextCell() {
        fun turned(x: Int, y: Int, t: String) = "BT /F1 12 Tf 0 1 -1 0 $x $y Tm ($t) Tj ET"
        val s = page(listOf(turned(100, 100, "First cell"), turned(100, 220, "Second cell"), turned(100, 360, "Third cell"), turned(120, 100, "Below")).joinToString("\n"))
        s.write(s.lineOf("First cell"), "First cell with a lot more in it than before")
        assertEquals(0, s.collisions())
        assertTrue("Second cell" in s.plainText(0))
    }

    @Test fun slantedTextStopsAtTheNextCell() {
        fun turned(x: Int, y: Int, t: String) = "BT /F1 12 Tf 0.9962 0.0872 -0.0872 0.9962 $x $y Tm ($t) Tj ET"
        val s = page(listOf(turned(72, 600, "First cell"), turned(172, 609, "Second cell")).joinToString("\n"))
        s.write(s.lineOf("First cell"), "First cell with a lot more in it than before")
        assertEquals(0, s.collisions())
    }

    @Test fun aParagraphBesideADrawingStaysClearOfIt() {
        // A chart of curves with letters drawn as shapes, as many programs export it.
        val chart = (0..5).joinToString("\n") { i -> "0.2 0.4 0.8 rg ${300 + i * 25} 620 m ${305 + i * 25} ${660 + i * 8} ${315 + i * 25} ${660 + i * 8} ${320 + i * 25} 620 c f" }
        for (whole in listOf(true, false)) {
            val s = page(text(72, 690, "A short note") + "\n$chart")
            val line = s.lineOf("A short")
            s.write(if (whole) s.text.paragraph(line) else line, "A short note that gets much longer now, and goes on for so many words that it would reach over all of the chart beside it, and then on")
            s.assertClearOf(PRect(300f, 122f, 445f, 222f), "the chart")
            assertEquals(0, s.collisions())
        }
    }

    private fun field(pdf: PDFDocument, page: PDFPage, box: Rect) {
        val f = pdf.addIndirect(pdf.newDictionary().apply {
            put("Type", pdf.newName("Annot")); put("Subtype", pdf.newName("Widget")); put("FT", pdf.newName("Tx")); put("T", pdf.newString("name")); put("F", 4)
            put("Rect", box); put("DA", pdf.newString("/Helv 10 Tf 0 g"))
        })
        page.`object`.put("Annots", pdf.newArray().apply { append(f) })
        pdf.trailer.get("Root").put("AcroForm", pdf.newDictionary().apply { put("Fields", pdf.newArray().apply { append(f) }) })
    }

    private fun PdfSession.notes() = pdfPage(0).let { p -> p.`object`.get("Annots").let { a -> List(a.size()) { a.get(it) } }.map { a: PDFObject ->
        val r = a.get("Rect")
        val m = Affine.from(p.transform)
        PRect.bounding(listOf(m.apply(PPoint(r.get(0).asFloat(), r.get(1).asFloat())), m.apply(PPoint(r.get(2).asFloat(), r.get(3).asFloat()))))
    } }

    @Test fun aLabelStaysClearOfTheFieldBesideIt() {
        for (whole in listOf(true, false)) {
            val s = page(text(72, 700, "Your name:")) { pdf, page -> field(pdf, page, Rect(150f, 692f, 350f, 714f)) }
            val line = s.lineOf("Your name")
            s.write(if (whole) s.text.paragraph(line) else line, "Your name as it is printed in your passport, with all of its letters and all of its parts:")
            s.assertClearOf(s.notes().single(), "the field")
        }
    }

    /** What is not understood must be left alone, but it is still in the way. */
    @Test fun picturesOnUnclearPagesAreNotCovered() {
        val s = page("q 0.9 g 0 0 595 842 re W f Q\n" + text(72, 700, "The only paragraph here is", "followed by a picture.") + "\nq 300 0 0 120 72 555 cm /Im Do Q")
        val line = s.lineOf("The only")
        s.write(s.text.paragraph(line), s.text.paragraph(line).text + " It gets so many more words that it has to become longer.".repeat(6))
        s.assertClearOf(PRect(72f, 167f, 372f, 287f), "the picture")
    }

    @Test fun marksStayOnTheirWords() {
        val s = page(text(72, 700, "Some words come first in here", "and then one that is important", "for whoever reads this."))
        s.annotations.addMarkup(0, AnnotKind.HIGHLIGHT, s.search(0, "important", SearchOptions()).single().quads, AnnotStyle())
        val p = s.text.paragraph(s.lineOf("Some words"))
        s.write(p, p.text.replace("come first", "that were not there before now come first"))
        val word = s.search(0, "important", SearchOptions()).single().quads.single().bounds
        val mark = s.annotations.list(0).single().rect
        assertTrue("$mark is not over $word", abs(mark.centerX - word.centerX) < 3 && abs(mark.width - word.width) < 10 && abs(mark.centerY - word.centerY) < 4)
    }

    @Test fun lettersThatRunFromRightToLeftAreRefused() {
        val s = page(text(72, 700, "Hello there"))
        val before = s.words()
        assertThrows(UnsupportedGlyphException::class.java) { s.text.replace(s.lineOf("Hello"), "Hello \u05E9\u05DC\u05D5\u05DD") }
        assertEquals(before, s.words())
    }

    /** A full page with something of every kind below the text, however it is turned and cut. */
    @Test fun aPageThatGrowsKeepsEverythingBelow() {
        for (turn in listOf(0, 90, 180, 270)) for (cut in listOf(false, true)) {
            val name = "turned by $turn, cut $cut"
            // The words are written so that they stand upright on the turned page.
            val w = if (turn % 180 == 0) 595 else 842
            val h = if (turn % 180 == 0) 842 else 595
            val m = when (turn) { 0 -> "1 0 0 1 0 0"; 90 -> "0 1 -1 0 595 0"; 180 -> "-1 0 0 -1 595 842"; else -> "0 -1 1 0 0 842" }
            val rows = (h - 260) / 14
            val body = "q $m cm\n" + text(72, h - 80, "The first paragraph stands here", "and has two lines.") + "\n" +
                (0 until rows).joinToString("\n") { "BT /F1 12 Tf 72 ${h - 130 - it * 14} Td (Row number $it of the page) Tj ET" } + "\nq 60 0 0 40 72 60 cm /Im Do Q\nBT /F1 9 Tf ${w / 2} 36 Td (17) Tj ET\nQ"
            val s = page(body) { pdf, p ->
                p.`object`.put("Rotate", turn)
                if (cut) p.`object`.put("CropBox", pdf.newArray().apply { listOf(20f, 30f, 580f, 820f).forEach(::push) })
            }
            s.annotations.addMarkup(0, AnnotKind.HIGHLIGHT, s.search(0, "Row number 5 ", SearchOptions()).single().quads, AnnotStyle())
            val old = s.pageSize(0)
            val before = s.words()
            fun gap() = s.annotations.list(0).single().rect.y0 - s.search(0, "Row number 5 ", SearchOptions()).single().quads.single().bounds.y0
            val g = gap()
            val p = s.text.paragraph(s.lineOf("The first"))
            assertTrue(name, s.write(p, p.text + " It goes on and on with more words than there is room for.".repeat(9)))
            val now = s.pageSize(0)
            assertTrue("$name: $now is not taller than $old", now.height > old.height + 20 && abs(now.width - old.width) < 0.5f)
            assertEquals(name, 0, s.collisions())
            assertEquals(name, before.filter { it in setOf("Row", "17", "number") }, s.words().filter { it in setOf("Row", "17", "number") })
            assertTrue(name, s.letters().all { it.box.x0 >= now.x0 - 1 && it.box.x1 <= now.x1 + 1 && it.box.y0 >= now.y0 - 1 && it.box.y1 <= now.y1 + 1 })
            assertEquals("$name: the mark", g, gap(), 0.5f)
            val out = File(dir, "grown$turn$cut.pdf")
            s.saver.save(out, Encryption.Keep)
            val again = session(out)
            assertEquals(name, now.height, again.pageSize(0).height, 0.5f)
            assertEquals(name, s.words(), again.words())
            s.undo()
            assertEquals(name, before, s.words())
            assertEquals(name, old.height, s.pageSize(0).height, 0.1f)
        }
    }

    /** A coloured band at the lower end of a page, with whatever stands on it, belongs to the end of the page. */
    @Test fun theBandAtTheEndGoesDownWithThePage() {
        for (ground in listOf(false, true)) {
            val band = "0.2 0.4 0.8 rg 0 0 595 60 re f 0.9 0.3 0.1 rg 0 60 595 2 re f 0 g\nq 80 0 0 30 500 0 cm /Im Do Q"
            val s = page((if (ground) "0.9 1 0.9 rg 0 0 595 842 re f\n" else "") + band + "\n" + text(60, 780, "The first paragraph is the one that grows") + "\n" +
                (0 until 47).joinToString("\n") { text(60, 752 - it * 14, "Row number $it of the page") } + "\n" + text(60, 46, "The name of the company", "and the street it is in", "and its number", size = 9, leading = 11) + "\n" + text(300, 16, "Page seven"))
            fun of(kind: PageContent.Kind) = PageContent(s.pdfPage(0)).pieces { true }.filter { it.kind == kind }.map { it.box }
            fun gaps() = (listOf("The name", "and the street", "and its").map { s.lineOf(it).rect.y0 } + of(PageContent.Kind.PICTURE).single().y0 + s.lineOf("Page seven").rect.y0).map { it - s.pageSize(0).y1 }
            val before = gaps()
            val old = s.pageSize(0)
            val target = s.text.paragraph(s.lineOf("The first"))
            assertTrue(s.write(target, target.text.trimEnd() + " It goes on and on with more words than there is room for.".repeat(8)))
            val end = s.pageSize(0).y1
            assertTrue("$end", end > old.y1 + 20f)
            val drawn = s.drawn()
            assertEquals(if (ground) 3 else 2, drawn.size)
            if (ground) assertEquals(end, drawn[0].height, 0.5f)
            val (blue, red) = drawn.takeLast(2)
            assertEquals(60f, blue.height, 0.1f)
            assertEquals(end, blue.y1, 0.5f)
            assertEquals(2f, red.height, 0.1f)
            assertEquals(blue.y0, red.y1, 0.5f)
            before.zip(gaps()) { a, b -> assertEquals(a, b, 0.5f) }
            assertEquals(30f, of(PageContent.Kind.PICTURE).single().height, 0.1f)
            assertTrue(s.lineOf("Row number 46").rect.y1 < red.y0 + 1f)
            assertEquals(0, s.collisions())
        }
    }

    /** What was cut off a page must not come back into sight when the page gets longer. */
    @Test fun whatWasCutOffStaysHidden() {
        val s = page(text(72, 700, "The visible paragraph stands", "at the end of what one sees.") + "\n" + text(72, 640, "Cut off long ago")) { pdf, p ->
            p.`object`.put("CropBox", pdf.newArray().apply { listOf(0f, 670f, 595f, 842f).forEach(::push) })
        }
        val p = s.text.paragraph(s.lineOf("The visible"))
        s.write(p, p.text + " It gets a good deal longer than it was before.".repeat(5))
        val now = s.pageSize(0)
        assertFalse(s.letters().any { it.box.intersects(now) && String(Character.toChars(it.c)) == "C" })
        assertEquals(0, s.collisions())
    }

    /** Every paragraph and every line of real documents, with more words, a word without end, and other sizes. */
    private fun sweep(file: String, page: Int) {
        val count = session(TestEnv.sample(file)).run { text.lines(page).size }
        var written = 0
        for (i in 0 until count step 3) for (way in 0..3) {
            val s = session(TestEnv.sample(file))
            val line = s.text.lines(page)[i]
            val before = s.collisions(page)
            val old = s.words(page)
            val target = if (way == 1 && line.canEditParagraph) s.text.paragraph(line) else line
            val new = when (way) { 2 -> target.text.trimEnd() + " " + "x".repeat(60); else -> target.text.trimEnd() + " and some more words".repeat(2) }
            val size = when (way) { 3 -> StyleOverride(size = line.style.size * if (i % 2 == 0) 1.4f else 0.95f); else -> StyleOverride() }
            try { s.text.replace(target, new, size); written++ } catch (_: NoRoomException) { assertEquals(old, s.words(page)) } catch (_: UnsupportedGlyphException) { }
            val after = s.collisions(page)
            assertTrue("$file, line $i, way $way, ${line.text}: $after > $before", after <= before)
            val bounds = s.pageSize(page)
            assertTrue("$file, line $i, way $way: outside", s.letters(page).all { it.box.x1 <= bounds.x1 + 2 && it.box.y1 <= bounds.y1 + 2 })
            s.close(); open.remove(s)
        }
        assertTrue(written > 0)
    }

    @Test fun nothingOverlapsInAvionika() = sweep("avionika.pdf", 1)
    @Test fun nothingOverlapsInLatex() = sweep("latex.pdf", 0)

    private fun dot(x: Float, y: Float, r: Float = 2f) = (r * 0.55f).let { k -> "$x ${y + r} m ${x + k} ${y + r} ${x + r} ${y + k} ${x + r} $y c ${x + r} ${y - k} ${x + k} ${y - r} $x ${y - r} c ${x - k} ${y - r} ${x - r} ${y - k} ${x - r} $y c ${x - r} ${y + k} ${x - k} ${y + r} $x ${y + r} c f" }

    /** Browsers draw the dots of a list. When a point gets longer, those below go down with their text. */
    @Test fun drawnDotsStayWithTheirPoints() {
        val s = page(text(90, 700, "The first point of a list, which is long enough to", "go on in a second line.") + "\n" + dot(80f, 704f) + "\n" +
            text(90, 672, "The second point is short.") + "\n" + dot(80f, 676f) + "\n" +
            text(90, 658, "The third one goes on in a line of its own, and that", "is the end of it.") + "\n72 658 6 6 re f\n" + text(90, 616, "No point, only text."))
        fun dots() = PageContent(s.pdfPage(0)).pieces { true }.filter { it.kind == PageContent.Kind.PATH }.map { it.box.centerY }.sorted()
        fun starts() = listOf("The first", "The second", "The third").map { start -> s.text.lines(0).first { it.text.startsWith(start) }.rect.centerY }
        val gaps = dots().zip(starts()) { a, b -> a - b }
        val before = starts()
        val target = s.text.paragraph(s.text.lines(0).first { "second line" in it.text })
        s.text.replace(target, target.text.trimEnd() + " And now it has so much more to tell that it needs two more lines, or even three of them, for all that.")
        assertTrue("${starts()} $before", starts()[1] > before[1] + 20f && starts()[2] > before[2] + 20f)
        assertEquals(3, dots().size)
        dots().zip(starts()) { a, b -> a - b }.zip(gaps).forEach { (now, was) -> assertEquals(was, now, 0.6f) }
    }

    /** Names under a letter are often moved to the right with blanks, and the small letters of a formula stand lower than their line. */
    @Test fun allThatIsPrintedBelowGoesDownTogether() {
        val name = " ".repeat(70) + "Name and title"
        val formula = "BT /F1 12 Tf 60 586 Td (The value of x) Tj /F1 8 Tf 0 -3 Td 80 0 Td (i) Tj /F1 12 Tf 3 3 Td ( is the greatest) Tj ET"
        val s = page(text(60, 700, "The first paragraph of this letter has", "two lines, and it gets longer.") + "\n" + text(60, 658, "With best regards,") + "\n" + text(60, 634, name) + "\n" + text(60, 610, "${" ".repeat(12)}and one more line") + "\n" + formula)
        fun places() = s.letters().filter { it.box.y0 > s.lineOf("With best").rect.y0 - 1f }
        val before = places()
        val target = s.text.paragraph(s.lineOf("The first"))
        assertTrue(s.write(target, target.text.trimEnd() + " It goes on with more words than there is room for in these two lines, so that it needs some more."))
        val now = places()
        assertEquals(before.map { it.c }, now.map { it.c })
        val down = now[0].box.y0 - before[0].box.y0
        assertTrue("$down", down > 13f)
        now.zip(before) { a, b -> assertEquals(String(Character.toChars(a.c)), down, a.box.y0 - b.box.y0, 0.1f) }
        assertEquals(0, s.collisions())
    }

    /** The points of a list keep their order, also those that are moved in and do not stand right under each other. */
    @Test fun thePointsOfAListKeepTheirOrder() {
        val s = page(text(60, 700, "1.") + "\n" + text(80, 700, "This") + "\n" + text(80, 686, "a.") + "\n" + text(100, 686, "Is a list") + "\n" + text(110, 672, "i.") + "\n" + text(130, 672, "with levels") + "\n" +
            "0.5 w 130 610 380 54 re S\n" + text(135, 650, "A table in between") + "\n" + text(110, 590, "ii.") + "\n" + text(130, 590, "and more") + "\n" + text(60, 576, "2.") + "\n" + text(80, 576, "foo") + "\n" + text(80, 540, "The end"))
        val all = listOf("This", "Is a list", "with levels", "A table", "and more", "foo", "The end")
        fun places() = all.map { s.lineOf(it).rect.y0 }
        val before = places()
        val target = s.text.paragraph(s.lineOf("This"))
        assertTrue(s.write(target, target.text.trimEnd() + " goes on and on, and nobody knows when it is going to end.".repeat(4)))
        val now = places()
        assertEquals("$now", now.sorted(), now)
        assertTrue("$now", now[1] - before[1] > 20f)
        for (i in 2..5) assertEquals(all[i], now[1] - before[1], now[i] - before[i], 0.5f)
        // The numbers of the points stay beside their words.
        for ((words, x) in listOf("Is a list" to 80f, "with levels" to 110f, "and more" to 110f, "foo" to 60f)) {
            val line = s.lineOf(words).rect
            assertTrue(words, s.letters().any { it.box.x0 in x - 1f..x + 4f && it.box.centerY in line.y0..line.y1 })
        }
        assertEquals(0, s.collisions())
    }

    /** Some pages have the signs of a list after its words, or all of them first. */
    @Test fun aPointOfAListIsAParagraphWhereverItsSignIs() {
        val words = listOf("Point one" to 700, "Point two is so long that it goes on" to 686, "in the line below" to 672, "Point three" to 658, "Point four" to 644)
        val signs = words.filter { "Point" in it.first }.map { (_, y) -> text(60, y, "-") }
        val after = words.flatMap { (word, y) -> listOfNotNull(text(80, y, word), text(60, y, "-").takeIf { "Point" in word }) }
        for (all in listOf(after, signs + words.map { (word, y) -> text(80, y, word) }, words.map { (word, y) -> text(80, y, word) } + signs)) {
            val s = page(all.joinToString("\n"))
            assertFalse(s.lineOf("Point three").canEditParagraph)
            assertFalse(s.lineOf("Point four").canEditParagraph)
            val target = s.text.paragraph(s.lineOf("in the line"))
            assertTrue(target.text, target.text.startsWith("Point two") && target.text.trimEnd().endsWith("below"))
            assertTrue(s.write(target, target.text.trimEnd() + ", and then goes on and on until nobody knows any more when it is going to end, or whether it ever will"))
            val letters = s.letters()
            for (word in listOf("Point one", "Point two", "Point three", "Point four")) {
                val line = s.lineOf(word).rect
                assertTrue(word, letters.any { it.c == '-'.code && it.box.x0 < 70f && it.box.centerY in line.y0..line.y1 })
            }
            assertEquals(0, s.collisions())
            s.close()
        }
    }

    /** Lines that stand close under each other are still two cells when a line of the table is between them. */
    @Test fun theCellsOfATableAreNoParagraph() {
        for (hasLines in listOf(true, false)) {
            val lines = listOf(714, 698, 682, 666).joinToString("\n") { "54 $it 160 0.5 re f" }.takeIf { hasLines }.orEmpty()
            val s = page(text(60, 702, "The name of the house") + "\n" + text(60, 686, "The street that it is in") + "\n" + text(60, 670, "The town") + "\n" + lines)
            assertEquals(!hasLines, s.lineOf("The street").canEditParagraph)
            if (hasLines) {
                fun aboveTheEnd(word: String) = s.lineOf(word).rect.let { r -> s.drawn().filter { it.height < 1f && it.y0 > r.y0 + 8f }.minOf { it.y0 } - r.y0 }
                val before = listOf("The street", "The town").map(::aboveTheEnd)
                val target = s.lineOf("The name")
                assertTrue(s.write(target, "The name of the house, and all the others that it has had over the years"))
                listOf("The street", "The town").map(::aboveTheEnd).zip(before) { a, b -> assertEquals(b, a, 0.1f) }
                assertEquals(0, s.collisions())
            }
            s.close()
        }
    }

    /** The text of a cell stays between the lines of the table, on whichever side it stands. */
    @Test fun theTextOfACellStaysBetweenItsLines() {
        val rows = listOf(700, 684, 668, 652)
        val lines = (listOf(712) + rows.map { it - 4 }).joinToString("\n") { "54 $it 306 0.5 re f" } + "\n" + listOf(54, 160, 260, 360).joinToString("\n") { "$it 648 0.5 64 re f" }
        // Helvetica: a digit is 6.67 wide. The last line ends where the first column of signs does, by chance.
        val s = page(rows.mapIndexed { i, y -> text(60, y, "Row $i") + "\n" + text(166, y, "$") + "\n" + "BT /F1 12 Tf ${"%.2f".format(java.util.Locale.ROOT, 354 - 6.674f * (i + 1))} $y Td (${"1234".take(i + 1)}) Tj ET" }.joinToString("\n") + "\n" + lines + "\n" +
            "BT /F1 12 Tf ${"%.2f".format(java.util.Locale.ROOT, 172.674f - 54.696f)} 600 Td (by chance) Tj ET")
        val chance = s.lineOf("by chance")
        val sign = s.text.lines(0).first { it.text.trim() == "$" }
        assertEquals(sign.rect.x1, chance.rect.x1, 0.2f)
        assertTrue(s.write(sign, "$ that are many more than anybody has ever seen in one place"))
        val number = s.text.lines(0).first { it.text.trim() == "123" }
        assertTrue(s.write(number, "123 and many more that nobody has ever seen in one place"))
        for (l in s.letters()) for (x in listOf(54f, 160f, 260f, 360f)) if (l.box.y0 < 842f - 648f) assertFalse("${String(Character.toChars(l.c))} ${l.box}", l.box.x0 < x - 0.3f && l.box.x1 > x + 0.8f)
        // The signs begin at the left and the numbers end at the right.
        assertEquals(166f, s.letters().first { it.c == '$'.code }.box.x0, 1f)
        assertEquals(0, s.collisions())
    }

    /** The place of every point of the paths of a page, and how thick they are drawn. */
    private fun PdfSession.strokes(): List<Pair<Float, List<Float>>> {
        val all = ArrayList<Pair<Float, List<Float>>>()
        val device = object : QuietDevice() {
            override fun strokePath(path: com.artifex.mupdf.fitz.Path, stroke: com.artifex.mupdf.fitz.StrokeState, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
                val rows = ArrayList<Float>()
                fun add(x: Float, y: Float) { rows += x * ctm.b + y * ctm.d + ctm.f }
                path.walk(object : com.artifex.mupdf.fitz.PathWalker {
                    override fun moveTo(x: Float, y: Float) = add(x, y)
                    override fun lineTo(x: Float, y: Float) = add(x, y)
                    override fun curveTo(cx1: Float, cy1: Float, cx2: Float, cy2: Float, ex: Float, ey: Float) { add(cx1, cy1); add(cx2, cy2); add(ex, ey) }
                    override fun closePath() = Unit
                })
                all += stroke.lineWidth * kotlin.math.hypot(ctm.c, ctm.d) to rows.sorted()
            }
        }
        page(0).runPageContents(device, Matrix(), null)
        device.close()
        device.destroy()
        return all
    }

    /** Cells drawn as frames, with sharp and with round corners, on pages of every kind: they get longer, but their lines no thicker. */
    @Test fun theLinesOfFramesStayThin() {
        // The round corners at the lower end begin beside the letters.
        val round = "56 730 m 56 733.3 58.7 736 62 736 c 454 736 l 457.3 736 460 733.3 460 730 c 460 722 l 460 718.7 457.3 716 454 716 c 62 716 l 58.7 716 56 718.7 56 722 c h"
        val cells = listOf(56 to 676, 206 to 676, 356 to 676, 56 to 656, 206 to 656, 356 to 656).joinToString("\n") { (x, y) -> "$x $y 150 20 re S" }
        for (paint in listOf("S", "B", "b*")) for (turn in listOf("1 0 0 1 0 0", "0.5 0 0 0.5 0 0", "1 0 0 -1 0 842")) {
            val size = turn.substringBefore(' ').toFloat()
            // The same places, whatever the numbers are counted in.
            fun placed(path: String) = Regex("(-?[\\d.]+) (-?[\\d.]+)(?= )").replace(path) { m ->
                val (x, y) = m.destructured
                "${x.toFloat() / size} ${if ("-1" in turn) 842 - y.toFloat() else y.toFloat() / size}"
            }
            val boxes = cells.lines().joinToString("\n") { row -> val (x, y, w, h) = row.split(" ").take(4).map { it.toFloat() }; "${x / size} ${if ("-1" in turn) 842 - y else y / size} ${w / size} ${if ("-1" in turn) -h else h / size} re S" }
            val s = page("q $turn cm 1 1 0.8 rg ${1 / size} w ${placed(round)} $paint\n$boxes Q\n" + text(66, 722, "A round frame", size = 10) + "\n" +
                listOf("One" to 60, "Two" to 210, "Three" to 360).joinToString("\n") { (t, x) -> text(x, 682, t, size = 10) + "\n" + text(x, 662, "Below $t", size = 10) } + "\n" + text(60, 600, "The end", size = 10))
            for (word in listOf("A round frame", "Two")) {
                val before = s.strokes()
                assertEquals(7, before.size)
                val line = s.text.lines(0).first { it.text.trim() == word }
                assertTrue(s.write(line, "$word and many more words than there were. ".repeat(9)))
                val after = s.strokes()
                before.zip(after) { (old, a), (new, b) ->
                    assertEquals("$word $paint $turn", 1f, old, 0.01f)
                    assertEquals("$word $paint $turn", 1f, new, 0.01f)
                    // The points of a corner stay as they are to each other.
                    for (i in 1 until a.size / 2) { assertEquals(a[i] - a[0], b[i] - b[0], 0.02f); assertEquals(a[a.lastIndex] - a[a.lastIndex - i], b[b.lastIndex] - b[b.lastIndex - i], 0.02f) }
                }
                val grown = before.zip(after).count { (a, b) -> b.second.last() - b.second.first() > a.second.last() - a.second.first() + 20f }
                assertEquals("$word $paint $turn", if (word == "Two") 3 else 1, grown)
                assertEquals(0, s.collisions())
                for (l in s.letters()) assertTrue("${String(Character.toChars(l.c))} ${l.box}", after.none { (_, rows) -> listOf(rows.first(), rows.last()).any { y -> y > l.box.y0 + 3f && y < l.box.y1 - 4f } })
            }
        }
    }

    /** A price in a cell stays at its right end and as large as it is, and what is in the middle stays there. */
    @Test fun textsKeepTheirPlaceInACell() {
        // Helvetica: 7.90 is 23.35 wide at this size, Yes is 20.68.
        val cells = listOf(700, 684, 668).joinToString("\n") { y -> "56 $y 200 16 re S 256 $y 80 16 re S 336 $y 80 16 re S" }
        val s = page("$cells\n" + listOf("One" to 704, "Another" to 688, "Three" to 672).joinToString("\n") { (t, y) -> text(60, y, t) + "\nBT /F1 12 Tf 309.65 $y Td (7.90) Tj ET\nBT /F1 12 Tf 365.66 $y Td (Yes) Tj ET" })
        fun PRect.isIn(x0: Float, x1: Float) = this.x0 > x0 && this.x1 < x1
        for (new in listOf("17.90", "1 250.00", "9")) {
            val line = s.text.lines(0).filter { it.rect.isIn(256f, 336f) }.sortedBy { it.rect.y0 }[1]
            assertTrue(s.write(line, new))
            val now = s.text.lines(0).filter { it.rect.isIn(256f, 336f) }.sortedBy { it.rect.y0 }[1]
            assertEquals(new, now.text.trim())
            assertEquals(new, 333f, now.rect.x1, 0.3f)
            assertEquals(new, 12f, now.style.size, 0.05f)
        }
        for (new in listOf("Maybe", "No")) {
            val line = s.text.lines(0).filter { it.rect.isIn(336f, 416f) }.sortedBy { it.rect.y0 }[1]
            assertTrue(s.write(line, new))
            val now = s.text.lines(0).filter { it.rect.isIn(336f, 416f) }.sortedBy { it.rect.y0 }[1]
            assertEquals(new, now.text.trim())
            assertEquals(new, 376f, now.rect.centerX, 0.6f)
        }
        // What begins at the left goes on from there.
        assertTrue(s.write(s.lineOf("Another"), "Another one"))
        assertEquals(60f, s.lineOf("Another one").rect.x0, 1f)
        assertEquals(0, s.collisions())
    }

    /** How long the lines in the other cells are shows where a paragraph ends. */
    @Test fun paragraphsOfACellStayApart() {
        val cells = listOf(700, 640).joinToString("\n") { "50 $it 320 60 re S" }
        val s = page("$cells\n" + text(56, 746, "A line of the first cell that goes on nearly to the other side", "and ends there.") + "\n" + text(56, 686, "The goods will be sent back at no cost to you.", "However, when no fault has been found with them it", "should be yours to pay."))
        assertEquals("The goods will be sent back at no cost to you.", s.text.paragraph(s.lineOf("The goods")).text.trim())
        assertEquals("However, when no fault has been found with them it should be yours to pay.", s.text.paragraph(s.lineOf("However")).text.trim())
        assertEquals("A line of the first cell that goes on nearly to the other side and ends there.", s.text.paragraph(s.lineOf("A line")).text.trim())
    }

    /** A text beside a picture stays one text on a page with a frame around it, and in a cell. */
    @Test fun textBesideAPictureStaysTogether() {
        val beside = listOf("This text stands beside a picture", "and is as wide as that lets it be,", "so all of its lines end long before", "the others do, as they have to.")
        val wide = listOf("This one has all the width of the page for itself, and its lines go on to the end of it, as", "those of most texts do.")
        val picture = "0.5 g 300 560 200 100 re f 0 g"
        val framed = page("20 20 555 802 re S $picture\n" + text(40, 640, *beside.toTypedArray()) + "\n" + text(40, 500, *wide.toTypedArray()))
        assertEquals(beside.joinToString(" "), framed.text.paragraph(framed.lineOf("and is as wide")).text.trim())
        val cells = page("20 540 555 130 re S 20 440 555 100 re S $picture\n" + text(40, 640, *beside.toTypedArray()) + "\n" + text(40, 500, *wide.toTypedArray()))
        assertEquals(beside.joinToString(" "), cells.text.paragraph(cells.lineOf("and is as wide")).text.trim())
    }

    /** The numbers of lines, printed after the text or before it, do not take it apart. */
    @Test fun numbersOfLinesLeaveTheTextTogether() {
        val rows = listOf("The first line of a text that is so long that", "there are some more of them, and in front", "of every one there is a number of its own")
        val s = page(text(90, 700, *rows.toTypedArray()) + "\n" + rows.indices.joinToString("\n") { text(66, 700 - it * 14, "${it + 1}") })
        assertEquals(rows.joinToString(" "), s.text.paragraph(s.lineOf("there are some")).text.trim())
    }

    /** What stands on the band at the end of the page goes down as far as the text above needs, when the page gets a little longer. */
    @Test fun whatStandsOnTheBandMakesRoom() {
        val filled = (0 until 34).joinToString("\n") { text(60, 790 - it * 18, "Row $it of the page") }
        val s = page("0.8 0.9 1 rg 0 0 595 150 re f 0 g\n$filled\n" + text(60, 160, "The last paragraph above the band") + "\n" + text(60, 122, "Call us any time") + "\n" + text(60, 50, "Page one"))
        for (n in 3..12) {
            val target = s.text.paragraph(s.lineOf("The last paragraph"))
            assertTrue(s.write(target, target.text.trimEnd() + " and so on, with a good many more words than there were in it before.".repeat(n)))
            assertEquals("$n", 0, s.collisions())
            val end = s.text.lines(0).filter { it.rect.y0 < s.lineOf("Call us").rect.y0 }.maxOf { it.rect.y1 }
            assertTrue("$n: $end ${s.lineOf("Call us").rect}", s.lineOf("Call us").rect.y0 > end - 4f)
            assertTrue("$n", s.lineOf("Page one").rect.y0 > s.lineOf("Call us").rect.y1)
            s.undo()
        }
    }

    /** Two cells can stand so close to each other that their texts look like one line, with lines or with frames around them. */
    @Test fun everyCellIsATextOfItsOwn() {
        val lines = "56 700 200 0.5 re f 56 684 200 0.5 re f 56 684 0.5 16 re f 117.5 684 0.5 16 re f 256 684 0.5 16 re f"
        val frames = "56 684 61.5 16 re S 117.5 684 138.5 16 re S"
        for (drawn in listOf(lines, frames)) {
            // Helvetica: the first word ends at 115.3.
            val s = page(drawn + "\n" + text(60, 688, "November") + "\n" + text(120, 688, "December") + "\n" + text(60, 640, "Press") + "\n" + text(97, 640, "OK") + "\n95 637 21 13 re S\n" + text(119, 640, "to go on") +
                "\n108.6 540 0.5 120 re f q 1 g 56 580 200 20 re B Q\n" + text(60, 586, "This box hides a line"))
            val all = s.text.lines(0).map { it.text.trim() }
            assertTrue("$all", "November" in all && "December" in all)
            // A frame around a word in a sentence is no cell, and neither is what a line behind the text parts.
            assertTrue("$all", "Press OK to go on" in all)
            assertTrue("$all", "This box hides a line" in all)
            assertTrue(s.write(s.lineOf("November"), "November and all the others"))
            assertTrue(s.letters().filter { it.box.x0 < 117f && it.box.y0 < 190f }.all { it.box.x1 < 118f })
            assertEquals(0, s.collisions())
            assertTrue("December" in s.text.lines(0).map { it.text.trim() })
        }
    }

    /** What limits a drawing goes down with it, with the lines right at its edge, and what it cuts off stays out of sight. */
    @Test fun whatACutDrawingHidesStaysHidden() {
        val s = page(text(60, 760, "The first paragraph is the one that grows") + "\nq 90 600.3 300.1 100.7 re W n 0.7 w 90 701.0001 m 391 701.0001 l S 90 650 m 391 650 l S 90 600.2999 m 391 600.2999 l S 100 560 80 30 re f 100 720 80 30 re f Q\n" +
            text(60, 580, "What stands below"))
        val before = s.drawn()
        val end = s.lineOf("What stands").rect.y0
        val target = s.text.paragraph(s.lineOf("The first"))
        assertTrue(s.write(target, target.text.trimEnd() + " It goes on and on, and nobody knows when it is going to end.".repeat(5)))
        val down = s.lineOf("What stands").rect.y0 - end
        assertTrue("$down", down > 10f)
        val now = s.drawn()
        assertEquals(before.size, now.size)
        now.zip(before) { a, b ->
            assertEquals("$a $b", b.height > -0.01f, a.height > -0.01f)
            if (b.height > -0.01f) assertEquals("$a $b", down, a.y0 - b.y0, 0.1f)
        }
    }

    /** Word fills an empty field with blanks of another kind, and they can reach into the next cell. */
    @Test fun blanksOfFieldsAreNoLetters() {
        val s = page(text(60, 700, "Name:~~~~~~~~~~~~") + "\n150 690 0.5 24 re f 55 690 300 0.5 re f\n" + text(155, 700, "Mister")) { pdf, p ->
            val map = "/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CMapType 2 def 1 begincodespacerange <00> <ff> endcodespacerange 1 beginbfchar <7e> <2002> endbfchar endcmap end end"
            p.`object`.get("Resources").get("Font").get("F1").put("ToUnicode", pdf.addStream(map))
        }
        val line = s.lineOf("Name:")
        assertEquals("Name:", line.text.trimEnd())
        assertTrue(s.write(s.text.paragraph(line), "Name: and all the others that it has"))
        val name = s.letters().filter { it.c != '~'.code && it.box.x0 < 150f }
        assertTrue(name.size > 20)
        assertTrue("${name.maxOf { it.box.x1 }}", name.all { it.box.x1 < 150f })
        assertEquals(0, s.collisions())
    }

    private fun PdfSession.drawn() = PageContent(pdfPage(0)).pieces { true }.filter { it.kind == PageContent.Kind.PATH }.map { it.box }

    /** Tables are often drawn with thin rectangles, which can begin where the letters above them have not ended yet. */
    @Test fun theLinesOfATableStayThin() {
        for (gap in listOf(1.2f, 2f, 2.3f, 2.6f, 4f)) {
            val rows = 5
            fun y(row: Int) = 700f - row * 16
            // Every cell has a line below it and one on its left, and the letters stand [gap] above the line.
            val body = (0 until rows).joinToString("\n") { r ->
                listOf(60 to 40, 100 to 380, 480 to 50).withIndex().joinToString("\n") { (c, cell) ->
                    val (x, w) = cell
                    text(x + 5, 0, listOf("$r.", "Question number $r of the exam", "10 bal")[c]).replace(" 0 Td", " ${y(r) + gap} Td") + "\n$x ${y(r) - 0.75f} $w 0.75 re f\n$x ${y(r) - 0.75f} 0.75 16 re f"
                }
            } + "\n" + text(60, 616, "Signed by")
            for (cell in listOf("10 bal", "Question number 0")) {
                val s = page(body)
                val before = s.drawn()
                val end = s.lineOf("Signed by").rect.y0
                val target = s.text.paragraph(s.lineOf(cell))
                assertTrue(s.write(target, target.text.trimEnd() + " and a good many more words than there were before, so that this cell needs more lines than it has"))
                val now = s.drawn()
                val name = "$cell, $gap"
                assertEquals(name, before.count { it.height < 1f }, now.count { it.height < 1f })
                val lines = now.filter { it.height < 1f }.map { it.y0 }.distinct().sorted()
                val old = before.filter { it.height < 1f }.map { it.y0 }.distinct().sorted()
                assertEquals("$name: $lines", rows, lines.size)
                val down = lines[0] - old[0]
                assertTrue("$name: $down", down > 12f)
                lines.zip(old) { a, b -> assertEquals(name, down, a - b, 0.1f) }
                // The lines between the cells of the first row reach the one below it.
                assertEquals(name, 3, now.count { it.width < 1f && abs(it.y1 - lines[0]) < 1f && it.height > 16f + down - 1f })
                assertTrue(name, s.lineOf("Signed by").rect.y0 > end + 5f)
                assertEquals(name, 0, s.collisions())
            }
        }
    }

    /** A frame that ends close under the letters goes around the new lines, too. */
    @Test fun aTightFrameGrowsWithItsText() {
        for (gap in listOf(1f, 2f, 3f, 8f)) {
            val s = page(text(60, 700, "A heading in a frame") + "\n0.5 w 55 ${700f - gap} 480 ${14f + gap} re S\n" + text(60, 640, "What follows it"))
            val target = s.text.paragraph(s.lineOf("A heading"))
            assertTrue(s.write(target, target.text.trimEnd() + " that is so long now that it does not fit into a line any more, and so it goes on in a second one"))
            val heading = s.text.paragraph(s.lineOf("A heading")).rect
            val frame = s.drawn().single()
            assertTrue("$gap: $frame around $heading", heading.height > 24f && frame.y1 > heading.y1 - 3f && frame.y0 < heading.y0 + 3f)
            assertTrue("$gap", s.lineOf("What follows").rect.y0 > frame.y1)
        }
    }

    /** The frame around the text that is being changed goes around all of it, also around the lines that stay as they are. */
    @Test fun theFrameGoesAroundTheWholeParagraph() {
        val lines = arrayOf("The first line of a paragraph is the longest of all of them here", "and the second is shorter than that", "with a third one, which is of medium length", "and an end.")
        fun check(name: String, whole: Boolean = true, change: (String) -> String) {
            val s = page(text(72, 700, *lines) + "\n" + text(72, 600, "Another paragraph below it"))
            val line = s.text.lines(0).first { "second" in it.text }
            val target = if (whole) s.text.paragraph(line) else line
            s.text.replace(target, change(target.text.trimEnd()))
            val now = s.text.lines(0).first { (if (whole) "The first" else "and the") in it.text }.let { if (whole) s.text.paragraph(it) else it }.rect
            val frame = s.text.written!!
            for ((a, b) in listOf(now.x0 to frame.x0, now.y0 to frame.y0, now.x1 to frame.x1, now.y1 to frame.y1)) assertEquals("$name: $now $frame", a, b, 3f)
        }
        check("added") { "$it Of it." }
        check("more lines") { "$it Of it, or so it seems, because there are some more words that have to go somewhere." }
        check("taken away") { it.removeSuffix(" and an end.") }
        check("in the middle") { it.replace("shorter", "short") }
        check("the same length") { it.replace("medium", "middle") }
        check("a line", whole = false) { it.replace("shorter than", "as short as") }
        check("the end of a line", whole = false) { it.removeSuffix(" than that") }
        val s = page(text(72, 700, *lines))
        s.text.replace(s.text.paragraph(s.text.lines(0).first()), "")
        assertNull(s.text.written)
    }

    /** The page shows every version while it is written: only the last one may leave a trace. */
    @Test fun everyVersionTakesThePlaceOfTheOneBefore() {
        val s = page(text(72, 700, "The first line of a paragraph that is long", "and goes on in a second line of its own", "with a third one to end it", size = 12) + text(72, 640, "Another paragraph below it"))
        val old = s.plainText(0)
        val target = s.text.paragraph(s.text.lineAt(0, PPoint(100f, 142f - 4f))!!)
        assertEquals(target.text.indexOf("first"), s.text.offsetAt(target, PPoint(s.text.lineAt(0, PPoint(100f, 138f))!!.rect.x0 + 24f, 138f)))
        val start = s.currentStepId()
        var step: Long? = null
        val once = File(dir, "once.pdf")
        for (n in 1..40) {
            step?.let(s::takeBack)
            s.text.replace(target, target.text.trimEnd() + " şə" + "word ".repeat(n % 15 + 1), StyleOverride(size = 10f + n % 6))
            step = s.currentStepId()
            if (n == 1) s.saver.save(once)
        }
        assertTrue(s.text.written!!.y1 > target.rect.y1)
        assertTrue("word word" in s.plainText(0).replace(Regex("\\s+"), " "))
        val often = File(dir, "often.pdf")
        s.saver.save(often)
        assertTrue("${often.length()} after ${once.length()}", often.length() < once.length() * 1.3)
        s.takeBack(step!!)
        assertEquals(old, s.plainText(0))
        assertEquals(start, s.currentStepId())
        // A step that is not the last one stays.
        s.text.replace(target, "New")
        val new = s.currentStepId()
        s.annotations.addImage(0, jpeg(), PPoint(300f, 300f), 0.3f)
        s.takeBack(new)
        assertTrue("New" in s.plainText(0))
    }
}
