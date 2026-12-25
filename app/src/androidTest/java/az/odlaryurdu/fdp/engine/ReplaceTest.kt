package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredTextWalker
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

/** Finding words that stand alone, and putting others in their place. */
class ReplaceTest {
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

    @Before fun setUp() { dir = File(TestEnv.tempDir, "r${System.nanoTime()}").apply { mkdirs() } }

    @After fun tearDown() {
        open.forEach { it.close() }
        dir.deleteRecursively()
    }

    private fun session(file: File) = PdfSession.open(file, null, TestEnv.fonts).also { open += it }

    private fun page(body: String): PdfSession {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply {
            put("Font", pdf.newDictionary().apply {
                put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN))
                put("F2", pdf.addSimpleFont(Font("Helvetica-Bold"), Font.SIMPLE_ENCODING_LATIN))
            })
        }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, body))
        return session(File(dir, "p${System.nanoTime()}.pdf").also { pdf.save(it.path, ""); pdf.destroy() })
    }

    private fun text(x: Int, y: Int, vararg lines: String) = lines.withIndex().joinToString("\n") { (i, t) -> "BT /F1 12 Tf $x ${y - i * 14} Td ($t) Tj ET" } + "\n"
    private fun PdfSession.words(page: Int = 0) = plainText(page).replace(Regex("\\s+"), " ").trim()
    private val whole = SearchOptions(wholeWord = true)

    private fun PdfSession.all(query: String, new: String, options: SearchOptions = SearchOptions(), page: Int = 0) =
        text.replaceFound(page, search(page, query, options).map { it.quads }, query, new)

    @Test fun findsWordsThatStandAlone() {
        val s = page(text(72, 700, "On an operation, on the station; on.", "(on) on-off con on2 2on", "The opera-", "tion goes on"))
        assertEquals(12, s.search(0, "on", SearchOptions()).size)
        // On, on, on. / (on), on-off / on at the end
        assertEquals(6, s.search(0, "on", whole).size)
        assertEquals(5, s.search(0, "on", whole.copy(matchCase = true)).size)
        assertEquals(2, s.search(0, "opera", SearchOptions()).size)
        assertEquals(0, s.search(0, "opera", whole).size)
        assertEquals(1, s.search(0, "(on)", whole).size)
        assertEquals(1, s.search(0, "the station", whole).size)
        assertEquals(0, s.search(0, "the stat", whole).size)
    }

    @Test fun findsWholeWordsWithTheirOwnLetters() {
        val s = page(text(72, 700, "x"))
        s.text.replace(s.text.lines(0).single(), "Şəki şəkil, Şəki. Şəkinin")
        assertEquals(4, s.search(0, "şəki", SearchOptions()).size)
        assertEquals(2, s.search(0, "şəki", whole).size)
    }

    @Test fun replacesEveryPlaceInOneStep() {
        val s = page(text(72, 700, "The cat sat on the mat and the cat", "slept there, while another cat was", "looking for a third cat.") + text(72, 620, "Nothing here changes.") + text(72, 580, "A cat again"))
        val old = s.words()
        val start = s.position
        assertEquals(5, s.all("cat", "crocodile"))
        s.joinSince(start)
        val now = s.words()
        assertFalse(now, "cat" in now)
        assertEquals(old.replace("cat", "crocodile"), now)
        assertTrue(s.isDirty)
        s.undo()
        assertEquals(old, s.words())
        assertFalse(s.isDirty)
        assertFalse(s.canUndo)
        s.redo()
        assertEquals(now, s.words())
        assertFalse(s.canRedo)
        // A step on top of it is one of its own.
        s.all("Nothing", "Something")
        s.undo()
        assertEquals(now, s.words())
        s.undo()
        assertEquals(old, s.words())
    }

    @Test fun replacesOnePlaceAndLeavesTheOthers() {
        val s = page(text(72, 700, "one two one two one"))
        val second = s.search(0, "one", SearchOptions())[1]
        assertEquals(1, s.text.replaceFound(0, listOf(second.quads), "one", "ten"))
        assertEquals("one two ten two one", s.words())
        // The new word may contain the old one.
        assertEquals(2, s.all("one", "one more"))
        assertEquals("one more two ten two one more", s.words())
        assertEquals(2, s.all("two", ""))
        assertEquals("one more ten one more", s.words())
    }

    @Test fun keepsTheLookOfTheWord() {
        val s = page("BT /F1 12 Tf 72 700 Td (A plain word and a ) Tj /F2 12 Tf 1 0 0 rg (heavy) Tj /F1 12 Tf 0 g ( one after it) Tj ET")
        assertEquals(1, s.all("heavy", "mighty"))
        assertEquals("A plain word and a mighty one after it", s.words())
        val looks = HashMap<Int, Pair<Boolean, Int>>()
        s.structuredText(0).walk(object : StructuredTextWalker {
            override fun onChar(c: Int, origin: Point, font: Font, size: Float, q: Quad, argb: Int, flags: Int, bidi: Int) { looks[c] = font.isBold to (argb and 0xFFFFFF) }
            override fun beginTextBlock(bbox: Rect?, flags: Int) = Unit
            override fun endTextBlock() = Unit
            override fun beginLine(bbox: Rect?, wmode: Int, dir: Point) = Unit
            override fun endLine() = Unit
            override fun onImageBlock(bbox: Rect?, transform: Matrix?, image: Image?) = Unit
            override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit
            override fun endStruct() = Unit
            override fun onVector(bbox: Rect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
        })
        for (c in "gmy") assertEquals("$c", true to 0xFF0000, looks.getValue(c.code))
        for (c in "plw") assertEquals("$c", false to 0, looks.getValue(c.code))
    }

    @Test fun replacesWordsAcrossLines() {
        val s = page(text(72, 700, "This is a paragraph with the long", "road in it, and some more words", "to make it look like one."))
        assertEquals(1, s.all("long road", "short way"))
        assertTrue(s.words(), "with the short way in it, and" in s.words())
    }

    /** What cannot be written stays, and is counted. */
    @Test fun leavesWhatItCannotWrite() {
        val s = page(text(72, 700, "alpha beta") + text(72, 660, "beta gamma"))
        val old = s.words()
        assertEquals(0, s.all("beta", "\uD808\uDC00"))
        assertEquals(old, s.words())
        assertFalse(s.isDirty)
    }

    @Test fun replacesInARealDocument() {
        val s = session(TestEnv.sample("avionika.pdf"))
        for (page in 0 until minOf(4, s.pageCount)) {
            val hits = s.search(page, "və", whole).size
            val before = s.words(page)
            val done = s.all("və", "həmçinin", whole, page)
            assertTrue("$done of $hits on $page", done == hits)
            val left = s.search(page, "və", whole).size
            assertEquals(0, left)
            assertEquals(before.split(' ').size, s.words(page).split(' ').size)
        }
    }
}
