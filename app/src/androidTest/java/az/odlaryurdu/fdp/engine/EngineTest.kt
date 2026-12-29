package az.odlaryurdu.fdp.engine

import android.graphics.Bitmap
import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.LinkDestination
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.Rect
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.File
import kotlin.math.abs

class EngineTest {
    private lateinit var dir: File
    private val open = ArrayList<PdfSession>()

    /** Runs every test on the kind of thread the app uses for the engine. */
    @get:Rule val engineThread = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                var failure: Throwable? = null
                PdfSession.newThread("engine-test") {
                    failure = runCatching { base.evaluate() }.exceptionOrNull()
                }.apply { start(); join() }
                failure?.let { throw it }
            }
        }
    }

    @Before fun setUp() {
        dir = File(TestEnv.tempDir, "t${System.nanoTime()}").apply { mkdirs() }
    }

    @After fun tearDown() {
        open.forEach { it.close() }
        dir.deleteRecursively()
    }

    // ---- Fixtures -----------------------------------------------------------------------------

    private fun session(file: File, password: String? = null) =
        PdfSession.open(file, password, TestEnv.fonts).also { open += it }

    /** Pages of text lines, 14 pt Helvetica (not embedded, like many real files), first line at y=100. */
    private fun textPdf(vararg pages: List<String>, rotate: Int = 0, font: String? = null): File {
        val pdf = PDFDocument()
        val face = Font(font ?: "Helvetica")
        pages.forEach { lines ->
            val fonts = pdf.newDictionary()
            fonts.put("F1", pdf.addSimpleFont(face, Font.SIMPLE_ENCODING_LATIN))
            val res = pdf.newDictionary().apply { put("Font", fonts) }
            val body = lines.withIndex().joinToString("\n") { (i, t) ->
                "BT /F1 14 Tf 72 ${742 - i * 18} Td (${t.replace("(", "\\(").replace(")", "\\)")}) Tj ET"
            }
            pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), rotate, res, body))
        }
        return File(dir, "in${System.nanoTime()}.pdf").also {
            pdf.save(it.path, "")
            pdf.destroy()
        }
    }

    private fun PdfSession.savedCopy(encryption: Encryption = Encryption.Keep, password: String? = null): PdfSession {
        val out = File(dir, "out${System.nanoTime()}.pdf")
        saver.save(out, encryption)
        return session(out, password)
    }

    private fun PdfSession.pixels(page: Int): IntArray {
        val pix = page(page).toPixmap(com.artifex.mupdf.fitz.Matrix(1f, 1f), ColorSpace.DeviceBGR, true, true)
        return pix.pixels.also { pix.destroy() }
    }

    private fun jpeg(w: Int = 60, h: Int = 40): ByteArray {
        val pix = Pixmap(ColorSpace.DeviceRGB, 0, 0, w, h, false)
        pix.clear(90)
        return pix.asJPEG(90, false).asByteArray()
    }

    private fun picturePdf(vararg jpegs: ByteArray) = File(dir, "pictures${System.nanoTime()}.pdf").also { f ->
        PicturePdf(f.outputStream()).use { pdf ->
            jpegs.forEach { pdf.add(checkNotNull(Picture.ofJpeg(it))) }
            pdf.finish()
        }
    }

    private val style = AnnotStyle()

    // ---- Reading ------------------------------------------------------------------------------

    /** Giving memory back must not harm a document that is open, or one with changes. */
    @Test fun goesOnAfterItsMemoryIsGivenBack() {
        val s = session(textPdf(listOf("First line", "Second line"), listOf("Next page")))
        s.annotations.addInk(0, listOf(listOf(PPoint(20f, 300f), PPoint(90f, 340f))), AnnotStyle(0xFF0000))
        val before = s.pixels(0)
        PdfSession.spareMemory()
        assertTrue(before.contentEquals(s.pixels(0)))
        assertEquals(1, s.annotations.list(0).size)
        PdfSession.spareMemory()
        s.undo()
        assertEquals(0, s.annotations.list(0).size)
        assertTrue("Next page" in s.plainText(1))
    }

    @Test fun readsPagesTextAndSearch() {
        val s = session(textPdf(listOf("Salam dunya", "Second line"), listOf("Page two salam")))
        assertEquals(2, s.pageCount)
        assertEquals(PRect(0f, 0f, 595f, 842f), s.pageSizes()[0])
        assertTrue(s.plainText(0).contains("Second line"))
        val hits = s.search(1, "SALAM", SearchOptions())
        assertEquals(1, hits.size)
        assertTrue(hits[0].snippet.contains("two salam"))
        assertEquals(0, s.search(1, "SALAM", SearchOptions(matchCase = true)).size)
        assertFalse(s.isDirty)
    }

    @Test fun rotatedPageReportsRotatedSize() {
        val s = session(textPdf(listOf("x"), rotate = 90))
        assertEquals(PRect(0f, 0f, 842f, 595f), s.pageSizes()[0])
    }

    @Test fun selectsWordAndRange() {
        val s = session(textPdf(listOf("Salam dunya necesen")))
        val hit = s.search(0, "dunya", SearchOptions()).single().quads.single().bounds
        val letters = s.pageText(0)
        val word = letters.wordAt(PPoint(hit.centerX, hit.centerY), 4f)!!
        assertEquals("dunya", letters.copy(word))
        assertEquals(1, letters.areas(word).size)
        assertNull(letters.wordAt(PPoint(400f, 600f), 20f))
    }

    @Test fun trimsMargins() {
        val b = session(textPdf(listOf("Salam"))).contentBounds(0)!!
        assertTrue("$b", b.x0 in 55f..75f && b.y0 in 70f..100f && b.width < 80f)
    }

    // ---- Annotations --------------------------------------------------------------------------

    @Test fun notesTellWhatIsMarked() {
        val s = session(textPdf(listOf("Birinci setir burada", "ikinci setir de var")))
        s.annotations.addNote(0, PPoint(300f, 700f), "Aşağıda", style)
        s.annotations.addMarkup(0, AnnotKind.UNDERLINE, s.search(0, "ikinci setir", SearchOptions()).single().quads, style)
        val id = s.annotations.addMarkup(0, AnnotKind.HIGHLIGHT, s.search(0, "setir burada", SearchOptions()).single().quads, style)
        s.annotations.setContents(id, "Buna bax")
        assertEquals(listOf("setir burada" to "Buna bax", "ikinci setir" to "", "" to "Aşağıda"), s.annotations.notes(0).map { it.marked to it.comment })
        s.close()
    }

    @Test fun annotationsSurviveSaveAndUndo() {
        val s = session(textPdf(listOf("Salam dunya")))
        val quads = s.search(0, "Salam", SearchOptions()).single().quads
        s.annotations.author = "Hacı"
        s.annotations.addMarkup(0, AnnotKind.HIGHLIGHT, quads, style.copy(color = 0xFFFFFF00.toInt()))
        s.annotations.addMarkup(0, AnnotKind.SQUIGGLY, quads, style)
        s.annotations.addInk(0, listOf(listOf(PPoint(10f, 10f), PPoint(50f, 60f), PPoint(90f, 20f))), style)
        s.annotations.addLine(0, PPoint(100f, 200f), PPoint(200f, 220f), true, style)
        s.annotations.addShape(0, AnnotKind.SQUARE, PRect(100f, 300f, 200f, 350f), style.copy(fillColor = 0xFF00FF00.toInt()))
        s.annotations.addShape(0, AnnotKind.CIRCLE, PRect(220f, 300f, 300f, 350f), style)
        s.annotations.addPolygon(0, listOf(PPoint(300f, 400f), PPoint(350f, 400f), PPoint(330f, 450f)), style)
        s.annotations.addNote(0, PPoint(300f, 100f), "Qeyd: şəkilə bax", style)
        s.annotations.addFreeText(0, PPoint(72f, 500f), "Əlavə mətn: ğüşıöç İ", style)
        s.annotations.addStamp(0, "Approved", PPoint(300f, 600f))
        s.annotations.addImage(0, jpeg(), PPoint(300f, 700f), 0.3f)
        assertTrue(s.isDirty)

        val list = s.savedCopy().annotations.list(0)
        assertEquals(
            listOf(
                AnnotKind.HIGHLIGHT, AnnotKind.SQUIGGLY, AnnotKind.INK, AnnotKind.LINE, AnnotKind.SQUARE, AnnotKind.CIRCLE,
                AnnotKind.POLYGON, AnnotKind.TEXT, AnnotKind.FREE_TEXT, AnnotKind.STAMP, AnnotKind.STAMP,
            ),
            list.map { it.kind },
        )
        assertEquals("Hacı", list[0].author)
        assertEquals(0xFFFFFF00.toInt(), list[0].color)
        assertEquals("Qeyd: şəkilə bax", list[7].contents)
        assertEquals(style.color, list[8].color)
        assertEquals(0xFF00FF00.toInt(), list[4].fillColor)

        repeat(11) { s.undo() }
        assertEquals(0, s.annotations.list(0).size)
        assertFalse(s.canUndo)
        assertFalse(s.isDirty)
        repeat(11) { s.redo() }
        assertEquals(11, s.annotations.list(0).size)
        assertTrue(s.isDirty)
    }

    @Test fun azerbaijaniFreeTextIsDrawnNotReplaced() {
        // Bullets or missing letters would extract as something else.
        val s = session(textPdf(listOf("x")))
        s.annotations.addFreeText(0, PPoint(72f, 300f), "Əlifba ğışöüç", style)
        s.annotations.flatten()
        assertTrue(s.plainText(0), s.plainText(0).contains("Əlifba ğışöüç"))
    }

    @Test fun movesResizesRestylesAndDeletes() {
        val s = session(textPdf(listOf("x")))
        val line = s.annotations.addLine(0, PPoint(100f, 100f), PPoint(200f, 150f), false, style)
        s.annotations.setRect(line, PRect(150f, 200f, 350f, 300f))
        assertEquals(listOf(PPoint(150f, 200f), PPoint(350f, 300f)), s.annotations.get(line)!!.points)
        val box = s.annotations.addShape(0, AnnotKind.SQUARE, PRect(10f, 10f, 50f, 50f), style)
        s.annotations.setRect(box, PRect(20f, 20f, 80f, 90f))
        assertEquals(PRect(20f, 20f, 80f, 90f), s.annotations.get(box)!!.rect)
        s.annotations.setStyle(box, style.copy(color = 0xFF0000FF.toInt(), width = 5f, opacity = 0.5f))
        val changed = s.annotations.get(box)!!
        assertEquals(0xFF0000FF.toInt(), changed.color)
        assertEquals(5f, changed.borderWidth)
        assertEquals(0.5f, changed.opacity, 0.01f)
        assertEquals(box, s.annotations.hitTest(0, PPoint(30f, 30f), 6f)?.id)
        s.annotations.delete(line)
        assertNull(s.annotations.get(line))
        assertNotNull(s.annotations.get(box))
    }

    /** What the user has not changed stays as the program has made it that the mark is from. */
    @Test fun aNewLookLeavesTheRestAlone() {
        val s = session(textPdf(listOf("x")))
        val text = s.annotations.addFreeText(0, PPoint(72f, 300f), "Qeyd", style)
        s.annotations.setRect(text, PRect(72f, 300f, 300f, 420f))
        s.annotations.setStyle(text, s.annotations.get(text)!!.style.copy(color = 0xFF0000FF.toInt(), opacity = 0.5f))
        s.annotations.get(text)!!.let {
            assertEquals(PRect(72f, 300f, 300f, 420f), it.rect)
            assertEquals(0xFF0000FF.toInt(), it.color)
        }
        s.annotations.setStyle(text, s.annotations.get(text)!!.style.copy(fontSize = 20f))
        assertTrue(s.annotations.get(text)!!.rect.height < 60f)

        val page = s.pdfPage(0)
        page.createAnnotation(PDFAnnotation.TYPE_SQUARE).apply {
            rect = com.artifex.mupdf.fitz.Rect(100f, 100f, 200f, 200f)
            interiorColor = floatArrayOf(0f, 1f, 0f)
            color = floatArrayOf()
        }
        page.createAnnotation(PDFAnnotation.TYPE_LINE).apply {
            setLine(com.artifex.mupdf.fitz.Point(100f, 500f), com.artifex.mupdf.fitz.Point(200f, 500f))
            color = floatArrayOf(1f, 0f, 0f)
            interiorColor = floatArrayOf(1f, 1f, 1f)
            setLineEndingStyles(PDFAnnotation.LINE_ENDING_NONE, PDFAnnotation.LINE_ENDING_CLOSED_ARROW)
        }
        s.pageChanged(0)
        for (kind in listOf(AnnotKind.SQUARE, AnnotKind.LINE)) {
            val old = s.annotations.list(0).single { it.kind == kind }
            s.annotations.setStyle(old.id, old.style.copy(opacity = 0.5f))
            val new = s.annotations.get(old.id)!!
            assertEquals(old.color, new.color)
            assertEquals(old.fillColor, new.fillColor)
            assertEquals(0.5f, new.opacity, 0.01f)
        }
    }

    /** One touch looks for a mark among all that is written on the page. */
    @Test fun findsAMarkAmongHundreds() {
        val s = session(textPdf(listOf("x")))
        for (i in 0 until 500) s.annotations.addInk(0, listOf(List(12) { PPoint(20f + i % 50 * 10 + it, 100f + i / 50 * 40 + it) }), style)
        val start = System.nanoTime()
        assertNull(s.annotations.hitTest(0, PPoint(300f, 700f), 6f))
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(499, s.annotations.hitTest(0, PPoint(515f, 465f), 2f)?.id?.index)
        assertTrue("$ms ms", ms < 1500)
    }

    /** The copy that is written while one reads on has everything, and does not disturb the document. */
    @Test fun aQuickCopyHasEverything() {
        val s = session(textPdf(listOf("Birinci"), listOf("İkinci")))
        s.annotations.addFreeText(1, PPoint(72f, 300f), "Əlavə", style)
        s.annotations.addInk(0, listOf(listOf(PPoint(10f, 10f), PPoint(50f, 60f))), style)
        val copy = File(dir, "quick.pdf")
        s.saver.snapshot(copy)
        assertFalse(s.saver.needsReopen)
        assertTrue(s.isDirty)
        PdfSession.open(copy, fonts = TestEnv.fonts).use { c ->
            assertEquals(s.plainText(0), c.plainText(0))
            assertEquals(s.plainText(1), c.plainText(1))
            assertEquals("Əlavə", c.annotations.list(1).single().contents)
            assertEquals(AnnotKind.INK, c.annotations.list(0).single().kind)
            assertTrue(c.saver.keepsHistory)
        }
    }

    /** The head of an arrow suits its length, so a short one still has a line, and it is one shape that is evenly clear. */
    @Test fun shortArrowsKeepTheirLine() {
        val black = style.copy(color = 0xFF000000.toInt())
        for (width in listOf(0.5f, 2f, 6f, 16f)) for (length in listOf(8f, 20f, 60f, 300f)) {
            val s = session(textPdf(listOf("x")))
            val id = s.annotations.addLine(0, PPoint(100f, 300f), PPoint(100f + length, 300f), true, black.copy(width = width))
            val scale = 4
            val at = s.shown(0, scale.toFloat(), false)
            /** How high the arrow is this far from its beginning. */
            fun height(share: Float) = (250 * scale until 350 * scale).sumOf { y -> 255 - (at((100 * scale + length * share * scale).toInt(), y) and 255) } / 255f / scale
            val head = (50..99).maxOf { height(it / 100f) }
            val name = "$width $length: ${height(0.1f)} ${height(0.5f)} $head"
            assertTrue(name, height(0.1f) > 0.2f && abs(height(0.1f) - height(0.5f)) < 0.2f)
            assertTrue(name, head > height(0.3f) * 1.8f && head < length * 0.4f)
            assertEquals(listOf(PPoint(100f, 300f), PPoint(100f + length, 300f)), s.annotations.get(id)!!.points)
        }
        val s = session(textPdf(listOf("x")))
        val id = s.annotations.addLine(0, PPoint(100f, 300f), PPoint(250f, 300f), true, black.copy(width = 4f, opacity = 0.5f))
        fun PdfSession.greys() = shown(0, 2f, false).let { at -> listOf(110, 180, 230, 240).map { at(it * 2, 600) and 255 } }
        for (grey in s.greys() + s.savedCopy().greys()) assertEquals(128, grey, 3)
        // On black paper it is as light as a line, however large it is.
        val oled = s.shown(0, 2f, true)
        assertTrue(listOf(110, 180, 230, 240).all { oled(it * 2, 600) and 255 > 110 })
        s.annotations.setStyle(id, black.copy(width = 8f))
        s.annotations.setRect(id, PRect(100f, 300f, 400f, 300f))
        assertEquals(listOf(0, 0, 0), s.shown(0, 2f, false).let { at -> listOf(110, 300, 390).map { at(it * 2, 600) and 255 } })
    }

    private fun assertEquals(wanted: Int, got: Int, within: Int) = assertTrue("$wanted, but $got", abs(wanted - got) <= within)

    /** A mark that is dragged to another page is the same there, and one undo brings it back. */
    @Test fun marksMoveToAnotherPage() {
        val square = Formula("\\square", 0f, -200f, 1000f, 1000f, "100 -100 m 900 -100 l 900 700 l 100 700 l h f")
        val to = PRect(200f, 300f, 320f, 380f)
        val kinds = mapOf<String, (PdfSession) -> AnnotId>(
            "picture" to { s -> s.annotations.addImage(0, jpeg(), PPoint(300f, 700f), 0.3f) },
            "formula" to { s -> s.annotations.addFormula(0, square, PPoint(300f, 400f), 40f, 0xFF0000FF.toInt()) },
            "stamp" to { s -> s.annotations.addStamp(0, "Approved", PPoint(300f, 600f)) },
            "text" to { s -> s.annotations.addFreeText(0, PPoint(72f, 500f), "Şəhər", style) },
            "note" to { s -> s.annotations.addNote(0, PPoint(72f, 500f), "Şəhər", style) },
            "pen" to { s -> s.annotations.addInk(0, listOf(listOf(PPoint(10f, 10f), PPoint(50f, 80f), PPoint(90f, 20f))), style) },
            "line" to { s -> s.annotations.addLine(0, PPoint(100f, 100f), PPoint(200f, 150f), true, style) },
            "box" to { s -> s.annotations.addShape(0, AnnotKind.SQUARE, PRect(10f, 10f, 50f, 50f), style) },
            "polygon" to { s -> s.annotations.addPolygon(0, listOf(PPoint(10f, 10f), PPoint(50f, 80f), PPoint(90f, 20f)), style) },
        )
        for ((name, add) in kinds) {
            val s = session(textPdf(listOf("one"), listOf("two"), listOf("three")))
            s.annotations.addShape(2, AnnotKind.CIRCLE, PRect(10f, 10f, 50f, 50f), style)
            val plain = s.pixels(0)
            val id = add(s)
            val first = s.pixels(0)
            val third = s.pixels(2)
            val before = s.annotations.get(id)!!
            val moved = s.annotations.moveTo(id, 2, to)
            val after = s.annotations.get(moved)!!
            assertEquals(name, 2, after.id.page)
            for ((a, b) in listOf(to.x0 to after.rect.x0, to.y0 to after.rect.y0, to.x1 to after.rect.x1, to.y1 to after.rect.y1)) assertEquals(name, a, b, if (name == "note") 200f else if (name == "stamp") 25f else 0.6f)
            assertEquals(name, before.copy(id = after.id, rect = after.rect, points = after.points, modifiedAt = after.modifiedAt), after)
            assertArrayEquals(name, plain, s.pixels(0))
            assertFalse(name, third.contentEquals(s.pixels(2)))
            val there = s.pixels(2)
            assertArrayEquals(name, there, s.savedCopy().pixels(2))
            assertEquals(name, listOf(0, 0, 2), s.savedCopy().run { List(3) { annotations.list(it).size } })
            s.undo()
            assertArrayEquals(name, first, s.pixels(0))
            assertArrayEquals(name, third, s.pixels(2))
            s.redo()
            assertArrayEquals(name, there, s.pixels(2))
            // And back again to where it came from.
            s.annotations.moveTo(moved, 0, before.rect)
            assertArrayEquals(name, first, s.pixels(0))
            assertArrayEquals(name, third, s.pixels(2))
        }
    }

    /** On a sheet that lies on its side a picture looks the same as one that was put there at once. */
    @Test fun marksMoveToATurnedPage() {
        val s = session(textPdf(listOf("one"), listOf("two")))
        s.pages.rotate(listOf(1), 90)
        val put = s.annotations.addImage(1, jpeg(), PPoint(400f, 300f), 0.2f)
        val rect = s.annotations.get(put)!!.rect
        val wanted = s.pixels(1)
        s.annotations.delete(put)
        val id = s.annotations.addImage(0, jpeg(), PPoint(300f, 300f), 0.3f)
        s.annotations.moveTo(id, 1, rect)
        assertArrayEquals(wanted, s.pixels(1))
    }

    /** Whatever way the two sheets lie, a mark looks on the new one as if it had been made there. */
    @Test fun marksKeepTheirShapeOnTurnedPages() {
        val pen = listOf(PPoint(100f, 200f), PPoint(140f, 260f), PPoint(180f, 210f), PPoint(260f, 230f))
        fun List<PPoint>.by(x: Float, y: Float) = map { PPoint(it.x + x, it.y + y) }
        val kinds = mapOf<String, (PdfSession, Int, Float, Float) -> AnnotId>(
            "pen" to { s, p, x, y -> s.annotations.addInk(p, listOf(pen.by(x, y)), style) },
            "line" to { s, p, x, y -> s.annotations.addLine(p, PPoint(100f + x, 200f + y), PPoint(200f + x, 200f + y), true, style) },
            "polygon" to { s, p, x, y -> s.annotations.addPolygon(p, pen.by(x, y), style) },
            "text" to { s, p, x, y -> s.annotations.addFreeText(p, PPoint(100f + x, 200f + y), "Salam dünya", style) },
        )
        for ((name, add) in kinds) for ((from, to) in listOf(0 to 90, 0 to 180, 0 to 270, 90 to 0, 90 to 270, 180 to 90)) {
            val s = session(textPdf(listOf("one"), listOf("two")))
            if (from != 0) s.pages.rotate(listOf(0), from)
            if (to != 0) s.pages.rotate(listOf(1), to)
            val put = add(s, 1, 60f, 40f)
            val rect = s.annotations.get(put)!!.rect
            val wanted = s.pixels(1)
            s.annotations.delete(put)
            s.annotations.moveTo(add(s, 0, 0f, 0f), 1, rect)
            val got = s.pixels(1)
            // Numbers in the file are rounded, which changes a few edges a little.
            val other = wanted.indices.count { i -> (0..16 step 8).any { abs((wanted[i] shr it and 255) - (got[i] shr it and 255)) > 60 } }
            assertTrue("$name $from $to: $other", other < 40)
        }
    }

    /** What is drawn stands upright on every sheet, whether it is put there, comes from another one, or is moved or enlarged. */
    @Test fun stampsStandUprightOnTurnedPages() {
        val wide = PRect(200f, 280f, 360f, 320f)
        val black = 0xFF000000.toInt()
        // Black only in the left quarter.
        val formula = Formula("a", 0f, 0f, 4000f, 1000f, "0 0 m 1000 0 l 1000 1000 l 0 1000 l h f")
        val picture = PDFDocument().run {
            insertPage(-1, addPage(Rect(0f, 0f, 40f, 10f), 0, newDictionary(), "0 0 10 10 re f"))
            loadPage(0).toPixmap(com.artifex.mupdf.fitz.Matrix(4f, 4f), ColorSpace.DeviceRGB, false, true).asJPEG(95, false).asByteArray().also { destroy() }
        }
        val kinds = mapOf<String, (PdfSession, Int) -> AnnotId>(
            "formula" to { s, p -> s.annotations.addFormula(p, formula, PPoint(280f, 300f), 40f, black) },
            "picture" to { s, p -> s.annotations.addImage(p, picture, PPoint(280f, 300f), 160f / s.pageSize(p).width) },
        )
        fun PdfSession.ink(page: Int): PRect {
            val pixels = pixels(page)
            val w = pageSize(page).width.toInt()
            val dark = pixels.indices.filter { pixels[it] ushr 24 > 200 && pixels[it] and 255 < 100 }
            return PRect(dark.minOf { it % w }.toFloat(), dark.minOf { it / w }.toFloat(), dark.maxOf { it % w } + 1f, dark.maxOf { it / w } + 1f)
        }
        fun near(message: String, a: PRect, b: PRect) = listOf(a.x0 to b.x0, a.y0 to b.y0, a.x1 to b.x1, a.y1 to b.y1).forEach { (x, y) -> assertEquals("$message $a $b", x, y, 2.5f) }
        for ((name, add) in kinds) for ((from, to) in listOf(0 to 0, 0 to 90, 0 to 180, 0 to 270, 90 to 0, 90 to 270, 180 to 90)) {
            val s = session(textPdf(listOf(""), listOf("")))
            if (from != 0) s.pages.rotate(listOf(0), from)
            if (to != 0) s.pages.rotate(listOf(1), to)
            val id = add(s, 0)
            near("$name put on $from", wide, s.annotations.get(id)!!.rect)
            near("$name put on $from", PRect(200f, 280f, 240f, 320f), s.ink(0))
            val moved = s.annotations.moveTo(id, 1, PRect(100f, 100f, 260f, 140f))
            near("$name $from $to", PRect(100f, 100f, 140f, 140f), s.ink(1))
            s.annotations.setRect(moved, PRect(100f, 100f, 420f, 180f))
            near("$name $from $to larger", PRect(100f, 100f, 180f, 180f), s.ink(1))
            near("$name $from $to saved", PRect(100f, 100f, 180f, 180f), s.savedCopy().ink(1))
            if (name == "formula") {
                s.annotations.setStyle(moved, AnnotStyle(0xFF000001.toInt()))
                near("$name $from $to in colour", PRect(100f, 100f, 180f, 180f), s.ink(1))
            }
            s.undo()
            // Whoever turns the page turns the mark with it, and it stays so when it is moved.
            s.pages.rotate(listOf(1), 90)
            val lying = s.annotations.list(1).single()
            val before = s.ink(1)
            s.annotations.setRect(lying.id, lying.rect.run { PRect(x0, y0 + 20f, x1, y1 + 20f) })
            near("$name $from $to page turned", before.run { PRect(x0, y0 + 20f, x1, y1 + 20f) }, s.ink(1))
        }
        for (turn in listOf(0, 90, 180, 270)) {
            val s = session(textPdf(listOf(""), listOf("")))
            if (turn != 0) s.pages.rotate(listOf(0), turn)
            val id = s.annotations.addStamp(0, "Approved", PPoint(280f, 300f))
            val rect = s.annotations.get(id)!!.rect
            assertEquals("stamp on $turn", 3.8f, rect.width / rect.height, 0.05f)
            assertEquals("stamp on $turn", 3.8f, s.ink(0).run { width / height }, 0.4f)
            s.annotations.setContents(id, "x")
            assertEquals("stamp on $turn", 3.8f, s.savedCopy().ink(0).run { width / height }, 0.4f)
        }
    }

    /** Files of other programs: marks written straight into the list, among links, and comments with answers. */
    @Test fun marksOfOtherProgramsMoveOnce() {
        val s = session(textPdf(listOf("one"), listOf("two")))
        s.edit("Test") { pdf ->
            fun mark(type: String) = pdf.newDictionary().apply {
                put("Type", pdf.newName("Annot"))
                put("Subtype", pdf.newName(type))
                put("Rect", pdf.newArray().apply { listOf(100f, 100f, 200f, 200f).forEach { push(it) } })
            }
            val list = pdf.newArray()
            list.append(mark("Link"))
            list.append(mark("Square"))
            val comment = pdf.addIndirect(mark("Circle"))
            list.append(comment)
            list.append(pdf.addIndirect(mark("Text").apply { put("IRT", comment) }))
            pdf.findPage(0).put("Annots", list)
            s.reloadPage(0)
        }
        fun kinds(page: Int) = s.savedCopy().pdf!!.findPage(page).get("Annots").let { l -> List(l.size()) { l.get(it).get("Subtype").asName() } }
        val (square, circle) = s.annotations.list(0).let { l -> l.first { it.kind == AnnotKind.SQUARE } to l.first { it.kind == AnnotKind.CIRCLE } }
        s.annotations.moveTo(square.id, 1, square.rect)
        assertEquals(listOf("Link", "Circle", "Text"), kinds(0))
        assertEquals(listOf("Square"), kinds(1))
        s.annotations.moveTo(circle.id, 1, circle.rect)
        assertEquals(listOf("Link"), kinds(0))
        assertEquals(listOf("Square", "Text", "Circle"), kinds(1))
        s.undo()
        s.undo()
        assertEquals(listOf("Link", "Square", "Circle", "Text"), kinds(0))

        // The line through words stays on them when the sign beside it goes.
        s.edit("Test") { pdf ->
            val caret = pdf.addIndirect(pdf.findPage(0).get("Annots").get(2).apply { put("Subtype", pdf.newName("Caret")) })
            val line = pdf.findPage(0).get("Annots").get(3)
            line.put("Subtype", pdf.newName("StrikeOut"))
            line.put("RT", pdf.newName("Group"))
            line.put("IRT", caret)
            s.reloadPage(0)
        }
        val caret = s.annotations.list(0).first { it.kind == AnnotKind.CARET }
        s.annotations.moveTo(caret.id, 1, caret.rect)
        assertEquals(listOf("Link", "Square", "StrikeOut"), kinds(0))
    }

    @Test fun formulasStaySharpAndCanBeChanged() {
        val square = Formula("\\square", 0f, -200f, 1000f, 1000f, "100 -100 m 900 -100 l 900 700 l 100 700 l h f")
        val s = session(textPdf(listOf("x")))
        val id = s.annotations.addFormula(0, square, PPoint(300f, 400f), 40f, 0xFF0000FF.toInt())
        fun PdfSession.at(x: Float, y: Float) = pixels(0)[y.toInt() * page(0).bounds.toPRect().width.toInt() + x.toInt()]
        val made = s.savedCopy()
        val info = made.annotations.list(0).single()
        assertEquals("\\square", info.formula)
        assertEquals(PRect(280f, 380f, 320f, 420f), info.rect)
        assertEquals(0xFF0000FF.toInt(), made.at(300f, 400f))
        assertEquals(0, made.at(330f, 400f))

        // Moved and made larger, then in another colour, and at last another formula.
        s.annotations.setRect(id, PRect(100f, 300f, 180f, 380f))
        assertEquals(0xFF0000FF.toInt(), s.at(140f, 340f))
        assertEquals(0, s.at(300f, 400f))
        s.annotations.setStyle(id, AnnotStyle(0xFFFF0000.toInt()))
        assertEquals(0xFFFF0000.toInt(), s.savedCopy().at(140f, 340f))
        s.annotations.changeFormula(id, Formula("ab", 0f, -200f, 2000f, 1000f, "1200 -100 m 1900 -100 l 1900 700 l 1200 700 l h f"))
        val last = s.savedCopy()
        assertEquals("ab", last.annotations.list(0).single().formula)
        assertEquals(0xFFFF0000.toInt(), last.at(220f, 340f))
        assertEquals(0, last.at(140f, 340f))
        s.undo()
        assertEquals("\\square", s.annotations.get(id)!!.formula)
    }

    @Test fun newFormulasCoverNothing() {
        val s = session(TestEnv.sample("avionika.pdf"))
        val integral = Formula("\\int", 0f, -900f, 3200f, 2300f, "0 -900 m 3200 -900 l 3200 1400 l 0 1400 l h f")
        val page = s.pageSize(1)
        val visible = PRect(page.x0, page.y0 + 100f, page.x1, page.y1 - 150f)
        val before = FreeSpace(s, 1)
        val ids = (1..6).map { s.annotations.addFormula(1, integral, visible, 16f, 0xFF000000.toInt()) }
        val made = ids.map { s.annotations.get(it)!!.rect }
        made.forEachIndexed { i, r ->
            assertEquals("$r", 0, before.taken(r))
            assertTrue("$r", r.x0 >= page.x0 && r.y0 >= page.y0 && r.x1 <= page.x1 && r.y1 <= page.y1)
            assertTrue("$made", made.drop(i + 1).none(r::intersects))
        }
        // The first ones are on the screen, near its middle.
        assertTrue("$made", made.first().let { it.y0 >= visible.y0 && it.y1 <= visible.y1 })

        // One that grows into its neighbour moves aside, one that was put on the text stays there.
        val tall = Formula("\\iint", 0f, -900f, 3600f, 3400f, "0 -900 m 3600 -900 l 3600 2500 l 0 2500 l h f")
        s.annotations.changeFormula(ids[0], tall)
        val grown = s.annotations.get(ids[0])!!.rect
        assertEquals(3400f * 16 / 1000, grown.height, 0.5f)
        assertTrue("$grown $made", made.drop(1).none(grown::intersects))
        val onText = s.text.lines(1).first { it.text.length > 40 }.rect
        s.annotations.setRect(ids[1], PRect(onText.x0, onText.y0, onText.x0 + made[1].width, onText.y0 + made[1].height))
        s.annotations.changeFormula(ids[1], tall)
        assertEquals(onText.y0, s.annotations.get(ids[1])!!.rect.y0, 0.5f)
    }

    @Test fun formulasFindRoomOnFullAndEmptyPages() {
        val wide = Formula("w", 0f, 0f, 60000f, 4000f, "0 0 m 60000 0 l 60000 4000 l h f")
        val s = session(TestEnv.sample("avionika.pdf"))
        val page = s.pageSize(1)
        // Zoomed in on one line of text: there is no room at all, but the formula still comes.
        val line = s.text.lines(1).first { it.text.length > 40 }.rect
        val r = s.annotations.get(s.annotations.addFormula(1, wide, line, 16f, 0xFF000000.toInt()))!!.rect
        assertEquals(page.width * 0.94f, r.width, 1f)
        assertTrue("$r", r.x0 >= page.x0 && r.y0 >= page.y0 && r.x1 <= page.x1 && r.y1 <= page.y1)
        s.pages.insertBlank(0)
        val empty = s.pageSize(0)
        val small = Formula("x", 0f, 0f, 1000f, 1000f, "0 0 m 1000 0 l 1000 1000 l h f")
        val m = s.annotations.get(s.annotations.addFormula(0, small, empty, 16f, 0xFF000000.toInt()))!!.rect
        assertEquals(empty.centerX, m.centerX, 0.5f)
        assertEquals(empty.centerY, m.centerY, 0.5f)
    }

    /** The integral of ordinary fonts sticks out to both sides. */
    @Test fun integralsInTextStandApart() {
        val s = session(TestEnv.sample("avionika.pdf"))
        val line = s.text.lines(1).first { it.text.length > 40 }
        val paragraph = s.text.paragraph(line)
        s.text.replace(paragraph, paragraph.text.replaceFirst(" ", " ∫∫∫∮∫ "), StyleOverride())
        val signs = s.search(1, "∫∫∫∮∫", SearchOptions()).single().quads.single().bounds
        // Their ink is 0.62 of the letter size wide.
        assertTrue("$signs ${line.style.size}", signs.width >= 5 * 0.62f * line.style.size)
    }

    @Test fun formulasHoldNothingButShapes() {
        for (bad in listOf("", "/X Do", "1 0 m BT (x) Tj", "1 0 0 rg 0 0 m")) assertThrows(IllegalArgumentException::class.java) { Formula("x", 0f, 0f, 1f, 1f, bad) }
    }

    @Test fun eraserRemovesOnlyTouchedStrokes() {
        val s = session(textPdf(listOf("x")))
        s.annotations.addInk(0, listOf(listOf(PPoint(10f, 10f), PPoint(100f, 10f)), listOf(PPoint(10f, 60f), PPoint(100f, 60f))), style)
        assertFalse(s.annotations.erase(0, listOf(PPoint(50f, 35f)), 5f, whole = true))
        assertTrue(s.annotations.erase(0, listOf(PPoint(50f, 12f)), 5f, whole = true))
        assertEquals(60f, s.annotations.list(0).single().rect.y0, 0.1f)
        assertTrue(s.annotations.erase(0, listOf(PPoint(50f, 60f)), 5f, whole = true))
        assertTrue(s.annotations.list(0).isEmpty())
    }

    @Test fun eraserTakesOnlyWhatIsUnderIt() {
        val s = session(textPdf(listOf("x")))
        val id = s.annotations.addInk(0, listOf(listOf(PPoint(100f, 300f), PPoint(300f, 300f)), listOf(PPoint(100f, 400f), PPoint(300f, 400f))), style)
        // Where nothing is drawn the picture is transparent.
        fun inked(x: Int, y: Int) = s.pixels(0)[y * s.pageSize(0).width.toInt() + x] ushr 24 > 100
        val before = s.position
        assertFalse(s.annotations.erase(0, listOf(PPoint(200f, 340f), PPoint(200f, 360f)), 10f, whole = false))
        assertEquals(before, s.position)
        // Quick movements arrive as points far apart; what lies between them counts too.
        assertTrue(s.annotations.erase(0, listOf(PPoint(200f, 250f), PPoint(200f, 350f)), 10f, whole = false))
        assertTrue(s.annotations.erase(0, listOf(PPoint(200f, 350f), PPoint(280f, 400f), PPoint(320f, 400f)), 10f, whole = false))
        s.joinSince(before)
        assertEquals(listOf(true, false, true), listOf(150, 200, 250).map { inked(it, 300) })
        assertEquals(listOf(true, false, false), listOf(150, 285, 299).map { inked(it, 400) })
        assertEquals(id.objectNumber, s.annotations.list(0).single().id.objectNumber)
        s.undo()
        assertEquals(before, s.position)
        assertTrue(inked(200, 300) && inked(299, 400))
    }

    @Test fun eraserTakesMarksOnText() {
        val s = session(textPdf(listOf("One two three four", "Second line here")))
        fun word(w: String) = s.search(0, w, SearchOptions()).single().quads.single()
        fun middle(w: String) = word(w).bounds.let { PPoint(it.centerX, it.centerY) }
        fun line(a: String, b: String) = PQuad(word(a).ul, word(b).ur, word(a).ll, word(b).lr)
        val lines = listOf(line("One", "four"), line("Second", "here"))
        for (kind in listOf(AnnotKind.HIGHLIGHT, AnnotKind.UNDERLINE, AnnotKind.STRIKEOUT, AnnotKind.SQUIGGLY)) {
            val before = s.position
            s.annotations.addMarkup(0, kind, lines, style)
            val way = listOf(PPoint(word("two").bounds.x0 + 1, middle("two").y), PPoint(word("two").bounds.x1 - 1, middle("two").y))
            assertTrue(s.annotations.erase(0, way, 3f, whole = false))
            assertEquals("One three four Second line here", s.annotations.notes(0).single().marked)
            // Another line, and the eraser of another tool.
            assertFalse(s.annotations.erase(0, listOf(middle("line")), 3f, whole = true, kinds = setOf(AnnotKind.INK)))
            assertTrue(s.annotations.erase(0, listOf(middle("line")), 3f, whole = true, kinds = setOf(kind)))
            assertTrue(s.annotations.list(0).isEmpty())
            s.undo()
            assertEquals("One three four Second line here", s.annotations.notes(0).single().marked)
            while (s.position > before) s.undo()
        }
    }

    @Test fun eraserTakesShapesButSparesPictures() {
        val s = session(textPdf(listOf("x")))
        val a = s.annotations
        a.addShape(0, AnnotKind.SQUARE, PRect(100f, 100f, 200f, 200f), style)
        a.addShape(0, AnnotKind.CIRCLE, PRect(300f, 100f, 400f, 200f), style.copy(fillColor = 0xFF00FF00.toInt()))
        a.addLine(0, PPoint(100f, 300f), PPoint(200f, 300f), arrow = true, style)
        a.addPolygon(0, listOf(PPoint(300f, 300f), PPoint(400f, 300f), PPoint(350f, 400f)), style)
        a.addStamp(0, "Approved", PPoint(200f, 500f))
        val picture = ByteArrayOutputStream().also { Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        a.addImage(0, picture, PPoint(200f, 600f), 0.1f)
        assertFalse(a.erase(0, listOf(PPoint(150f, 150f)), 5f, whole = false))
        for (at in listOf(PPoint(100f, 150f), PPoint(350f, 150f), PPoint(150f, 302f), PPoint(350f, 300f))) assertTrue("$at", a.erase(0, listOf(at), 5f, whole = false))
        assertFalse(a.erase(0, listOf(PPoint(200f, 500f), PPoint(200f, 600f)), 5f, whole = true))
        assertTrue(a.erase(0, listOf(PPoint(200f, 500f), PPoint(200f, 600f)), 5f, whole = true, kinds = setOf(AnnotKind.STAMP)))
        assertEquals(600f, a.list(0).single().rect.centerY, 1f)
    }

    /** Point by point this took seconds, and ever longer the more there were. */
    @Test fun aVeryLongStrokeIsWrittenAtOnce() {
        val s = session(textPdf(listOf("x")))
        val start = System.nanoTime()
        val id = s.annotations.addInk(0, listOf(List(6000) { PPoint(100f + it % 300, 200f + it / 300 * 10) }), style)
        val first = s.annotations.get(id)!!.rect
        s.annotations.setRect(id, first.offset(50f, 0f))
        assertTrue(s.annotations.erase(0, listOf(PPoint(200f, 150f), PPoint(200f, 450f)), 2f, whole = false))
        val took = (System.nanoTime() - start) / 1_000_000
        assertTrue("It took $took ms", took < 5000)
        val left = s.pdfPage(0).annotations.single().inkList
        assertTrue("${left.size}", left.size in 20..41)
        assertTrue(left.sumOf { it.size } in 5800..5999)
        assertEquals(first.x0 + 50, s.annotations.list(0).single().rect.x0, 0.5f)
        repeat(3) { s.undo() }
        assertTrue(s.annotations.list(0).isEmpty())
    }

    @Test fun redactionRemovesTextFromTheSavedFile() {
        val s = session(textPdf(listOf("Public text", "Secret 12345", "More public")))
        s.annotations.addMarkup(0, AnnotKind.REDACT, s.search(0, "12345", SearchOptions()).single().quads, style)
        assertTrue(s.plainText(0).contains("12345"))
        assertEquals(1, s.annotations.applyRedactions())
        val out = s.savedCopy()
        assertFalse(out.plainText(0).contains("12345"))
        assertTrue(out.plainText(0).contains("Secret") && out.plainText(0).contains("More public"))
        // The old text must not survive in any stream of the file either.
        val pdf = PDFDocument.openDocument(out.file.path) as PDFDocument
        for (i in 1 until pdf.countObjects()) {
            val o = pdf.newIndirect(i, 0)
            if (o.isStream) assertFalse(String(o.readStream(), Charsets.ISO_8859_1).contains("12345"))
        }
    }

    // ---- Editing printed text -----------------------------------------------------------------

    private fun PdfSession.editLine(find: String, change: (String) -> String, o: StyleOverride = StyleOverride()) {
        val line = text.lines(0).single { it.text.contains(find) }
        text.replace(line, change(line.text), o)
    }

    @Test fun replacesWordInLineAndKeepsNeighbours() {
        val s = session(textPdf(listOf("First line here", "Total: 100 AZN paid", "Third line here")))
        val before = s.text.lines(0).map { it.rect }
        s.editLine("Total", { it.replace("100", "2500") })
        val lines = s.savedCopy().text.lines(0)
        // Same order as before: the new text sits where the old text was, not at the end of the file.
        assertEquals(listOf("First line here", "Total: 2500 AZN paid", "Third line here"), lines.map { it.text.trim() })
        val edited = lines.single { it.text.contains("Total") }
        assertEquals(before[1].x0, edited.rect.x0, 0.5f)
        assertEquals(before[1].centerY, edited.rect.centerY, 1.5f)
        assertEquals(14f, edited.style.size, 0.01f)
        s.undo()
        assertTrue(s.plainText(0).contains("Total: 100 AZN paid"))
        assertFalse(s.isDirty)
    }

    @Test fun insertsAzerbaijaniLettersTheOriginalFontLacks() {
        val s = session(textPdf(listOf("Name: Haci", "Other")))
        s.editLine("Name", { "Name: Hacı Əliyev, Gəncə şəhəri" })
        val out = s.savedCopy()
        assertTrue(out.plainText(0), out.plainText(0).contains("Name: Hacı Əliyev, Gəncə şəhəri"))
        assertEquals(1, out.search(0, "Gəncə", SearchOptions()).size)
    }

    @Test fun repeatedEditsKeepReadingOrder() {
        val s = session(textPdf(listOf("Alpha one", "Beta two", "Gamma three", "Delta four")))
        s.editLine("Beta", { "Béta ikinci sətir" })
        s.editLine("Alpha", { "Əvvəl bir" })
        s.editLine("ikinci", { "Beta ikinci ə" })
        s.editLine("Delta", { "Delta dörd" })
        assertEquals(listOf("Əvvəl bir", "Beta ikinci ə", "Gamma three", "Delta dörd"), s.savedCopy().text.lines(0).map { it.text.trim() })
        assertEquals(4, s.text.lines(0).map { it.rect.centerY.toInt() / 9 }.distinct().size)
    }

    @Test fun aLineThatGrowsGoesOnBelow() {
        val s = session(textPdf(List(4) { "Every line of this paragraph ends at about the same place on the page$it" } + "and the last is short."))
        val right = s.text.lines(0).maxOf { it.rect.x1 }
        val words = s.plainText(0).split(Regex("\\s+")).filter { it.isNotEmpty() }
        s.editLine("page1", { "$it, and here are many more words that do not fit in there any more" })
        val lines = s.text.lines(0)
        assertTrue(lines.joinToString { "${it.rect}" }, lines.all { it.rect.x1 <= right + 3f })
        assertEquals(words.size + 14, s.plainText(0).split(Regex("\\s+")).count { it.isNotEmpty() })
        // A larger or bolder line has no line below to go on in, but it stays on the page.
        s.editLine("page0", { it }, StyleOverride(size = 24f))
        assertTrue(s.text.lines(0).all { it.rect.x1 <= 595f })
    }

    @Test fun dividedWordsComeTogetherAgain() {
        val lines = listOf("The pilot reads all of the notes and all of the flight infor-", "mation before the start of the day and asks about a well-", "known runway that is closed for today and for tomorrow.")
        fun after(find: String, change: (String) -> String) =
            session(textPdf(lines)).run { editLine(find, change); text.lines(0).joinToString(" ") { it.text.trim() } }
        val grown = after("The pilot", { it.replace("pilot", "very old and very experienced pilot of the airline") })
        assertTrue(grown, grown.contains("flight information before") && !grown.contains("wellknown") && Regex("well- ?known runway").containsMatchIn(grown))
        // The second half of the word was written over with the whole word.
        val whole = after("mation", { it.replace("mation before", "information sheets and all of the maps well before") })
        assertTrue(whole, whole.contains("flight infor- information sheets and all of the maps well before"))
    }

    @Test fun aLineThatGrowsLeavesTheNextOneAlone() {
        val s = session(textPdf(listOf("Payment must be made to the account below before the last day of it", "IBAN AZ00 1234")))
        s.editLine("Payment", { it.replace("of it", "of this month or before the last day of the next one") })
        val lines = s.text.lines(0).map { it.text.trim() }
        assertEquals(lines.toString(), "IBAN AZ00 1234", lines.last())
        assertEquals(lines.toString(), 3, lines.size)
    }

    @Test fun refusesOnlyTextThatIsLongerThanAPage() {
        val s = session(textPdf(List(41) { "Line $it of a page that is full from its top to its bottom goes on" }))
        val before = s.plainText(0)
        assertThrows(NoRoomException::class.java) { s.editLine("Line 40", { "$it and on".repeat(400) }) }
        assertEquals(before, s.plainText(0))
        assertFalse(s.canUndo)
        s.editLine("Line 40", { "$it and on" })
        assertTrue(s.text.lines(0).all { it.rect.y1 < 842f })
        assertEquals(842f, s.pageSize(0).y1, 0.1f)
        // A full page gets longer rather than unreadable.
        s.editLine("Line 40", { "$it and on".repeat(20) })
        assertTrue(s.pageSize(0).y1 > 900f)
        assertTrue(s.text.lines(0).all { it.rect.y1 < s.pageSize(0).y1 && it.style.size > 12f })
        s.undo()
        assertEquals(842f, s.pageSize(0).y1, 0.1f)
    }

    /** A page with this content and Helvetica as F1. */
    private fun drawnPdf(body: String): File {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }) }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, body))
        return File(dir, "drawn${System.nanoTime()}.pdf").also { pdf.save(it.path, ""); pdf.destroy() }
    }

    /** Read without a limit this would be 300⁴ drawings. */
    @Test fun aDrawingThatDrawsItselfIsReadInTime() {
        val pdf = PDFDocument()
        val drawing = pdf.addStream("/X Do ".repeat(300) + "0 0 5 5 re f", pdf.newDictionary().apply {
            put("Type", pdf.newName("XObject"))
            put("Subtype", pdf.newName("Form"))
            put("BBox", Rect(0f, 0f, 595f, 842f))
        })
        drawing.put("Resources", pdf.newDictionary().apply { put("XObject", pdf.newDictionary().apply { put("X", drawing) }) })
        val res = pdf.newDictionary().apply {
            put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) })
            put("XObject", pdf.newDictionary().apply { put("X", drawing) })
        }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, "BT /F1 12 Tf 72 742 Td (Some words) Tj 0 -14 Td (and more below) Tj ET /X Do"))
        val s = session(File(dir, "loop.pdf").also { pdf.save(it.path, ""); pdf.destroy() })
        val start = System.nanoTime()
        val pieces = PageContent(s.pdfPage(0)).pieces { false }
        assertTrue(System.nanoTime() - start < 10_000_000_000)
        assertEquals(listOf(PageContent.Kind.TEXT, PageContent.Kind.TEXT, PageContent.Kind.FORM), pieces.map { it.kind })
    }

    private fun PdfSession.lineOf(text: String) = this.text.lines(0).first { text in it.text }
    private fun PdfSession.growParagraph(text: String, more: String) = this.text.paragraph(lineOf(text)).let { this.text.replace(it, it.text + more) }
    private fun PdfSession.isRed(x: Int, y: Int) = pixels(0)[y * 595 + x] and 0xFFFFFF == 0xFF0000

    @Test fun whatStandsBelowMakesRoomForMoreText() {
        // Everything below is one text object, as many programs write it.
        val s = session(drawnPdf("BT /F1 12 Tf 14 TL 72 742 Td (The first paragraph of this page has some words and) Tj T* (goes on in a second line.) Tj 0 -24 Td (The second paragraph stands right below, and it) Tj T* (has two lines too.) Tj ET 1 0 0 rg 72 610 100 60 re f BT 0 g /F1 12 Tf 72 590 Td (The end) Tj ET BT /F1 9 Tf 290 30 Td (17) Tj ET"))
        s.annotations.addMarkup(0, AnnotKind.HIGHLIGHT, s.search(0, "second paragraph", SearchOptions()).single().quads, style)
        fun note() = s.annotations.list(0).single().rect
        val names = listOf("The second paragraph", "has two lines", "The end", "17")
        val before = names.map { s.lineOf(it).rect.y0 }
        val marked = note().y0
        assertTrue(s.isRed(170, 175))
        s.growParagraph("The first", " And here comes a lot more that needs at least two more lines on the page, because nobody wanted to stop writing.")
        val moved = names.zip(before) { n, y -> s.lineOf(n).rect.y0 - y }
        assertEquals("$moved", 28f, moved[0], 0.5f)
        assertEquals(moved[0], moved[1], 0.01f)
        assertTrue("$moved", moved[2] in 20f..28.5f)
        assertEquals("the page number", 0f, moved[3], 0.01f)
        assertEquals(marked + moved[0], note().y0, 0.5f)
        assertFalse("the box has moved", s.isRed(170, 175))
        assertTrue(s.isRed(170, 255))
        val all = s.text.lines(0).map { it.rect }.sortedBy { it.y0 }
        assertTrue(all.zipWithNext().all { (a, b) -> b.centerY - a.centerY > 11f })
        assertTrue(s.plainText(0), s.plainText(0).split(Regex("\\s+")).joinToString(" ").contains("stop writing. The second paragraph"))
        s.undo()
        assertEquals(before, names.map { s.lineOf(it).rect.y0 })
    }

    @Test fun underlinesGoWithTheirText() {
        val s = session(drawnPdf("BT /F1 12 Tf 72 700 Td (An underlined title) Tj ET 72 697.5 96 0.8 re f BT /F1 12 Tf 72 686 Td (and the text right below it) Tj ET"))
        fun inked(x: Int) = (143..144).any { y -> s.pixels(0)[y * 595 + x] ushr 24 > 0x40 }
        assertTrue(inked(150) && !inked(180))
        s.editLine("An underlined", { it.replace("title", "and longer title") })
        val end = s.lineOf("An underlined").rect.x1.toInt()
        assertTrue(end > 200)
        assertTrue(inked(end - 6) && inked(180) && !inked(end + 5))
        s.editLine("An underlined", { "An" })
        assertTrue(!inked(110) && !inked(150))
        assertTrue(s.plainText(0).contains("and the text right below it"))
    }

    @Test fun numbersThatEndTogetherStillDo() {
        val s = session(drawnPdf(listOf("1 200,00", "35,50", "7,00", "1 242,50").withIndex().joinToString("\n") { (i, t) ->
            val width = Font("Helvetica").let { f -> t.sumOf { f.advanceGlyph(f.encodeCharacter(it.code)).toDouble() } * 12 }
            "BT /F1 12 Tf 72 ${700 - i * 24} Td (Row $i) Tj ET BT /F1 12 Tf ${400 - width} ${700 - i * 24} Td ($t) Tj ET"
        }))
        s.editLine("35,50", { "2 435,50" })
        s.editLine("7,00", { "0" })
        assertEquals(400f, s.lineOf("2 435,50").rect.x1, 0.6f)
        assertEquals(400f, s.text.lines(0).single { it.text.trim() == "0" }.rect.x1, 0.6f)
    }

    @Test fun aCopyOfAPageHasItsNotes() {
        val s = session(textPdf(listOf("Hello")))
        s.annotations.addMarkup(0, AnnotKind.HIGHLIGHT, s.search(0, "Hello", SearchOptions()).single().quads, style)
        s.pages.duplicate(0)
        val copy = s.annotations.list(1).single()
        s.annotations.delete(copy.id)
        assertEquals(1, s.annotations.list(0).size)
        assertEquals(0, s.annotations.list(1).size)
    }

    @Test fun whatAScanWasReadAsCannotBeEdited() {
        val s = session(drawnPdf("BT 3 Tr /F1 12 Tf 72 700 Td (Hidden words) Tj ET BT 0 Tr /F1 12 Tf 72 600 Td (Seen) Tj ET"))
        assertEquals(listOf("Seen"), s.text.lines(0).map { it.text.trim() })
        assertTrue(s.plainText(0).contains("Hidden words"))
    }

    @Test fun nothingIsLostWhenOperatorsStandCloseTogether() {
        val rows = (1..9).joinToString("") { " T*[(Row $it)-9000(value $it)]TJ" }
        val s = session(drawnPdf("BT /F1 12 Tf 72 700 Td (The first line of this page) Tj ET BT /F1 12 Tf 72 672 Td 0 -14 TD[(Head)-9000(Values)]TJ$rows ET"))
        val before = s.lineOf("Row 9").rect.y0
        s.growParagraph("The first line", " and so many more words that the line has to become two or three of them, which moves everything that stands below it down.")
        for (i in 1..9) assertTrue("Row $i", s.plainText(0).contains("Row $i") && s.plainText(0).contains("value $i"))
        // Both columns are printed in one go and stay beside each other.
        assertTrue(s.lineOf("Row 9").rect.y0 > before + 5)
        assertEquals(s.lineOf("Row 9").rect.y0, s.lineOf("value 9").rect.y0, 0.1f)
    }

    @Test fun theRowOfATableGrowsWithItsText() {
        val cells = (0..2).joinToString("\n") { row -> (0..1).joinToString("\n") { col ->
            "${if (row == 0) "0.8 0.9 1 rg" else "1 1 0.8 rg"} ${72 + col * 100} ${700 - row * 24} 100 24 re f 0 G ${72 + col * 100} ${700 - row * 24} 100 24 re S BT 0 g /F1 12 Tf ${78 + col * 100} ${708 - row * 24} Td (Cell $row$col) Tj ET"
        } }
        val s = session(drawnPdf(cells))
        val names = listOf("Cell 01", "Cell 10", "Cell 11", "Cell 20", "Cell 21")
        val before = names.map { s.lineOf(it).rect.y0 }
        s.growParagraph("Cell 00", " with some more words in it")
        val own = s.text.lines(0).filter { it.rect.x0 < 150f && it.rect.y0 < s.lineOf("Cell 10").rect.y0 }
        assertTrue("wraps in its cell", own.size > 1 && own.all { it.rect.x1 < 172f })
        val moved = names.zip(before) { n, y -> s.lineOf(n).rect.y0 - y }
        assertEquals(0f, moved[0], 0.01f)
        assertTrue("$moved", moved[1] > 13f && moved.drop(1).all { abs(it - moved[1]) < 0.01f })
        // Both cells of the row are filled down to the next one.
        val y = (s.lineOf("Cell 10").rect.y0 - 10f).toInt()
        assertEquals(s.pixels(0)[125 * 595 + 165], s.pixels(0)[y * 595 + 165])
        assertEquals(s.pixels(0)[125 * 595 + 265], s.pixels(0)[y * 595 + 265])
    }

    @Test fun biggerLettersPushTheLinesBelow() {
        val s = session(textPdf(listOf("A heading", "The text below it", "and one more line")))
        val before = s.lineOf("The text").rect.y0
        s.text.replace(s.lineOf("A heading"), "A heading", StyleOverride(size = 40f))
        val heading = s.lineOf("A heading")
        assertEquals(40f, heading.style.size, 0.1f)
        assertTrue(s.lineOf("The text").rect.y0 > before + 5f)
        assertTrue(s.lineOf("The text").rect.centerY > heading.rect.y1)
    }

    @Test fun movedTextInADrawingStaysTheSame() {
        val s = session(textPdf(listOf("First line", "Second line", "Third line")).let { f ->
            // The whole page is one drawing, as some programs write it.
            val pdf = PDFDocument.openDocument(f.path) as PDFDocument
            val page = pdf.findPage(0)
            val form = pdf.addStream(com.artifex.mupdf.fitz.Buffer().also { it.writeBytes(page.get("Contents").readStream()) })
            form.put("Type", pdf.newName("XObject")); form.put("Subtype", pdf.newName("Form"))
            form.put("BBox", pdf.newArray().also { a -> listOf(0f, 0f, 595f, 842f).forEach(a::push) })
            form.put("Resources", page.get("Resources"))
            page.put("Resources", pdf.newDictionary().also { r -> r.put("XObject", pdf.newDictionary().also { it.put("Fm0", form) }) })
            page.put("Contents", pdf.addStream("q 1 0 0 1 0 0 cm /Fm0 Do Q"))
            File(dir, "form.pdf").also { pdf.save(it.path, ""); pdf.destroy() }
        })
        val before = s.lineOf("Third").rect.y0
        val line = s.lineOf("Second")
        s.text.replace(line, "Second line " + "and more words ".repeat(12))
        assertTrue(s.lineOf("Third").rect.y0 > before + 15f)
        assertEquals(listOf("First", "Second"), s.plainText(0).split(Regex("\\s+")).filter { it == "First" || it == "Second" })
    }

    @Test fun aLongNumberStaysInItsCell() {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }) }
        val body = listOf("100" to 72, "200" to 150, "300" to 230).joinToString("\n") { (t, x) -> "BT /F1 14 Tf $x 700 Td ($t) Tj ET" }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, body))
        val file = File(dir, "cells.pdf").also { pdf.save(it.path, "") }
        pdf.destroy()
        val s = session(file)
        val next = s.search(0, "200", SearchOptions()).single().quads.minOf { it.ul.x }
        s.editLine("100", { it.replace("100", "1000000000000") })
        val end = s.search(0, "1000000000000", SearchOptions()).single().quads.maxOf { it.ur.x }
        assertTrue("$end > $next", end <= next + 0.5f)
    }

    @Test fun changedTextStaysAboveTheColourBehindIt() {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }) }
        val body = "BT /F1 14 Tf 72 700 Td (A line) Tj ET q 1 1 0 rg 72 640 80 20 re f Q BT /F1 14 Tf 74 645 Td (marked) Tj ET BT /F1 14 Tf 72 600 Td (The end) Tj ET"
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, body))
        val file = File(dir, "marked.pdf").also { pdf.save(it.path, "") }
        pdf.destroy()
        val s = session(file)
        s.editLine("marked", { "changed" })
        val area = s.search(0, "changed", SearchOptions()).single().quads.single().bounds
        val pixels = s.pixels(0)
        val dark = (area.y0.toInt()..area.y1.toInt()).sumOf { y -> (area.x0.toInt()..area.x1.toInt()).count { x -> pixels[y * 595 + x].let { it ushr 24 == 255 && it and 0xFF00 < 0x6000 } } }
        assertTrue("The words are hidden: $dark", dark > 20)
        assertTrue(Regex("A line\\s+changed\\s+The end").containsMatchIn(s.plainText(0)))
    }

    /** Many programs spread the text of a page over several streams. */
    @Test fun addedWordsStayInTheirLine() {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }) }
        val page = pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, "")
        val parts = pdf.newArray()
        listOf("q BT /F1 14 Tf 72 700 Td (The title) Tj", "ET BT /F1 14 Tf 72 640 Td (The text) Tj ET", "BT /F1 14 Tf 72 600 Td (The end) Tj ET Q").forEach { parts.append(pdf.addStream(it)) }
        page.put("Contents", parts)
        pdf.insertPage(-1, page)
        val file = File(dir, "parts.pdf").also { pdf.save(it.path, "") }
        pdf.destroy()
        val s = session(file)
        s.editLine("title", { "$it of all" })
        s.editLine("The text", { "$it here" })
        assertEquals(listOf("The title of all", "The text here", "The end"), s.text.lines(0).map { it.text.trim() })
    }

    private fun rawPage(name: String, content: String): PdfSession {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }) }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, content))
        val file = File(dir, name).also { pdf.save(it.path, "") }
        pdf.destroy()
        return session(file)
    }

    private fun lines(s: PdfSession) = s.text.lines(0).map { it.text.trim() }

    /** InDesign says of the tab before each point of a list that it is to be read as a tab. New text must not end up in there. */
    @Test fun listsWithMarkedTabsCanBeEditedAgain() {
        fun item(y: Int, first: String, second: String) = "BT /F1 12 Tf 1 0 0 1 72 $y Tm (-) Tj /Span <</ActualText <FEFF0009>>> BDC ( ) Tj EMC 1 0 0 1 90 $y Tm ($first) Tj 1 0 0 1 90 ${y - 15} Tm ($second) Tj ET"
        val s = rawPage("list.pdf", item(700, "Very few of them rely only on the first shop, and with only a", "tenth in each region most of them see more from the other") + "\n" +
            item(640, "New markets in the south and in the east have a much larger", "share, but many of them still use both of the shops at once"))
        s.editLine("tenth", { it.replace(" most of them see more from the other", "") })
        assertTrue("${lines(s)}", lines(s).any { it.endsWith("tenth in each region") })
        s.editLine("tenth", { "$it and this is new" })
        assertTrue("${lines(s)}", lines(s).any { it.endsWith("tenth in each region and this is new") })
        s.editLine("share", { it.replace(" still use both of the shops at once", "") })
        s.editLine("share", { "$it say so" })
        val now = lines(s)
        assertTrue("$now", now.any { it == "share, but many of them say so" } && now.any { "Very few" in it } && now.any { "New markets" in it })
        val rects = s.text.lines(0).map { it.rect }
        for (a in rects.indices) for (b in 0 until a) assertFalse("$now", rects[a].inset(3f).intersects(rects[b].inset(3f)))
    }

    /** The last line of a paragraph and the first two of the next one: what stands closer belongs together. */
    @Test fun theSignOfAListItemIsNoPartOfTheParagraphAbove() {
        // The last line of the paragraph is full, so only the number tells that something else begins.
        val s = rawPage("items", "BT /F1 12 Tf 72 700 Td (These are the words of the first line) Tj 0 -14 Td (and they go on here in the second one:) Tj " +
            "0 -14 Td (1.) Tj 36 0 Td (The first of all the items) Tj 0 -14 Td (-) Tj 36 0 Td (What is below it) Tj ET")
        val above = s.text.paragraph(s.lineOf("first line"))
        assertEquals("These are the words of the first line and they go on here in the second one:", above.text)
        assertEquals("The first of all the items", s.text.paragraph(s.lineOf("of all")).text)
        s.text.replace(above, above.text + " with so many more words that they need another line")
        fun place(text: String) = s.text.lines(0).single { it.text.trim() == text }.rect
        for ((sign, item) in listOf("1." to "The first of all the items", "-" to "What is below it")) assertTrue(sign, abs(place(sign).y1 - place(item).y1) < 3 && place(sign).x1 < place(item).x0)
        assertEquals(72f, place("1.").x0, 2f)
        assertEquals(108f, place("-").x0, 2f)
    }

    @Test fun aSingleLineAboveDoesNotTearAParagraphApart() {
        val s = rawPage("gaps.pdf", listOf(700 to "This one line is all that there is of it and it is long enough to be full", 680 to "Here a new paragraph starts, which has two lines that belong to each", 666 to "other because they stand closer").joinToString("\n") { (y, t) -> "BT /F1 12 Tf 72 $y Td ($t) Tj ET" })
        val line = s.text.lines(0).first { "Here" in it.text }
        assertTrue(line.canEditParagraph)
        assertTrue(s.text.paragraph(line).text, "belong to each other" in s.text.paragraph(line).text && "all that" !in s.text.paragraph(line).text)
    }

    private val box = Formula("\\int_{0}^{1}x", 0f, -900f, 1500f, 2300f, "0 -900 m 1500 -900 l 1500 1400 l 0 1400 l h f", "<m:oMath xmlns:m=\"m\"><m:r><m:t>x&lt;1</m:t></m:r></m:oMath>")

    /** A formula stands in the line like a letter: it wraps, stays when the words around it change, and can be taken out again. */
    @Test fun formulasStandWithinTheText() {
        val words = listOf("We take the value of the whole field over the closed area here", "and find that it is as large as the flow which goes in and out", "of it at the same time.", "The next paragraph must not be touched by any of this at all.")
        var s = rawPage("formula.pdf", words.withIndex().joinToString("\n") { (i, t) -> "BT /F1 12 Tf 72 ${700 - i * 15 - if (i == 3) 60 else 0} Td ($t) Tj ET" })
        fun change(find: String, added: Map<Int, Formula> = emptyMap(), to: (String) -> String) {
            val p = s.text.paragraph(s.text.lines(0).first { find in it.text })
            s.text.replace(p, to(p.text), added = added)
        }
        val code = s.text.nextFormula(0)
        val sign = String(Character.toChars(code))
        change("closed", mapOf(code to box)) { it.replace("closed", "closed $sign") }
        assertEquals(mapOf(code to box.latex), s.text.lines(0).first { "closed" in it.text }.formulas)
        s = s.savedCopy()
        change("closed") { it.replace("whole ", "whole and very wide ") }
        val all = s.text.lines(0)
        val line = all.first { sign in it.text }
        assertEquals("${lines(s)}", 1, all.count { sign in it.text })
        // Its ink stays clear of the lines around it.
        for (other in all) if (other !== line) assertTrue("${lines(s)}", other.rect.y1 < line.rect.y0 + 4 || other.rect.y0 > line.rect.y1 - 4)
        assertTrue("${lines(s)}", "The next paragraph must not be touched by any of this at all." in lines(s))
        assertFalse(s.plainText(0).any(Char::isSurrogate))
        assertEquals(code + 1, s.text.nextFormula(0))

        val folder = File(dir, "word")
        val docx = java.io.ByteArrayOutputStream()
        WordExport(folder).use { it.add(s, 0); it.write(docx) }
        val xml = java.util.zip.ZipInputStream(docx.toByteArray().inputStream()).use { zip -> generateSequence { zip.nextEntry }.first { it.name == "word/document.xml" }; zip.readBytes().decodeToString() }
        assertTrue(xml, "<m:oMath><m:r><m:t>x&lt;1</m:t></m:r></m:oMath>" in xml)

        change("closed") { it.replace("$sign ", "") }
        assertTrue("${lines(s)}", s.text.lines(0).none { sign in it.text || it.formulas.isNotEmpty() })
        assertTrue("${lines(s)}", "wide field over the closed area" in lines(s).joinToString(" "))
    }

    @Test fun theNextCellStaysWhenTextGetsShorter() {
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }) }
        val body = listOf("The" to 72, "cat" to 110, "sat" to 143).joinToString("\n") { (t, x) -> "BT /F1 14 Tf $x 700 Td ($t) Tj ET" }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, body))
        val file = File(dir, "row.pdf").also { pdf.save(it.path, "") }
        pdf.destroy()
        val s = session(file)
        fun left() = s.search(0, "cat", SearchOptions()).single().quads.minOf { it.ul.x }
        assertEquals(listOf("The", "cat", "sat"), s.text.lines(0).map { it.text.trim() })
        val before = left()
        s.editLine("The", { it.replace("The", "A") })
        assertEquals(before, left(), 0.01f)
        s.editLine("A", { it.replace("A", "") })
        assertEquals(before, left(), 0.01f)
    }

    /** Some programs put whole pages into a drawing, and the same drawing can be on several pages. */
    @Test fun textWithinADrawingStaysInItsPlace() {
        val pdf = PDFDocument()
        val fonts = pdf.newDictionary().apply { put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) }) }
        val form = pdf.addStream("BT /F1 14 Tf 72 700 Td (One good title) Tj 0 -60 Td (The text) Tj 0 -40 Td (The end) Tj ET")
        form.put("Type", pdf.newName("XObject"))
        form.put("Subtype", pdf.newName("Form"))
        form.put("BBox", pdf.newArray().apply { listOf(0, 0, 595, 842).forEach { append(pdf.newInteger(it)) } })
        form.put("Resources", fonts)
        repeat(2) {
            val res = pdf.newDictionary().apply { put("XObject", pdf.newDictionary().apply { put("Fm0", form) }) }
            pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, "q 0.9 0 0 0.9 10 20 cm /Fm0 Do Q"))
        }
        val file = File(dir, "drawing.pdf").also { pdf.save(it.path, "") }
        pdf.destroy()
        val s = session(file)
        val other = s.pixels(1)
        s.editLine("title", { it.replace("good", "excellent") })
        s.editLine("The text", { "$it here" })
        val after = s.savedCopy()
        assertEquals(listOf("One excellent title", "The text here", "The end"), after.text.lines(0).map { it.text.trim() })
        assertEquals(listOf("One good title", "The text", "The end"), after.text.lines(1).map { it.text.trim() })
        assertArrayEquals(other, after.pixels(1))
    }

    @Test fun deletesLineAndAppliesStyle() {
        val s = session(textPdf(listOf("Keep me", "Delete me", "Style me")))
        s.editLine("Delete", { "" })
        assertFalse(s.plainText(0).contains("Delete"))
        s.editLine("Style", { it }, StyleOverride(bold = true, size = 20f, color = 0xFF0000, family = FontFamily.SERIF))
        val line = s.text.lines(0).single { it.text.contains("Style") }
        assertEquals(20f, line.style.size, 0.01f)
        assertEquals(0xFF0000, line.style.color)
        assertTrue(line.style.bold)
        assertEquals(FontFamily.SERIF, line.style.family)
        assertTrue(s.plainText(0).contains("Keep me"))
    }

    @Test fun paragraphReflows() {
        val s = session(textPdf(listOf("The quick brown fox jumps over", "the lazy dog and runs away", "into the dark forest")))
        val line = s.text.lines(0).first()
        assertTrue(line.canEditParagraph)
        val p = s.text.paragraph(line)
        assertEquals("The quick brown fox jumps over the lazy dog and runs away into the dark forest", p.text)
        s.text.replace(p, p.text.replace("quick", "extraordinarily quick and clever"))
        val after = s.text.lines(0)
        assertTrue(after.size >= 4)
        assertTrue(after.all { it.rect.x1 <= p.rect.x1 + 1f && abs(it.rect.x0 - p.rect.x0) < 1f })
        assertEquals(18f, after[1].rect.centerY - after[0].rect.centerY, 0.6f)
        assertEquals(p.text.replace("quick", "extraordinarily quick and clever"), after.joinToString(" ") { it.text.trim() })
    }

    /** Like a browser prints: flipped space, clipped to the margins, mixed fonts, letters placed one by one. */
    private fun browserPdf(): File {
        val pdf = PDFDocument()
        val fonts = pdf.newDictionary()
        val faces = listOf("Helvetica", "Helvetica-Bold").map { Font(it) }
        faces.forEachIndexed { i, f -> fonts.put("F$i", pdf.addSimpleFont(f, Font.SIMPLE_ENCODING_LATIN)) }
        val ops = StringBuilder("1 0 0 -1 0 842 cm q 72 72 300 698 re W* n\n")
        fun show(face: Int, text: String, x: Float, y: Float, space: Float = 0f): Float {
            var pen = x
            ops.append("BT /F$face 12 Tf 1 0 0 -1 $x $y Tm ")
            text.forEach { c ->
                val w = faces[face].advanceGlyph(faces[face].encodeCharacter(c.code)) * 12 + if (c == ' ') space else 0f
                ops.append("(").append(c).append(") Tj $w 0 Td ")
                pen += w
            }
            ops.append("ET\n")
            return pen
        }
        fun justified(text: String, y: Float) {
            val natural = text.sumOf { faces[0].advanceGlyph(faces[0].encodeCharacter(it.code)) * 12.0 }.toFloat()
            show(0, text, 72f, y, (300f - natural) / text.count { it == ' ' })
        }
        show(1, "Contract No 128", 72f, 100f)
        val x = show(1, "Seller", 72f, 140f)
        show(0, " and the buyer agree on the delivery terms", x, 140f)
        show(0, "that are listed in the table below this text.", 72f, 156f)
        show(0, "Short one.", 72f, 172f)
        justified("Payment is due within five bank days after the last", 210f)
        justified("delivery and each late day costs a fixed fee that", 226f)
        show(0, "both sides accept.", 72f, 242f)
        ops.append("Q")
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, pdf.newDictionary().apply { put("Font", fonts) }, ops.toString()))
        return File(dir, "browser.pdf").also {
            pdf.save(it.path, "")
            pdf.destroy()
        }
    }

    @Test fun findsParagraphsInBrowserPdf() {
        val s = session(browserPdf())
        val lines = s.text.lines(0)
        val texts = lines.map { s.text.paragraph(it).text }.distinct()
        assertEquals(
            listOf(
                "Contract No 128",
                "Seller and the buyer agree on the delivery terms that are listed in the table below this text.",
                "Short one.",
                "Payment is due within five bank days after the last delivery and each late day costs a fixed fee that both sides accept.",
            ),
            texts,
        )
    }

    @Test fun editsBrowserPdfInPlace() {
        val s = session(browserPdf())
        s.editLine("Contract", { it.replace("128", "777/A") })
        fun reflow(find: String, change: (String) -> String) {
            val p = s.text.paragraph(s.text.lines(0).first { it.text.contains(find) })
            s.text.replace(p, change(p.text))
        }
        reflow("Seller") { it.replace("delivery terms", "new and longer delivery terms") }
        reflow("Payment") { it.replace("five", "ten") }
        val out = s.savedCopy()
        val text = out.plainText(0).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        // Order in the file is still reading order, and no stray spaces or lines are left behind.
        assertEquals(
            "Contract No 777/A Seller and the buyer agree on the new and longer delivery terms that are listed in the table " +
                "below this text. Short one. Payment is due within ten bank days after the last delivery and each late day costs a fixed fee " +
                "that both sides accept.",
            text,
        )
        val payment = out.text.lines(0).first { it.text.contains("Payment") }
        assertEquals("justified line still ends at the margin", 372f, payment.rect.x1, 1.5f)
        assertTrue(out.text.lines(0).all { it.rect.x1 < 374f })
        assertTrue(out.text.lines(0).first { it.text.contains("Contract") }.style.bold)
    }

    @Test fun appendingToALineKeepsItsFont() {
        val s = session(browserPdf())
        s.editLine("Short one", { "$it Another." })
        assertEquals("Short one. Another.", s.text.lines(0).single { it.text.contains("Short") }.text.trim())
    }

    @Test fun editsTextOnRotatedPage() {
        val s = session(textPdf(listOf("Rotated words"), rotate = 90))
        val before = s.text.lines(0).single()
        s.text.replace(before, "Rotated letters")
        val after = s.savedCopy().text.lines(0).single()
        assertEquals("Rotated letters", after.text.trim())
        assertEquals(before.rect.x0, after.rect.x0, 1.5f)
        assertEquals(before.rect.y0, after.rect.y0, 0.5f)
    }

    @Test fun textEditKeepsLinksNotesAndPendingRedactions() {
        val s = session(textPdf(listOf("Click here please")))
        val word = s.search(0, "here", SearchOptions()).single().quads
        s.edit("link") { s.pdfPage(0).createLink(word[0].bounds.toFitz(), "https://example.org") }
        s.annotations.addFreeText(0, PPoint(80f, 88f), "note above", style)
        s.annotations.addMarkup(0, AnnotKind.REDACT, s.search(0, "please", SearchOptions()).single().quads, style)
        s.editLine("Click", { it.replace("Click", "Tap") })
        assertEquals(1, s.links(0).size)
        assertEquals(listOf(AnnotKind.FREE_TEXT, AnnotKind.REDACT).toSet(), s.annotations.list(0).map { it.kind }.toSet())
        assertTrue(s.plainText(0).contains("Tap here please"))
    }

    @Test fun refusesLettersNoFontHasAndLeavesTextAlone() {
        val s = session(textPdf(listOf("Hello")))
        val e = assertThrows(UnsupportedGlyphException::class.java) { s.editLine("Hello", { "Hello 漢字" }) }
        assertEquals("漢字", e.characters)
        assertTrue(s.plainText(0).contains("Hello"))
        assertFalse(s.isDirty)
    }

    /** Printed by a browser: Times with letters of formulas (above U+FFFF), raised and lowered numbers. */
    private fun PdfSession.editParagraph(find: String, change: (String) -> String, o: StyleOverride = StyleOverride()) {
        val p = text.paragraph(text.lines(0).first { find in it.text })
        text.replace(p, change(p.text), o)
    }

    @Test fun editsTextAroundFormulaLetters() {
        val s = session(TestEnv.sample("formula.pdf"))
        // Read letter by letter: a desktop Java garbles such letters in whole strings from native code.
        fun PdfSession.printed() = text.lines(0).joinToString(" ") { it.text.trim() }
        val font = s.text.lines(0).first().style.fontName
        s.editParagraph("vector", { it.replace("field through", "flow through") })
        assertTrue(s.printed(), s.printed().contains("surface 𝑥𝑦 plane"))
        // The second edit reads what the first one wrote.
        s.editParagraph("vector", { it.replace("smooth", "very smooth ∫∑√∞≤≠→∂∇ 𝑎𝑏𝜋 ℝ") })
        val out = s.savedCopy()
        val text = out.printed()
        assertTrue(text, text.contains("where 𝑥2 + 𝑦2 = 𝑟2 bounds") && text.contains("very smooth ∫∑√∞≤≠→∂∇ 𝑎𝑏𝜋 ℝ everywhere"))
        assertEquals(1, out.search(0, "∑√∞", SearchOptions()).size)
        // Letters the document has already are not swapped for similar ones.
        assertEquals(font, out.text.lines(0).first().style.fontName)
        out.editParagraph("vector", { it.replace("𝑥𝑦", "𝑥𝑧") })
        out.savedCopy().printed().let { assertTrue(it, it.contains("surface 𝑥𝑧 plane")) }
    }

    // latex.pdf: accents that are signs of their own, lines drawn over letters, fractions, roots and large integrals.

    /** How dark every point of the first page is, two for each unit of length. */
    private fun PdfSession.drawn(): Pair<Int, ByteArray> {
        val image = pdfPage(0).toPixmap(com.artifex.mupdf.fitz.Matrix(2f, 2f), ColorSpace.DeviceGray, false)
        return image.stride to image.samples.also { image.destroy() }
    }

    /** The number of points that are clearly different within [area]. */
    private fun changed(a: Pair<Int, ByteArray>, b: Pair<Int, ByteArray>, area: PRect = PRect(0f, 0f, 1000f, 1000f)) = a.second.indices.count { i ->
        area.contains(PPoint(i % a.first / 2f, i / a.first / 2f)) && abs((a.second[i].toInt() and 255) - (b.second[i].toInt() and 255)) > 100
    }

    /** With accents as signs of their own, and without spaces. */
    private fun plain(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).filter { it > ' ' }

    private fun PdfSession.letters() = plain(text.lines(0).joinToString("") { it.text }).groupingBy { it }.eachCount()

    @Test fun formulasLookTheSameWhenTheyAreWrittenAgain() {
        val s = session(TestEnv.sample("latex.pdf"))
        val before = s.drawn()
        for (i in s.text.lines(0).indices) {
            val line = s.text.lines(0)[i]
            s.text.replace(line, line.text, StyleOverride(color = line.style.color))
            val now = changed(before, s.drawn())
            assertTrue("${line.text}: $now points", now < 40)
            s.undo()
        }
    }

    @Test fun noLetterIsLostWhenTextGrowsInAFormula() {
        val s = session(TestEnv.sample("latex.pdf"))
        val before = s.letters()
        val wanted = HashMap(before)
        "eta".forEach { wanted.merge(it, 1, Int::plus) }
        for (i in s.text.lines(0).indices) for (whole in listOf(false, true)) {
            val line = s.text.lines(0)[i].let { if (whole) s.text.paragraph(it) else it }
            val end = line.text.indexOf(' ').let { if (it < 0) line.text.length else it }
            try {
                s.text.replace(line, line.text.take(end) + " eta" + line.text.drop(end))
            } catch (_: NoRoomException) {
                // Then nothing has changed.
                assertEquals(line.text, before, s.letters())
                continue
            }
            assertEquals(line.text, wanted, s.letters())
            s.undo()
        }
    }

    @Test fun linesAndAccentsStayOverTheirLetters() {
        val s = session(TestEnv.sample("latex.pdf"))
        val before = s.drawn()
        val line = s.text.lines(0).single { plain(it.text).startsWith(plain("n̄=")) }
        s.text.replace(line, line.text.replace("cos", "sin"))
        // The first two letters with their bars are where they were.
        val front = PRect(line.rect.x0 - 2, line.rect.y0 - 4, line.rect.x0 + line.style.size * 2.1f, line.rect.y1 + 2)
        assertTrue("${changed(before, s.drawn(), front)}", changed(before, s.drawn(), front) < 12)
        assertTrue(s.text.lines(0).any { plain(it.text) == plain("n̄=īsinα+j̄sinβ+k̄sinγ.") })
        // And so they are after another change and after saving.
        s.text.lines(0).single { plain(it.text).startsWith(plain("n̄=")) }.let { s.text.replace(it, it.text.replaceFirst("sin", "tan")) }
        val out = s.savedCopy()
        assertTrue(out.text.lines(0).any { plain(it.text) == plain("n̄=ītanα+j̄sinβ+k̄sinγ.") })
        assertTrue(changed(before, out.drawn(), front) < 12)
    }

    @Test fun theRestOfAFormulaMakesRoom() {
        val s = session(TestEnv.sample("latex.pdf"))
        fun half(n: Int) = s.text.lines(0).filter { plain(it.text).removePrefix("5xy").startsWith(plain("Ā(P)")) }.sortedBy { it.rect.x0 }[n]
        val second = half(1).rect
        val first = half(0)
        s.text.replace(first, "5xy" + first.text)
        assertTrue("${half(1).rect} $second", half(1).rect.x0 > second.x0 + 8)
        val same = s.text.lines(0).filter { it.rect.y1 > second.y0 && it.rect.y0 < second.y1 && it.text.trim().length > 3 }.sortedBy { it.rect.x0 }
        same.zipWithNext().forEach { (a, b) -> assertTrue("${a.text} ${b.text}", a.rect.x1 <= b.rect.x0 + 1) }
        s.undo()
        assertEquals(second, half(1).rect)
    }

    @Test fun formulasBecomeEquationsOfWord() {
        val out = java.io.ByteArrayOutputStream()
        WordExport(File(dir, "pictures")).use { it.add(session(TestEnv.sample("latex.pdf")), 0); it.write(out, "Formulas") }
        var xml = ""
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip -> while (true) { if ((zip.nextEntry ?: break).name == "word/document.xml") xml = zip.readBytes().decodeToString() } }
        fun count(part: String) = xml.split(part).size - 1
        assertEquals("displays", 3, count("<m:oMathPara>"))
        assertEquals("integrals", 3, count("<m:nary>"))
        assertEquals("double ones", 3, count("m:val=\"∬\""))
        assertEquals("fractions", 2, count("<m:f>"))
        assertEquals("roots", 1, count("<m:rad>"))
        assertEquals("lines over letters", 12, count("<m:bar>"))
        assertEquals("pictures", 0, count("<w:drawing>"))
    }

    /** Text that grows may get a little smaller, but it never covers what stands next to it. */
    @Test fun growingTextStaysClearOfItsNeighbours() {
        fun PdfSession.collisions() = text.lines(0).map { it.rect }.let { all ->
            all.indices.sumOf { i ->
                (i + 1 until all.size).count { j ->
                    val a = all[i]
                    val b = all[j]
                    minOf(a.x1, b.x1) - maxOf(a.x0, b.x0) > 3 && minOf(a.y1, b.y1) - maxOf(a.y0, b.y0) > minOf(a.height, b.height) * 0.5f
                }
            }
        }
        val count = session(TestEnv.sample("formula.pdf")).run { text.lines(0).size }
        for (i in 0 until count) for (whole in listOf(false, true)) {
            val s = session(TestEnv.sample("formula.pdf"))
            val before = s.collisions()
            val line = s.text.lines(0)[i]
            // The letters of a formula have no room for a sentence.
            if (!whole && line.canEditParagraph || line.text.length < 20) continue
            val target = if (whole) s.text.paragraph(line) else line
            s.text.replace(target, target.text + " and some more words".repeat(6))
            assertTrue("${target.text}: ${s.collisions()} > $before", s.collisions() <= before)
        }
    }

    @Test fun keepsRaisedAndLoweredLetters() {
        fun PdfSession.ink(find: String): Pair<Float, Float> {
            val r = search(0, find, SearchOptions(matchCase = true)).first().quads.first().bounds
            val image = pdfPage(0).toPixmap(com.artifex.mupdf.fitz.Matrix(4f, 4f), com.artifex.mupdf.fitz.ColorSpace.DeviceGray, false)
            val samples = image.samples
            val dark = (r.y0.toInt() * 4 - 20 until r.y1.toInt() * 4 + 30).filter { y -> ((r.x0 * 4).toInt()..(r.x1 * 4).toInt()).any { x -> samples[y * image.stride + x].toInt() and 255 < 100 } }
            return dark.first() / 4f to dark.last() / 4f
        }
        val s = session(TestEnv.sample("formula.pdf"))
        val before = s.ink("2O")
        s.editLine("Water", { it.replace("Water", "Clean water") })
        val after = s.ink("2O")
        assertEquals(before.first, after.first, 0.3f)
        assertEquals(before.second, after.second, 0.3f)
        // What is written behind a raised number stands on the line again, and a changed one stays up.
        s.editLine("Clean", { it.replace("m2 in total", "m3 of land in total") })
        val line = s.savedCopy().text.lines(0).single { "Clean" in it.text }
        assertEquals("Clean water is H2O and the area is 5 m3 of land in total.", line.text.trim())
        val quads = s.search(0, "of land", SearchOptions()).first().quads.first().bounds
        val level = s.search(0, "5 m", SearchOptions()).first().quads.first().bounds
        assertEquals(level.y0, quads.y0, 0.5f)
        assertEquals(level.y1, quads.y1, 0.5f)
    }

    @Test fun editingTwiceAfterSaveStillWorks() {
        // The first save trims embedded fonts to the letters used so far.
        val first = session(textPdf(listOf("Alpha")))
        first.editLine("Alpha", { "Beta ə" })
        val second = first.savedCopy()
        second.editLine("Beta", { "Qrafika üçün şrift" })
        val third = second.savedCopy()
        assertTrue(third.plainText(0).contains("Qrafika üçün şrift"))
        // The font goes by its name, not by the path of a file on this phone.
        assertEquals("LiberationSans-Regular", third.text.lines(0).first().style.fontName.substringAfter('+'))
    }

    // ---- Pages --------------------------------------------------------------------------------

    private fun PdfSession.order() = (0 until pageCount).map { plainText(it).trim() }

    @Test fun reordersRotatesInsertsAndDeletesPages() {
        val s = session(textPdf(listOf("A"), listOf("B"), listOf("C")))
        s.pages.move(0, 2)
        assertEquals(listOf("B", "C", "A"), s.order())
        s.pages.delete(listOf(1))
        assertEquals(listOf("B", "A"), s.order())
        s.pages.insertBlank(1)
        assertEquals(listOf("B", "", "A"), s.order())
        s.pages.duplicate(0)
        assertEquals(listOf("B", "B", "", "A"), s.order())
        s.pages.rotate(listOf(0), 90)
        assertEquals(842f, s.pageSizes()[0].width, 0.1f)
        s.pages.insertDocument(4, picturePdf(jpeg()))
        assertEquals(5, s.pageCount)
        assertEquals(5, s.savedCopy().pageCount)
        repeat(6) { s.undo() }
        assertEquals(listOf("A", "B", "C"), s.order())
        assertThrows(IllegalArgumentException::class.java) { s.pages.delete(listOf(0, 1, 2)) }
    }

    @Test fun editingADuplicateLeavesTheOriginalAlone() {
        val s = session(textPdf(listOf("Original")))
        s.pages.duplicate(0)
        s.editLine("Original", { "Changed" })
        assertEquals(listOf("Changed", "Original"), s.order())
    }

    @Test fun mergesAndExtracts() {
        val other = session(textPdf(listOf("X"), listOf("Y")))
        other.annotations.addFreeText(0, PPoint(100f, 300f), "stamped", style)
        other.edit("link") { other.pdfPage(1).createLink(Rect(10f, 10f, 50f, 50f), "https://example.org/a") }
        val merged = File(dir, "other.pdf").also { other.saver.save(it) }
        val s = session(textPdf(listOf("A"), listOf("B")))
        assertEquals(2, s.pages.insertDocument(1, merged))
        assertEquals(4, s.pageCount)
        assertTrue(s.plainText(1).contains("X") && s.plainText(1).contains("stamped"))
        assertEquals(LinkTarget.External("https://example.org/a"), s.links(2).single().target)
        val part = File(dir, "part.pdf")
        s.saver.extract(listOf(3, 0), part)
        assertEquals(listOf("B", "A"), session(part).order())
        assertEquals(4, s.pageCount)
    }

    @Test fun mergingKeepsBothTablesOfContents() {
        fun file(name: String, pages: Int, entries: List<Triple<String, Int, Int>>) = File(dir, "$name.pdf").also { file ->
            val pdf = PDFDocument.openDocument(textPdf(*Array(pages) { listOf("$name$it") }).path) as PDFDocument
            val all = pdf.outlineIterator()
            var depth = 0
            for ((title, page, at) in entries) {
                if (at > depth) { all.prev(); all.down(); depth++ }
                while (at < depth) { all.up(); all.next(); depth-- }
                all.insert(title, pdf.formatLinkURI(LinkDestination.XYZ(0, page, 0f, 100f)), true)
            }
            all.destroy()
            pdf.save(file.path, "")
            pdf.destroy()
        }
        val other = file("x", 3, listOf(Triple("One", 0, 0), Triple("One.One", 1, 1), Triple("One.One.One", 1, 2), Triple("Two", 2, 0)))
        fun PdfSession.contents() = outline().map { "${it.title} ${it.page} ${it.depth}" }
        val own = session(file("a", 2, listOf(Triple("A", 0, 0), Triple("B", 1, 0))))
        assertEquals(3, own.pages.insertDocument(1, other))
        val merged = listOf("A 0 0", "One 1 0", "One.One 2 1", "One.One.One 2 2", "Two 3 0", "B 4 0")
        assertEquals(merged, own.contents())
        assertEquals(merged, own.savedCopy().contents())
        assertEquals(100f, own.outline()[1].y!!, 0.5f)
        own.undo()
        assertEquals(listOf("A 0 0", "B 1 0"), own.contents())
        val plain = session(textPdf(listOf("A")))
        plain.pages.insertDocument(1, other)
        assertEquals(listOf("One 1 0", "One.One 2 1", "One.One.One 2 2", "Two 3 0"), plain.savedCopy().contents())
        plain.pages.insertDocument(0, other)
        assertEquals(listOf("One 0 0", "One.One 1 1", "One.One.One 1 2", "Two 2 0", "One 4 0", "One.One 5 1", "One.One.One 5 2", "Two 6 0"), plain.savedCopy().contents())
    }

    @Test fun whatWasGivenUpIsNotDoneAgain() {
        val s = session(textPdf(listOf("A"), listOf("B")))
        s.pages.delete(listOf(1))
        val first = s.currentStepId()
        s.pages.insertBlank(1)
        s.takeBack(s.currentStepId())
        assertEquals(first, s.currentStepId())
        assertFalse(s.canRedo)
        // An ordinary step before it still comes back, and goes no further.
        s.undo()
        assertTrue(s.canRedo)
        s.redo()
        assertEquals(1, s.pageCount)
        assertFalse(s.canRedo)
    }

    @Test fun ocrLayerIsSearchableAndInvisible() {
        val s = session(picturePdf(jpeg(600, 800)))
        assertFalse(s.hasText(0))
        val before = s.pixels(0)
        val rect = PRect(100f, 200f, 180f, 220f)
        s.pages.addTextLayer(mapOf(0 to listOf(OcrWord("Müqavilə", rect), OcrWord("nömrəsi", PRect(190f, 200f, 260f, 220f)))))
        assertArrayEquals(before, s.pixels(0))
        val hit = s.savedCopy().search(0, "müqavilə nömrəsi", SearchOptions()).single().quads.first().bounds
        assertEquals(rect.x0, hit.x0, 2f)
        assertTrue("$hit", hit.x1 in 176f..262f && hit.centerY in 195f..225f)
    }

    @Test fun picturesStandUprightHoweverTheyWereTaken() {
        val (red, green, blue, yellow) = listOf(0xE02020, 0x20C030, 0x3040E0, 0xF0E030)
        val quarters = Picture.ofPixels(IntArray(60 * 40) { i -> if (i / 60 < 20) if (i % 60 < 30) red else green else if (i % 60 < 30) blue else yellow }, 60, 40)
        // What is seen at the top left, top right, bottom right and bottom left.
        val seen = listOf(
            listOf(red, green, yellow, blue), listOf(green, red, blue, yellow), listOf(yellow, blue, red, green), listOf(blue, yellow, green, red),
            listOf(red, blue, yellow, green), listOf(blue, red, green, yellow), listOf(yellow, green, red, blue), listOf(green, yellow, blue, red),
        )
        val turned = { o: Int -> quarters.run { Picture(width, height, channels, bits, isJpeg, data, orientation = o) } }
        for (layout in PictureLayout.entries) {
            val file = File(dir, "upright-$layout.pdf")
            PicturePdf(file.outputStream(), layout).use { pdf ->
                for (o in 1..8) for (turns in 0..3) pdf.add(turned(o), turns)
                pdf.finish()
            }
            val s = session(file)
            assertEquals(32, s.pageCount)
            for (o in 1..8) for (turns in 0..3) {
                val page = (o - 1) * 4 + turns
                val size = s.pageSizes()[page]
                assertEquals("$o $turns", if ((o >= 5) xor (turns % 2 == 1)) 595f else 842f, size.width, 0.01f)
                val w = size.width.toInt()
                val h = size.height.toInt()
                val px = s.pixels(page)
                val found = listOf(0.3f to 0.3f, 0.7f to 0.3f, 0.7f to 0.7f, 0.3f to 0.7f).map { (x, y) -> px[(y * h).toInt() * w + (x * w).toInt()] and 0xffffff }
                assertEquals("$layout $o $turns", List(4) { seen[o - 1][Math.floorMod(it - turns, 4)] }, found)
                if (layout == PictureLayout.A4_BORDER) assertEquals("nothing drawn", 0, px[20 * w + 20])
                if (layout != PictureLayout.PICTURE) assertEquals(595f + 842f, size.width + size.height, 0.01f)
            }
        }
    }

    @Test fun takesJpegsAsTheyAre() {
        val plain = jpeg(60, 40)
        // What a camera adds: how it was held, with a place that is nobody's business, and a second picture.
        val exif = "Exif\u0000\u0000II*\u0000\u0008\u0000\u0000\u0000\u0001\u0000\u0012\u0001\u0003\u0000\u0001\u0000\u0000\u0000\u0006\u0000\u0000\u0000\u0000\u0000\u0000\u0000SECRET".toByteArray(Charsets.ISO_8859_1)
        val camera = plain.copyOf(2) + byteArrayOf(0xff.toByte(), 0xe1.toByte(), 0, (exif.size + 2).toByte()) + exif + plain.drop(2) + plain
        val picture = checkNotNull(Picture.ofJpeg(camera))
        assertEquals(6, picture.orientation)
        assertEquals(40 to 60, picture.shownWidth to picture.shownHeight)
        assertTrue(picture.data.size <= plain.size)
        assertFalse("SECRET" in String(picture.data, Charsets.ISO_8859_1))
        assertNull("cut off", Picture.ofJpeg(plain.copyOf(plain.size - 40)))
        assertNull(Picture.ofJpeg("no picture".toByteArray()))
        val size = session(picturePdf(camera)).pageSizes().single()
        assertTrue("$size", size.height > size.width)
    }

    /** Hundreds of photos need no more memory than one, because every picture leaves for the file at once. */
    @Test fun writesFiveHundredPictures() {
        val picture = checkNotNull(Picture.ofJpeg(jpeg(600, 800)))
        val file = File(dir, "many.pdf")
        PicturePdf(file.outputStream()).use { pdf ->
            repeat(500) { pdf.add(picture, it) }
            pdf.finish()
        }
        val s = session(file)
        assertEquals(500, s.pageCount)
        assertEquals(842f, s.pageSizes()[499].width, 0.01f)
        s.pages.addTextLayer(mapOf(499 to listOf(OcrWord("sonuncu", PRect(100f, 200f, 180f, 220f)))))
        assertTrue(s.savedCopy().plainText(499).contains("sonuncu"))
    }

    @Test fun keepsEveryPixelOfDrawings() {
        val r = java.util.Random(7)
        val w = 97
        val h = 50
        val colour = IntArray(w * h) { if (it % 3 == 0) r.nextInt(0x1000000) else (it % w) * 0x020102 }
        val grey = ByteArray(w * h) { (it * 255 / (w * h)).toByte() }
        val file = File(dir, "exact.pdf")
        PicturePdf(file.outputStream()).use { pdf ->
            pdf.add(Picture.ofPixels(colour, w, h))
            pdf.add(Picture.ofPixels(IntArray(w * h) { (it % 256) * 0x010101 }, w, h))
            pdf.add(Picture.ofGrey(grey, w, h))
            pdf.finish()
        }
        val doc = com.artifex.mupdf.fitz.Document.openDocument(file.path) as PDFDocument
        fun pixels(page: Int) = doc.loadImage(doc.findPage(page).get("Resources").get("XObject").get("Im0")).toPixmap()
        val a = pixels(0)
        assertEquals(colour.map { listOf(it shr 16 and 0xff, it shr 8 and 0xff, it and 0xff) }.flatten(), a.samples.map { it.toInt() and 0xff })
        assertEquals(List(w * h) { it % 256 }, pixels(1).samples.map { it.toInt() and 0xff })
        assertEquals(List(w * h) { ((grey[it].toInt() and 0xff) * 15 + 127) / 255 * 17 }, pixels(2).samples.map { it.toInt() and 0xff })
        doc.destroy()
    }

    // ---- Saving -------------------------------------------------------------------------------

    @Test fun undoStillWorksAfterSaving() {
        val s = session(textPdf(listOf("One")))
        s.editLine("One", { "Two" })
        s.saver.save(File(dir, "a.pdf"))
        s.saver.markSaved()
        assertFalse(s.isDirty)
        s.undo()
        assertTrue(s.isDirty)
        assertEquals("One", s.plainText(0).trim())
        s.redo()
        assertFalse(s.isDirty)
        s.undo()
        s.editLine("One", { "Three" })
        assertTrue(s.isDirty)
        assertEquals("Three", s.savedCopy().plainText(0).trim())
    }

    /** MuPDF remembers fonts and pictures it has added, also those that an undo has taken out of the document again. */
    @Test fun whatWasUndoneCanBeAddedAgain() {
        val picture = jpeg()
        val at = PPoint(300f, 500f)
        val steps = mapOf<String, (PdfSession) -> Unit>(
            "line" to { s -> s.text.lines(0).first().let { s.text.replace(it, "Şəhərin ölçüsü") } },
            "text" to { s -> s.annotations.addFreeText(0, at, "Şəhər", style) },
            "stamp" to { s -> s.annotations.addStamp(0, "Approved", at) },
            "picture" to { s -> s.annotations.addImage(0, picture, at, 0.3f) },
            "page" to { s -> s.pages.insertDocument(0, picturePdf(picture)) },
        )
        for ((name, step) in steps) {
            val s = session(textPdf(listOf("Hello world", "Second line")))
            val before = s.pixels(0)
            step(s)
            val after = s.pixels(0)
            assertFalse(name, before.contentEquals(after))
            repeat(2) {
                s.undo()
                assertArrayEquals(name, before, s.pixels(0))
                step(s)
                assertArrayEquals("$name again", after, s.pixels(0))
            }
            s.undo()
            s.redo()
            assertArrayEquals("$name redone", after, s.pixels(0))
            val saved = s.savedCopy()
            assertEquals(name, s.plainText(0), saved.plainText(0))
            assertTrue(name, saved.pixels(0).zip(after.asIterable()).count { (a, b) -> (0..16 step 8).any { abs((a shr it and 255) - (b shr it and 255)) > 24 } } < 20)
        }
    }

    /** A signed file is only appended to, and what was undone must not be left in it for others to find. */
    @Test fun anUndonePictureIsNotInTheSignedFile() {
        val s = session(signedPdf())
        s.annotations.addImage(0, jpeg(), PPoint(300f, 300f), 0.3f)
        s.undo()
        s.annotations.addNote(0, PPoint(100f, 100f), "note", style)
        val out = File(dir, "signed-out.pdf")
        s.saver.save(out)
        val before = s.file.readBytes()
        val after = out.readBytes()
        assertTrue(after.size > before.size && after.copyOf(before.size).contentEquals(before))
        assertFalse(after.toString(Charsets.ISO_8859_1).contains("DCTDecode"))
        // One that is still there does get written.
        val kept = session(signedPdf()).apply { annotations.addImage(0, jpeg(), PPoint(300f, 300f), 0.3f); undo(); annotations.addImage(0, jpeg(), PPoint(300f, 300f), 0.3f); saver.save(out) }
        assertTrue(kept.saver.needsReopen && out.readBytes().toString(Charsets.ISO_8859_1).contains("DCTDecode"))
        assertEquals(1, session(out).annotations.list(0).count { it.kind == AnnotKind.STAMP })
    }

    private fun signedPdf(): File {
        val objects = listOf(
            "<</Type/Catalog/Pages 2 0 R/AcroForm<</Fields[4 0 R]/SigFlags 3>>>>", "<</Type/Pages/Kids[3 0 R]/Count 1>>",
            "<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Annots[4 0 R]>>",
            "<</Type/Annot/Subtype/Widget/FT/Sig/T(S1)/Rect[72 600 200 640]/P 3 0 R/V 5 0 R>>",
            "<</Type/Sig/Filter/Adobe.PPKLite/SubFilter/adbe.pkcs7.detached/ByteRange[0 10 20 10]/Contents<00>>>",
        )
        val text = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, o -> text.length.also { text.append("${i + 1} 0 obj\n$o\nendobj\n") } }
        val start = text.length
        text.append("xref\n0 6\n0000000000 65535 f \n")
        offsets.forEach { text.append("%010d 00000 n \n".format(java.util.Locale.ROOT, it)) }
        text.append("trailer<</Size 6/Root 1 0 R>>\nstartxref\n$start\n%%EOF")
        return File(dir, "signed${System.nanoTime()}.pdf").apply { writeText(text.toString(), Charsets.ISO_8859_1) }
    }

    @Test fun savesLongOutlines() {
        // Each entry points to the next one, which made a naive copy run out of stack.
        val pdf = PDFDocument.openDocument(textPdf(listOf("x")).path) as PDFDocument
        val items = List(30_000) { pdf.createObject() }
        val root = pdf.createObject()
        items.forEachIndexed { i, o ->
            val d = pdf.newDictionary()
            d.put("Title", pdf.newString("t$i"))
            d.put("Parent", root)
            if (i + 1 < items.size) d.put("Next", items[i + 1])
            if (i > 0) d.put("Prev", items[i - 1])
            o.writeObject(d)
        }
        root.writeObject(pdf.newDictionary().apply { put("First", items.first()); put("Last", items.last()); put("Count", items.size) })
        pdf.trailer.get("Root").put("Outlines", root)
        val s = session(File(dir, "long.pdf").also { pdf.save(it.path, "") })
        assertTrue(s.saver.keepsHistory)
        assertEquals(30_000, s.outline().size)
        assertEquals(30_000, s.savedCopy().outline().size)
    }

    @Test fun passwordProtectsAndCanBeRemoved() {
        val s = session(textPdf(listOf("Secret")))
        val out = File(dir, "locked.pdf")
        s.saver.save(out, Encryption.Password("şifrə 123"))
        assertThrows(PasswordRequiredException::class.java) { session(out) }
        assertThrows(PasswordRequiredException::class.java) { session(out, "wrong") }
        val locked = session(out, "şifrə 123")
        assertEquals("Secret", locked.plainText(0).trim())
        locked.editLine("Secret", { "Changed" })
        assertEquals("Changed", locked.savedCopy(password = "şifrə 123").plainText(0).trim())
        assertEquals("Changed", locked.savedCopy(Encryption.Remove).plainText(0).trim())
        assertFalse(DocumentSaver.isValidPassword("a,b"))
    }

    @Test fun everyPasswordThatIsTakenOpensTheDocument() {
        // The limit is 127 bytes, and an "ə" has two.
        assertFalse(DocumentSaver.isValidPassword("ə".repeat(64)))
        assertFalse(DocumentSaver.isValidPassword("\"ab"))
        val out = File(dir, "odd.pdf")
        for (password in listOf("ə".repeat(63) + "a", "a".repeat(127), "a=b", " a b ", "a\"b'", "yes", "garbage=4", "a\\b", "x\u00a0😀")) {
            assertTrue(DocumentSaver.isValidPassword(password))
            session(textPdf(listOf("Secret"))).saver.save(out, Encryption.Password(password))
            assertThrows(password, PasswordRequiredException::class.java) { session(out, password.dropLast(1)) }
            assertEquals(password, "Secret", session(out, password).plainText(0).trim())
        }
    }

    @Test fun theOnlyLinkOfAPageStaysOverEditedText() {
        val s = session(textPdf(listOf("Click here")))
        s.edit("Link") { s.pdfPage(0).createLink(com.artifex.mupdf.fitz.Rect(40f, 40f, 400f, 120f), "https://example.org") }
        s.reloadPage(0)
        assertEquals(1, s.links(0).size)
        s.editLine("Click here", { "Tap here" })
        assertEquals(1, s.links(0).size)
        assertEquals(1, s.savedCopy().links(0).size)
    }

    @Test fun pagesKeepTheirKeysWhereverTheyGo() {
        val s = session(textPdf(listOf("a"), listOf("b"), listOf("c")))
        val (a, b, c) = s.pageKeys()
        assertEquals(3, setOf(a, b, c).size)
        s.pages.move(0, 2)
        assertEquals(listOf(b, c, a), s.pageKeys())
        s.pages.delete(listOf(1))
        assertEquals(listOf(b, a), s.pageKeys())
        s.pages.duplicate(0)
        assertEquals(listOf(b, a), s.pageKeys().let { listOf(it[0], it[2]) })
        assertEquals(3, s.pageKeys().toSet().size)
        repeat(3) { s.undo() }
        assertEquals(listOf(a, b, c), s.pageKeys())
        // Changing a page does not make another one of it.
        s.editLine("a", { "changed" })
        s.pages.rotate(listOf(1), 90)
        assertEquals(listOf(a, b, c), s.pageKeys())
    }

    @Test fun onlyWhatWasWrittenCountsAsSaved() {
        val s = session(textPdf(listOf("One"), listOf("Two")))
        s.editLine("One", { "First" })
        s.saver.save(File(dir, "x.pdf"))
        val written = s.saver.state
        s.pages.rotate(listOf(0), 90)
        s.saver.markSaved(written)
        assertTrue(s.isDirty)
        s.undo()
        assertFalse(s.isDirty)
    }

    @Test fun editedFontsStaySmall() {
        val s = session(textPdf(listOf("Tiny")))
        s.editLine("Tiny", { "Kiçik fayl ə" })
        val out = File(dir, "small.pdf").also { s.saver.save(it) }
        assertTrue("${out.length()}", out.length() < 60_000)
    }

    @Test fun metadataRoundTrips() {
        val s = session(textPdf(listOf("x")))
        s.setInfo("Başlıq", "Müəllif", "", "a, b")
        val info = s.savedCopy().info()
        assertEquals("Başlıq", info.title)
        assertEquals("Müəllif", info.author)
        assertEquals("a, b", info.keywords)
    }

    // ---- Forms --------------------------------------------------------------------------------

    private fun formPdf(): File = Samples.form(File(dir, "form.pdf"))

    @Test fun fillsForms() {
        val s = session(formPdf())
        val fields = s.forms.fields(0)
        assertEquals(listOf(FieldKind.TEXT, FieldKind.CHECKBOX, FieldKind.COMBO), fields.map { it.kind })
        s.forms.setText(fields[0], "Əli Şükürov")
        s.forms.toggle(fields[1])
        s.forms.setChoice(fields[2], "Gəncə")
        val out = s.savedCopy()
        val saved = out.forms.fields(0)
        assertEquals("Əli Şükürov", saved[0].value)
        assertEquals("Yes", saved[1].value)
        assertEquals("Gəncə", saved[2].value)
        out.annotations.flatten()
        assertTrue(out.plainText(0), out.plainText(0).contains("Əli Şükürov"))
        assertEquals(0, out.forms.fields(0).size)
    }

    /** What is chosen is found among the options also when the file calls it by another name. */
    @Test fun knowsWhatIsChosenByItsOtherName() {
        val s = session(formPdf())
        s.edit("Options") { pdf ->
            val field = s.pdfPage(0).widgets!![2].`object`
            field.put("Opt", pdf.newArray().apply {
                for ((code, name) in listOf("BA" to "Bakı", "GA" to "Gəncə")) append(pdf.newArray().apply { append(pdf.newString(code)); append(pdf.newString(name)) })
            })
            field.put("V", pdf.newString("GA"))
        }
        val city = s.forms.fields(0)[2]
        assertEquals(listOf("Bakı", "Gəncə"), city.options)
        assertEquals("Gəncə", city.value)
    }

    /** A field that is on two pages shows the same on both, and those who draw the pages are told which. */
    @Test fun aFieldOnTwoPagesChangesOnBoth() {
        val s = session(Samples.sharedField(File(dir, "shared.pdf")))
        val empty = (0..2).map { s.pixels(it) }
        assertEquals(listOf(2), s.forms.setText(s.forms.fields(0).single(), "Bakı"))
        assertEquals("Bakı", s.forms.fields(2).single().value)
        val full = (0..2).map { s.pixels(it) }
        assertEquals(listOf(false, true, false), (0..2).map { empty[it].contentEquals(full[it]) })
        assertArrayEquals(full[0], full[2])
        assertEquals("Any page may be another one again", emptySet<Int>(), s.undo())
        for (p in 0..2) assertArrayEquals("$p", empty[p], s.pixels(p))
        assertEquals("Only this one", emptyList<Int>(), session(formPdf()).run { forms.setText(forms.fields(0)[0], "Ad") })
    }

    /** Only the pages that undo and redo name are drawn again, so no other one may look different. */
    @Test fun undoSaysWhichPagesItChanges() {
        val s = session(TestEnv.sample("avionika.pdf"))
        val before = (0 until s.pageCount).map { s.pixels(it) }
        s.annotations.addShape(1, AnnotKind.SQUARE, PRect(100f, 300f, 200f, 350f), style)
        val marked = s.pixels(1)
        s.pages.rotate(listOf(0), 90)
        assertEquals("Pages were turned", emptySet<Int>(), s.undo())
        assertEquals(setOf(1), s.undo())
        for ((i, p) in before.withIndex()) assertArrayEquals("Page $i", p, s.pixels(i))
        assertEquals(setOf(1), s.redo())
        assertArrayEquals(marked, s.pixels(1))
        assertArrayEquals(before[0], s.pixels(0))
    }

    // ---- Black paper --------------------------------------------------------------------------

    private fun PdfSession.oled(page: Int) = shown(page, 1f, true)

    /** The colours of the page as it is shown, by their place on it times [scale]. */
    private fun PdfSession.shown(page: Int, scale: Float, oled: Boolean): (Int, Int) -> Int {
        val size = pageSize(page)
        val w = (size.width * scale).toInt()
        val pix = Pixmap(ColorSpace.DeviceRGB, 0, 0, w, (size.height * scale).toInt(), false)
        pix.clear(if (oled) 0 else 255)
        val device = com.artifex.mupdf.fitz.DrawDevice(pix)
        draw(page, device, scale, null, oled = oled)
        device.close()
        val bytes = pix.samples
        return { x, y -> (0..2).fold(0) { all, i -> all shl 8 or (bytes[(y * w + x) * 3 + i].toInt() and 0xFF) } }
    }

    @Test fun onBlackPaperLettersAreWhiteAndPicturesStay() {
        val pdf = PDFDocument()
        val picture = Pixmap(ColorSpace.DeviceRGB, 0, 0, 40, 40, false).apply { clear(200) }
        val res = pdf.newDictionary().apply {
            put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica-Bold"), Font.SIMPLE_ENCODING_LATIN)) })
            put("XObject", pdf.newDictionary().apply { put("Im0", pdf.addImage(com.artifex.mupdf.fitz.Image(picture))) })
        }
        // A white page drawn as an area, a black title, the picture, a light blue box with writing, and a black bar with white writing.
        val body = """1 1 1 rg 0 0 595 842 re f 0 g BT /F1 60 Tf 72 700 Td (IIII) Tj ET
            q 100 0 0 100 72 500 cm /Im0 Do Q 0.8 0.9 1 rg 300 500 200 100 re f 0 g BT /F1 60 Tf 320 520 Td (II) Tj ET
            0 g 72 300 200 100 re f 1 g BT /F1 60 Tf 90 320 Td (II) Tj ET"""
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, body))
        val s = session(File(dir, "oled.pdf").also { pdf.save(it.path, ""); pdf.destroy() })
        val at = s.oled(0)
        fun lights(x: IntRange, y: Int) = x.count { OledColors.luminance(at(it, y)) > 0.8f }
        assertEquals("paper", 0, at(20, 20))
        assertTrue("title", lights(72..140, 842 - 720) > 15)
        assertEquals("picture", 0xC8C8C8, at(120, 842 - 550))
        assertTrue("box " + at(480, 842 - 550).toString(16), OledColors.luminance(at(480, 842 - 550)) < 0.1f && at(480, 842 - 550) and 0xFF > 20)
        assertTrue("writing in the box", lights(320..360, 842 - 540) > 5)
        assertTrue("dark bar", OledColors.luminance(at(260, 842 - 350)) < 0.05f)
        assertTrue("writing on the bar", lights(90..130, 842 - 340) > 5)
    }

    @Test fun aScannedPageTurnsBlackAsAWhole() {
        val scan = Pixmap(ColorSpace.DeviceRGB, 0, 0, 595, 842, false).apply { clear(250) }
        val writing = com.artifex.mupdf.fitz.DrawDevice(scan)
        val lines = com.artifex.mupdf.fitz.Path().apply { for (y in 100..700 step 20) rect(60, y, 500, y + 6) }
        writing.fillPath(lines, false, com.artifex.mupdf.fitz.Matrix(), ColorSpace.DeviceGray, floatArrayOf(0f), 1f, 0)
        writing.close()
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("XObject", pdf.newDictionary().apply { put("Im0", pdf.addImage(com.artifex.mupdf.fitz.Image(scan))) }) }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, "q 595 0 0 842 0 0 cm /Im0 Do Q"))
        val at = session(File(dir, "scan.pdf").also { pdf.save(it.path, ""); pdf.destroy() }).oled(0)
        assertTrue("paper ${at(20, 20).toString(16)}", OledColors.luminance(at(20, 20)) < 0.01f)
        assertTrue("print ${at(200, 103).toString(16)}", OledColors.luminance(at(200, 103)) > 0.9f)
    }

    /** The words of a scan are written anew in Word; a photograph between them goes along as a picture. */
    @Test fun aPhotographOnAScanReachesWord() {
        val scan = Pixmap(ColorSpace.DeviceRGB, 0, 0, 1190, 1684, false).apply { clear(248) }
        val draw = com.artifex.mupdf.fitz.DrawDevice(scan)
        fun fill(gray: Float, build: com.artifex.mupdf.fitz.Path.() -> Unit) = draw.fillPath(com.artifex.mupdf.fitz.Path().apply(build), false, com.artifex.mupdf.fitz.Matrix(), ColorSpace.DeviceGray, floatArrayOf(gray), 1f, 0)
        fill(0.1f) { for (y in 200..600 step 40) for (x in 120..1000 step 24) rect(x, y, x + 14, y + 14) }
        for (i in 0 until 40) for (k in 0 until 60) fill((i * 37 + k * 53 + i * k) % 17 / 22f) { rect(300 + k * 10, 800 + i * 10, 310 + k * 10, 810 + i * 10) }
        draw.close()
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply {
            put("XObject", pdf.newDictionary().apply { put("Im0", pdf.addImage(com.artifex.mupdf.fitz.Image(scan))) })
            put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) })
        }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, "q 595 0 0 842 0 0 cm /Im0 Do Q BT 3 Tr /F1 12 Tf 60 730 Td (Words that were read from the picture of this page) Tj ET"))
        val s = session(File(dir, "photo.pdf").also { pdf.save(it.path, ""); pdf.destroy() })
        val docx = java.io.ByteArrayOutputStream()
        WordExport(File(dir, "photo")).use { it.add(s, 0); it.write(docx) }
        val parts = java.util.zip.ZipInputStream(docx.toByteArray().inputStream()).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() } }
        assertTrue("Words that were read" in parts.getValue("word/document.xml").decodeToString())
        val extent = Regex("""<wp:extent cx="(\d+)" cy="(\d+)"""").findAll(parts.getValue("word/document.xml").decodeToString()).single()
        // 300 x 200 points, with the edge of the cells it is looked for in.
        assertEquals(300f, extent.groupValues[1].toInt() / 12700f, 25f)
        assertEquals(200f, extent.groupValues[2].toInt() / 12700f, 25f)
        assertEquals(1, parts.keys.count { it.startsWith("word/media/") })
    }

    /** On black paper a picture that is dragged over a scan keeps its colours, although the scan itself turns. */
    @Test fun aPictureOverAScanKeepsItsColours() {
        val print = Pixmap(ColorSpace.DeviceRGB, 0, 0, 595, 842, false).apply { clear(250) }
        val pdf = PDFDocument()
        val res = pdf.newDictionary().apply { put("XObject", pdf.newDictionary().apply { put("Im0", pdf.addImage(com.artifex.mupdf.fitz.Image(print))) }) }
        pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, "q 595 0 0 842 0 0 cm /Im0 Do Q"))
        val s = session(File(dir, "paper.pdf").also { pdf.save(it.path, ""); pdf.destroy() })
        assertTrue(OledColors.luminance(s.oled(0)(20, 20)) < 0.01f)
        val id = s.annotations.addImage(0, jpeg(), PPoint(130f, 120f), 0.1f)
        val alone = Pixmap(ColorSpace.DeviceBGR, 0, 0, 595, 842, true).apply { clear() }
        com.artifex.mupdf.fitz.DrawDevice(alone).let { s.annotations.draw(id, it, 1f, oled = true); it.close() }
        assertEquals(90, alone.pixels[120 * 595 + 130] and 0xFF)
        assertEquals(90, s.oled(0)(130, 120) and 0xFF)
    }

    private fun com.artifex.mupdf.fitz.Path.rect(x0: Int, y0: Int, x1: Int, y1: Int) {
        moveTo(x0.toFloat(), y0.toFloat()); lineTo(x1.toFloat(), y0.toFloat()); lineTo(x1.toFloat(), y1.toFloat()); lineTo(x0.toFloat(), y1.toFloat()); closePath()
    }

    @Test fun listsAttachments() {
        val pdf = PDFDocument.openDocument(textPdf(listOf("x")).path) as PDFDocument
        val buffer = com.artifex.mupdf.fitz.Buffer().apply { writeBytes("hello".toByteArray()) }
        val spec = pdf.addEmbeddedFile("a.txt", "text/plain", buffer, 0L, 0L, true)
        val names = pdf.newArray().apply { append(pdf.newString("a.txt")); append(spec) }
        pdf.trailer.get("Root").put("Names", pdf.newDictionary().apply { put("EmbeddedFiles", pdf.newDictionary().apply { put("Names", names) }) })
        val f = File(dir, "att.pdf").also { pdf.save(it.path, "") }
        val s = session(f)
        assertEquals("a.txt", s.attachments().single().name)
        assertEquals("hello", String(s.attachmentBytes(0)))
    }

    /** Half a download or a careless program: what can be read is shown, and the rest does not keep it from opening. */
    @Test fun damagedPagesDoNotKeepTheOthersFromOpening() {
        val damaged = listOf(
            "9 0 R", "4 0 R", "null", "<< /Type /Page /MediaBox [0 0 0 0] >>", "<< /Type /Page /MediaBox [(a) /b] /Contents 9 0 R /Annots 7 /Resources 8 >>",
            "<< /Type /Page /MediaBox [0 0 300 300] /Annots [null 9 0 R 5 << >> << /Subtype /Link /A 3 >> << /Subtype /Widget /Rect [0] >>] >>",
        )
        for (bad in damaged) {
            val file = File(TestEnv.tempDir, "damaged.pdf")
            file.writeText(
                "%PDF-1.7\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n" +
                    "2 0 obj\n<< /Type /Pages /Count 3 /Kids [3 0 R $bad 5 0 R] >>\nendobj\n" +
                    "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >>\nendobj\n" +
                    "4 0 obj\n(no page)\nendobj\n" +
                    "5 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >>\nendobj\n" +
                    "trailer\n<< /Root 1 0 R /Size 6 >>\n%%EOF\n",
            )
            PdfSession.open(file, null, TestEnv.fonts).use { s ->
                val sizes = s.pageSizes()
                assertTrue("$bad $sizes", sizes.size == s.pageCount && sizes.size >= 2 && sizes.all { it.width > 0 && it.height > 0 })
                assertEquals(bad, s.pageCount, s.pageKeys().size)
                assertEquals(bad, PRect(0f, 0f, 200f, 300f), sizes.first())
            }
        }
    }
}
