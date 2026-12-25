package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.Rect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

/** Making documents smaller, and several of one. */
class ShrinkTest {
    private lateinit var dir: File

    @get:Rule val engineThread = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                var failure: Throwable? = null
                PdfSession.newThread("engine-test") { failure = runCatching { base.evaluate() }.exceptionOrNull() }.apply { start(); join() }
                failure?.let { throw it }
            }
        }
    }

    @Before fun setUp() { dir = File(TestEnv.tempDir, "s${System.nanoTime()}").apply { mkdirs() } }
    @After fun tearDown() { dir.deleteRecursively() }

    /** Something like a photograph: soft colours with a little noise. */
    private fun samples(w: Int, h: Int, channels: Int) = ByteArray(w * h * channels) { i ->
        val x = i / channels % w
        val y = i / channels / w
        val noise = (x * 7919 xor y * 104729) * 2654435761L.toInt() ushr 28
        (128 + 80 * sin(x / 90.0 + i % channels) * sin(y / 70.0) + noise).toInt().coerceIn(0, 255).toByte()
    }

    private fun PDFDocument.picture(w: Int, h: Int, space: String, bits: Int = 8, change: PDFObject.() -> Unit = {}): PDFObject {
        val data = if (bits == 1) ByteArray((w + 7) / 8 * h) { (it * 31 % 251).toByte() } else samples(w, h, if (space == "DeviceGray") 1 else 3)
        return addStream(Buffer().apply { writeBytes(data) }).apply {
            put("Type", newName("XObject")); put("Subtype", newName("Image")); put("Width", w); put("Height", h)
            put("ColorSpace", newName(space)); put("BitsPerComponent", bits)
            change()
        }
    }

    private fun document(name: String, options: String = "compress", vararg pages: (PDFDocument) -> Pair<Map<String, PDFObject>, String>): File {
        val pdf = PDFDocument()
        for (p in pages) {
            val (pictures, body) = p(pdf)
            val res = pdf.newDictionary()
            res.put("Font", pdf.newDictionary().apply { put("F1", pdf.addSimpleFont(Font("Helvetica"), Font.SIMPLE_ENCODING_LATIN)) })
            res.put("XObject", pdf.newDictionary().also { all -> pictures.forEach { (k, v) -> all.put(k, v) } })
            pdf.insertPage(-1, pdf.addPage(Rect(0f, 0f, 595f, 842f), 0, res, body))
        }
        return File(dir, name).also { pdf.save(it.path, options); pdf.destroy() }
    }

    private fun shrunk(file: File, how: Shrink, password: String? = null) = File(dir, "small-$how.pdf").also { to ->
        Shrinker(file, password, how).use { s ->
            repeat(s.pageCount, s::look)
            repeat(s.pictureCount, s::shrink)
            s.save(to)
        }
    }

    private fun draw(file: File, password: String? = null, page: Int = 0): ByteArray = PdfSession.open(file, password, TestEnv.fonts).use {
        val pix = Pixmap(ColorSpace.DeviceRGB, 0, 0, 595, 842, false).apply { clear(255) }
        val device = DrawDevice(pix)
        it.page(page).run(device, Matrix(), null)
        device.close()
        pix.samples
    }

    private fun difference(a: ByteArray, b: ByteArray) = a.indices.sumOf { abs((a[it].toInt() and 255) - (b[it].toInt() and 255)).toLong() } / a.size.toFloat()

    @Test fun largePhotosGetSmallerAndLookTheSame() {
        val file = document("photo.pdf", "compress", { pdf -> mapOf("Im0" to pdf.picture(1800, 1200, "DeviceRGB")) to "q 450 0 0 300 72 400 cm /Im0 Do Q BT /F1 12 Tf 72 700 Td (Words stay words) Tj ET" })
        val sizes = Shrink.entries.map { shrunk(file, it) }
        assertTrue("${file.length()} -> ${sizes.map(File::length)}", sizes[0].length() < file.length() / 3 && sizes[1].length() < sizes[0].length() && sizes[2].length() < sizes[1].length())
        val before = draw(file)
        for (f in sizes) assertTrue("$f ${difference(before, draw(f))}", difference(before, draw(f)) < 3f)
        PdfSession.open(sizes[2], null, TestEnv.fonts).use { assertTrue("Words stay words" in it.plainText(0)) }
        val again = PDFDocument.openDocument(sizes[1].path) as PDFDocument
        val image = again.findPage(0).get("Resources").get("XObject").get("Im0")
        // 450 points are 6.25 inches.
        assertEquals(150 * 6.25f, image.get("Width").asInteger().toFloat(), 2f)
        again.destroy()
    }

    /** Transparency, scans in black and white, and small pictures. */
    @Test fun picturesOfOtherKindsAreNotSpoiled() {
        val file = document("kinds.pdf", "", { pdf ->
            val mask = pdf.picture(300, 300, "DeviceGray")
            mapOf(
                "A" to pdf.picture(900, 900, "DeviceRGB") { put("SMask", mask) }, "B" to pdf.picture(1600, 1600, "DeviceGray", bits = 1),
                "C" to pdf.picture(1000, 1000, "DeviceGray"), "D" to pdf.picture(60, 60, "DeviceRGB"),
                "E" to pdf.picture(700, 700, "DeviceRGB") { put("Mask", pdf.newArray().apply { repeat(6) { push(if (it % 2 == 0) 0 else 40) } }) },
            ) to "0.5 0.7 1 rg 0 0 595 842 re f q 150 0 0 150 50 600 cm /A Do Q q 150 0 0 150 250 600 cm /B Do Q q 150 0 0 150 50 400 cm /C Do Q q 40 0 0 40 250 400 cm /D Do Q q 150 0 0 150 50 200 cm /E Do Q"
        })
        val small = shrunk(file, Shrink.MEDIUM)
        assertTrue("${difference(draw(file), draw(small))}", difference(draw(file), draw(small)) < 2f)
        val pdf = PDFDocument.openDocument(small.path) as PDFDocument
        val all = pdf.findPage(0).get("Resources").get("XObject")
        fun width(name: String) = all.get(name).get("Width").asInteger()
        assertEquals(listOf(312, 1600, 312, 60, 700), listOf("A", "B", "C", "D", "E").map(::width))
        assertEquals(300, all.get("A").get("SMask").get("Width").asInteger())
        assertEquals("DeviceGray", all.get("C").get("ColorSpace").asName())
        pdf.destroy()
    }

    /** The same picture small on one page and large on the next has to be good enough for the large one. */
    @Test fun aPictureIsAsGoodAsItsLargestPlaceNeeds() {
        var shared: PDFObject? = null
        val file = document("twice.pdf", "compress", { pdf -> mapOf("Im0" to pdf.picture(1500, 1500, "DeviceRGB").also { shared = it }) to "q 50 0 0 50 72 400 cm /Im0 Do Q" }, { mapOf("Im0" to shared!!) to "q 480 0 0 480 60 200 cm /Im0 Do Q" })
        val pdf = PDFDocument.openDocument(shrunk(file, Shrink.STRONG).path) as PDFDocument
        assertEquals(480 / 72f * 100, pdf.findPage(0).get("Resources").get("XObject").get("Im0").get("Width").asInteger().toFloat(), 2f)
        pdf.destroy()
    }

    @Test fun protectedDocumentsAndTheirPartsStayProtected() {
        val pages = Array(5) { n -> { pdf: PDFDocument -> emptyMap<String, PDFObject>() to "BT /F1 12 Tf 72 700 Td (Page number ${n + 1}) Tj ET" } }
        val file = document("locked.pdf", "compress,encrypt=aes-256,user-password=abc,owner-password=abc", *pages)
        val small = shrunk(file, Shrink.LIGHT, "abc")
        assertTrue(runCatching { PdfSession.open(small, null, TestEnv.fonts).close() }.exceptionOrNull() is PasswordRequiredException)
        PdfSession.open(small, "abc", TestEnv.fonts).use { assertEquals(5, it.pageCount) }
        val part = File(dir, "part.pdf")
        DocumentSaver.take(file, "abc", listOf(1, 2), part)
        assertTrue(runCatching { PdfSession.open(part, null, TestEnv.fonts).close() }.exceptionOrNull() is PasswordRequiredException)
        PdfSession.open(part, "abc", TestEnv.fonts).use { assertEquals(listOf("Page number 2", "Page number 3"), (0 until it.pageCount).map { p -> it.plainText(p).trim() }) }
    }
}
