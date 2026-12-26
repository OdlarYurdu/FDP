package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.Rect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.File
import kotlin.math.abs

/** Taking letters out of a page: everything else stays where it is and as it was, and nothing is only hidden. */
class RedactionTest {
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

    @Before fun setUp() { dir = File(TestEnv.tempDir, "x${System.nanoTime()}").apply { mkdirs() } }

    @After fun tearDown() {
        open.forEach { it.close() }
        dir.deleteRecursively()
    }

    private fun session(file: File) = PdfSession.open(file, null, TestEnv.fonts).also { open += it }

    /** A page on which [more] can still be put. */
    private fun page(body: String, more: (PDFDocument, PDFObject) -> Unit = { _, _ -> }): PdfSession {
        val pdf = PDFDocument()
        val resources = pdf.newDictionary()
        resources.put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) })
        val page = pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, resources, body)
        pdf.insertPage(-1, page)
        more(pdf, page)
        return session(File(dir, "p${System.nanoTime()}.pdf").also { pdf.save(it.path, ""); pdf.destroy() })
    }

    private fun PDFDocument.drawing(body: String, resources: PDFObject? = null): PDFObject = addStream(body, newDictionary().apply {
        put("Type", newName("XObject"))
        put("Subtype", newName("Form"))
        put("BBox", Rect(0f, 0f, 595f, 842f))
        if (resources != null) put("Resources", resources)
    })

    private data class Letter(val c: Char, val x: Float, val y: Float)

    private fun PdfSession.letters(page: Int = 0): List<Letter> = structuredText(page).blocks.orEmpty().flatMap { b ->
        b.lines.orEmpty().flatMap { l -> l.chars.orEmpty().filter { it.c > 32 }.map { Letter(it.c.toChar(), it.origin.x, it.origin.y) } }
    }

    private fun PdfSession.blackOut(vararg words: String) {
        for (w in words) annotations.addMarkup(0, AnnotKind.REDACT, search(0, w, SearchOptions()).first().quads, AnnotStyle())
        assertEquals(1, annotations.applyRedactions())
    }

    /** All letters of [words] are gone, and every other one stands where it stood. */
    private fun checkOnlyGone(before: List<Letter>, after: List<Letter>, vararg words: String) {
        assertEquals(before.joinToString("") { "${it.c}" } + " -> " + after.joinToString("") { "${it.c}" }, before.size - words.sumOf { it.length }, after.size)
        for (l in after) assertTrue("$l has moved", before.any { it.c == l.c && abs(it.x - l.x) < 0.1f && abs(it.y - l.y) < 0.1f })
    }

    /** The page as grey pixels, one for every point. */
    private fun PdfSession.grey(): Array<IntArray> {
        val pixels = Pixmap(ColorSpace.DeviceGray, 0, 0, 595, 842)
        pixels.clear(255)
        val device = DrawDevice(pixels)
        page(0).run(device, Matrix(), null)
        device.close()
        device.destroy()
        val samples = pixels.samples
        return Array(842) { y -> IntArray(595) { x -> samples[y * pixels.stride + x].toInt() and 255 } }.also { pixels.destroy() }
    }

    /** No stream of the saved file may still have [secret]. */
    private fun checkNowhere(s: PdfSession, secret: String) {
        val file = File(dir, "s${System.nanoTime()}.pdf").also { s.saver.save(it) }
        val pdf = PDFDocument.openDocument(file.path) as PDFDocument
        for (i in 1 until pdf.countObjects()) {
            val o = pdf.newIndirect(i, 0)
            if (o.isStream) assertFalse("in the stream $i", String(o.readStream(), Charsets.ISO_8859_1).contains(secret))
            if (o.isDictionary) assertFalse("in the object $i", o.toString().contains(secret))
        }
        pdf.destroy()
    }

    @Test fun theRestOfALineStaysWhereItIs() {
        for (line in listOf(
            "/F1 12 Tf 72 700 Td (one two three four) Tj",
            "/F1 12 Tf 72 700 Td [(one t) 40 (wo thr) -250 (ee four)] TJ",
            "/F1 12 Tf 80 Tz 72 700 Td [(one ) -500 (two) -300 ( three) 60 ( four)] TJ",
            "/F1 12 Tf 14 TL 72 714 Td (one two three four) '",
            "/F1 12 Tf 14 TL 72 714 Td 3 0.5 (one two three four) \" T* (five) Tj",
            "/F1 12 Tf 72 700 Td <6F6E652074776F20746872 65652> Tj ( fo\\165r) Tj",
            "/F1 12 Tf 3 Ts 0.9 0.1 -0.1 0.9 72 700 Tm (one two three \\(four\\)) Tj",
            "/F1 1 Tf 12 0 0 12 72 700 Tm [(o)-20(ne )10(two)30( three four)]TJ",
        )) {
            val s = page("0.5 g 72 600 100 20 re f BT $line ET BT /F1 9 Tf 72 500 Td (somewhere else) Tj ET")
            val before = s.letters()
            val at = s.search(0, "two", SearchOptions()).single().quads.single().bounds
            s.blackOut("two")
            checkOnlyGone(before, s.letters(), "two")
            assertEquals(line, 0, s.grey()[at.centerY.toInt()][at.centerX.toInt()])
            checkNowhere(s, "two")
            s.undo()
            assertEquals(line, before, s.letters())
        }
    }

    @Test fun aDrawingOnSeveralPagesChangesOnOnlyOne() {
        val s = page("") { pdf, page ->
            val inner = pdf.drawing("BT /F1 12 Tf 72 500 Td (seven eight nine) Tj ET", page.get("Resources"))
            val outer = pdf.drawing("BT /F1 12 Tf 72 600 Td (four five six) Tj ET /Fm1 Do", pdf.newDictionary().apply {
                put("Font", page.get("Resources").get("Font"))
                put("XObject", pdf.newDictionary().apply { put("Fm1", inner) })
            })
            page.get("Resources").put("XObject", pdf.newDictionary().apply { put("Fm0", outer) })
            // An operator can begin in one stream of a page and end in the next.
            page.put("Contents", pdf.newArray().apply {
                append(pdf.addStream("q 1 0 0 1 0 -100 cm /Fm0 Do Q\nBT /F1 12 Tf 72 700 Td [(one two ) -100", pdf.newDictionary()))
                append(pdf.addStream("(three)] TJ ET", pdf.newDictionary()))
            })
            pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, page.get("Resources"), "/Fm0 Do"))
        }
        val before = s.letters()
        val next = s.letters(1)
        s.blackOut("two", "five", "eight")
        checkOnlyGone(before, s.letters(), "two", "five", "eight")
        assertEquals(next, s.letters(1))
    }

    @Test fun backgroundsAndTheLinesOfTablesStay() {
        val s = page(
            "0.8 g 0 0 595 842 re f q 595 0 0 842 0 0 cm /Dot Do Q 0.6 g 60 690 300 24 re f 0 G 60 714 m 360 714 l S 60 690 m 360 690 l S 60 702 m 360 702 l S " +
                // A frame with round corners around it, and something drawn right at the word.
                "50 680 m 370 680 l 380 680 380 690 380 690 c 380 730 l 50 730 l h S 0 g 104 698 m 108 712 116 712 118 698 c h f " +
                "BT /F1 12 Tf 72 698 Td (one two three) Tj ET",
        ) { pdf, page ->
            // The colour of a page can be a picture with a single dot.
            val dot = Pixmap(ColorSpace.DeviceGray, 0, 0, 1, 1).also { it.clear(200) }
            page.get("Resources").put("XObject", pdf.newDictionary().apply { put("Dot", pdf.addImage(Image(dot))) })
        }
        val before = s.grey()
        val letters = s.letters()
        s.blackOut("two")
        checkOnlyGone(letters, s.letters(), "two")
        val area = PRect(90f, 128f, 122f, 152f)
        val after = s.grey()
        for (y in 0 until 842) for (x in 0 until 595) if (!area.contains(PPoint(x.toFloat(), y.toFloat()))) assertTrue("$x $y: ${before[y][x]} ${after[y][x]}", abs(before[y][x] - after[y][x]) <= 2)
        assertEquals(0, after[842 - 702][105])
        checkNowhere(s, "712 116 712 118")
    }

    @Test fun outlinesOfLettersGoToo() {
        // Letters drawn as shapes, and shapes that a colour is seen through.
        val shape = "100 700 m 104 712 l 108 700 l h"
        val s = page("$shape f 0.3 g q $shape W n 90 690 40 40 re f Q 200 700 m 204 712 l 208 700 l h f")
        assertTrue(s.grey()[842 - 703][104] < 100)
        s.annotations.addShape(0, AnnotKind.REDACT, PRect(95f, 842f - 715, 112f, 842f - 698), AnnotStyle())
        s.annotations.applyRedactions()
        val after = s.grey()
        assertEquals(0, after[842 - 703][104])
        assertEquals("not seen through anything any more", 255, after[842 - 725][120])
        assertTrue("the other one stays", after[842 - 703][204] < 100)
        checkNowhere(s, "104 712")
    }

    @Test fun nothingIsOnlyHiddenBehindTheBlack() {
        val s = session(Samples.form(File(dir, "form.pdf")))
        val name = s.forms.fields(0).minBy { it.rect.y0 }
        s.forms.setText(name, "GizliSoz")
        s.annotations.addFreeText(0, PPoint(72f, 315f), "GizliQeyd", AnnotStyle())
        val ink = s.annotations.addInk(0, listOf(listOf(PPoint(72f, 400f), PPoint(150f, 410f), PPoint(300f, 400f))), AnnotStyle(color = 0))
        val far = s.annotations.addInk(0, listOf(listOf(PPoint(72f, 500f), PPoint(300f, 500f))), AnnotStyle(color = 0))
        for (y in listOf(842f - 712, 315f, 405f)) s.annotations.addShape(0, AnnotKind.REDACT, PRect(60f, y - 15, 200f, y + 15), AnnotStyle())
        assertEquals(1, s.annotations.applyRedactions())
        assertEquals(2, s.forms.fields(0).size)
        assertEquals("what is not touched can still be changed", listOf(far.objectNumber), s.annotations.list(0).map { it.id.objectNumber })
        assertFalse(s.plainText(0).contains("Gizli"))
        checkNowhere(s, "Gizli")
        assertEquals(0, s.grey()[410][150])
        s.undo()
        assertEquals("GizliSoz", s.forms.fields(0).minBy { it.rect.y0 }.value)
        assertTrue(s.annotations.list(0).any { it.id.objectNumber == ink.objectNumber })
    }

    /** What MuPDF loses when it writes the operators of a page anew. */
    @Test fun aChangedWordLeavesTheLookOfThePage() {
        val s = page(
            "0 0 1 RG 3 w BT 2 Tr 0 0 1 rg /F1 40 Tf 72 600 Td (Big) Tj ET 0 0 0 RG 1 w " +
                "BT 0 Tr 0 g /F1 12 Tf 60 Tz 72 500 Td [(nar) -900 (row) -900 (words)] TJ ET " +
                "BT 100 Tz /F1 12 Tf 72 400 Td (change this word) Tj ET",
        ) { pdf, page ->
            page.get("Resources").put("ColorSpace", pdf.newDictionary().apply { put("DefaultRGB", pdf.newArray().apply { push(pdf.newName("CalRGB")); push(pdf.newDictionary().apply { put("WhitePoint", pdf.newArray().apply { listOf(0.95f, 1f, 1.09f).forEach(::push) }) }) }) })
        }
        val before = s.grey()
        val line = s.text.lines(0).single { it.text.contains("change") }
        s.text.replace(line, "change that word")
        assertTrue(s.plainText(0).contains("change that word"))
        val after = s.grey()
        for (y in 0 until 842 - 420) for (x in 0 until 595) assertTrue("$x $y: ${before[y][x]} ${after[y][x]}", abs(before[y][x] - after[y][x]) <= 3)
        assertFalse(s.pdf!!.findPage(0).getInheritable("Resources").get("ColorSpace").get("DefaultRGB").isNull)
    }

    @Test fun aLineDrawnOverWordsIsNotPartOfThem() {
        val body = "BT /F1 12 Tf 72 700 Td (one two three) Tj ET"
        fun PdfSession.change() = text.replace(text.lines(0).single(), "one twenty three")
        val plain = page(body).also { it.change() }.grey()
        for (kind in listOf(AnnotKind.STRIKEOUT, AnnotKind.UNDERLINE)) {
            val s = page(body)
            val id = s.annotations.addMarkup(0, kind, s.search(0, "two", SearchOptions()).single().quads, AnnotStyle())
            s.change()
            s.annotations.delete(id)
            assertTrue(s.annotations.list(0).isEmpty())
            assertTrue("$kind is still there", plain.contentDeepEquals(s.grey()))
        }
    }

    @Test fun listsAndTablesKeepTheirGaps() {
        val list = "BT /F1 12 Tf 72 700 Td (1.) Tj 30 0 Td (The first of the points in this list goes on in the) Tj 0 -14 Td (next line and ends there) Tj ET"
        val s = page(list)
        fun x(c: Char) = s.letters().first { it.c == c }.x
        val at = x('T')
        s.text.replace(s.text.lines(0).first { it.text.contains("first") }, s.text.lines(0).first { it.text.contains("first") }.text.replace("points", "matters"))
        assertTrue(s.plainText(0), s.plainText(0).contains("matters"))
        assertEquals(at, x('T'), 0.3f)

        // Two columns close to each other are not one line with a gap.
        val table = page((0..3).joinToString("\n") { i -> "BT /F1 10 Tf 72 ${600 - i * 12} Td (Item number $i) Tj 75 0 Td (value of it $i) Tj ET" })
        val v = table.letters().filter { it.c == 'v' }.map { it.x }
        val line = table.text.lines(0).first { it.text.contains("number 1") }
        table.text.replace(line, line.text.replace("Item number 1", "Item 1"))
        assertEquals(4, v.size)
        assertEquals(v, table.letters().filter { it.c == 'v' }.map { it.x })
    }

    @Test fun everyWordIsReplacedWhenLinesFallApart() {
        val s = page((0..5).joinToString("\n") { i -> "BT /F1 12 Tf 72 ${700 - i * 14} Td (cat and dog number $i with a cat that is much longer than the others) Tj ET" })
        val hits = s.search(0, "cat", SearchOptions())
        assertEquals(12, hits.size)
        assertEquals(12, s.text.replaceFound(0, hits.map { it.quads }, "cat", "elephant"))
        val text = s.plainText(0).replace(Regex("\\s+"), " ")
        assertFalse(text, text.contains("cat"))
        assertEquals(12, Regex("elephant").findAll(text).count())
        for (i in 0..5) assertTrue(text, text.contains("elephant and dog number $i with a elephant that is much longer than the others"))
    }

    @Test fun aDocumentWithMissingPagesCanBeSaved() {
        fun page(n: Int) = "$n 0 obj\n<< /Type /Page /Parent 3 0 R /MediaBox [0 0 200 300] >>\nendobj\n"
        // It says that it has four pages, and two of them are nowhere.
        val file = File(dir, "damaged.pdf").apply {
            writeText(
                "%PDF-1.7\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Count 4 /Kids [3 0 R 4 0 R] >>\nendobj\n" +
                    "3 0 obj\n<< /Type /Pages /Parent 2 0 R /Count 2 /Kids [5 0 R 6 0 R] >>\nendobj\n" + page(5) + page(6) + "trailer\n<< /Root 1 0 R /Size 9 >>\n%%EOF\n",
            )
        }
        val s = session(file)
        s.annotations.addShape(1, AnnotKind.SQUARE, PRect(20f, 20f, 60f, 60f), AnnotStyle())
        val saved = File(dir, "saved.pdf").also { s.saver.save(it) }
        assertEquals(1, session(saved).annotations.list(1).size)
    }
}
