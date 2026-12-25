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
