package az.odlaryurdu.fdp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.data.Recovery
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.WordExport
import az.odlaryurdu.fdp.engine.word.old.OldSlides
import az.odlaryurdu.fdp.office.OfficePdf
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.word.WordToPdf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class SlidesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun asset(name: String, to: File = File(context.cacheDir, name)) = to.also { f ->
        instrumentation.context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
    }

    @Test fun showsEverySlideAsAPage() = showsAll(asset("teqdimat.pptx"))

    @Test fun showsEverySlideOfAnOldPresentation() =
        showsAll(File(context.cacheDir, "old.pptx").also { OldSlides.convert(asset("teqdimat.ppt"), it) })

    private fun showsAll(slides: File) {
        val pdf = File(context.cacheDir, "teqdimat.pdf")
        val start = System.currentTimeMillis()
        // Without the page for editing, which takes a phone seconds to begin with.
        assertTrue(runBlocking { OfficePdf.slides(context, slides, pdf) })
        println("slides: ${System.currentTimeMillis() - start} ms, ${pdf.length()} bytes")
        runBlocking {
            withContext(Engine.dispatcher) {
                PdfSession.open(pdf, null, BundledFonts(context)).run {
                    try {
                        assertEquals(SLIDES, pageCount)
                        for (size in pageSizes()) assertEquals(16f / 9, size.width / size.height, 0.01f)
                        // The words are words and not a picture, with all the letters of the language.
                        val text = (0 until pageCount).joinToString("\n") { plainText(it) }.replace(Regex("\\s+"), " ")
                        for (word in WORDS) assertTrue("$word is missing in $text", word in text)
                    } finally {
                        close()
                    }
                }
            }
        }
    }

    /** The way a presentation goes that is edited like in Word: every slide stays one page, and its words are there once. */
    @Test fun slidesBecomeWordPages() {
        val pdf = File(context.cacheDir, "teqdimat.pdf")
        val docx = File(context.cacheDir, "teqdimat.docx")
        val back = File(context.cacheDir, "teqdimat-back.pdf")
        fun <T> on(file: File, block: PdfSession.() -> T): T = runBlocking {
            withContext(Engine.dispatcher) { PdfSession.open(file, null, BundledFonts(context)).run { try { block() } finally { close() } } }
        }
        // Web views from before 2022 print the joined letters "tii" so that they can only be read as "ti".
        fun PdfSession.words() = (0 until pageCount).map { plainText(it).replace(Regex("\\s+"), " ").replace("ii", "i") }
        runBlocking { WordToPdf.convertSlides(context, asset("teqdimat.pptx"), pdf) }
        val slides = on(pdf) {
            WordExport(File(context.cacheDir, "pictures"), slides = true).use { export ->
                for (i in 0 until pageCount) export.add(this, i)
                docx.outputStream().use { export.write(it, "Təqdimat") }
            }
            words()
        }
        runBlocking { WordToPdf.convert(context, docx, back) }
        val pages = on(back) { words() }
        assertEquals(slides.size, pages.size)
        for (word in WORDS) for ((slide, page) in slides zip pages) word.replace("ii", "i").let { assertEquals("$it\n$slide\n$page", slide.split(it).size, page.split(it).size) }
    }

    /** Old drawings paint a mask first and the picture on it then. What the mask leaves out must show the slide, and was black. */
    @Test fun holesInOldDrawingsShowTheSlide() {
        fun bytes(size: Int, write: ByteBuffer.() -> Unit) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(write).array()
        // 16 × 8 pixels, whose left half is the hole.
        fun step(how: Int, hole: Int, rest: Int) = bytes(28 + 40 + 16 * 8 * 3) {
            putInt(capacity() / 2).putShort(0x0F43).putInt(how).putShort(0)
            for (n in listOf(8, 16, 0, 0, 80, 160, 0, 0)) putShort(n.toShort())
            putInt(40).putInt(16).putInt(8).putShort(1).putShort(24).put(ByteArray(24))
            repeat(8 * 16) { n -> val c = if (n % 16 < 8) hole else rest; put(Color.blue(c).toByte()).put(Color.green(c).toByte()).put(Color.red(c).toByte()) }
        }
        val records = bytes(20) { putInt(5).putShort(0x020B).putInt(0); putInt(5).putShort(0x020C).putShort(80).putShort(160) } +
            step(0x00EE0086, Color.BLACK, Color.WHITE) + step(0x008800C6, Color.WHITE, Color.RED) + bytes(6) { putInt(3).putShort(0) }
        val drawing = bytes(40) {
            putInt(0x9AC6CDD7.toInt()).putShort(0)
            for (n in listOf(0, 0, 160, 80, 96)) putShort(n.toShort())
            putInt(0).putShort((0 until 10).fold(0) { sum, n -> sum xor getShort(2 * n).toInt() }.toShort())
            putShort(1).putShort(9).putShort(0x300).putInt((18 + records.size) / 2).putShort(0).putInt(220).putShort(0)
        } + records
        val deck = File(context.cacheDir, "holes.pptx")
        ZipFile(asset("teqdimat.pptx")).use { zip ->
            ZipOutputStream(deck.outputStream()).use { out ->
                for (entry in zip.entries()) {
                    val text = { zip.getInputStream(entry).use { it.readBytes() }.decodeToString() }
                    out.putNextEntry(ZipEntry(entry.name))
                    when (entry.name) {
                        "ppt/slides/_rels/slide6.xml.rels" -> out.write(text().replace("image1.png", "holes.wmf").also { assertTrue("holes.wmf" in it) }.encodeToByteArray())
                        "[Content_Types].xml" -> out.write(text().replace("""<Default Extension="png"""", """<Default Extension="wmf" ContentType="image/x-wmf"/><Default Extension="png"""").encodeToByteArray())
                        else -> zip.getInputStream(entry).use { it.copyTo(out) }
                    }
                }
                out.putNextEntry(ZipEntry("ppt/media/holes.wmf"))
                out.write(drawing)
            }
        }
        val pdf = File(context.cacheDir, "holes.pdf")
        runBlocking { WordToPdf.convertSlides(context, deck, pdf) }
        val page = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { all -> all.openPage(PICTURES).use { it.render(page, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) } }
        fun near(wanted: Int, x: Int) = page.getPixel(x, 120).let { c ->
            assertTrue("%08X at $x".format(c), listOf(Color.red(c) - Color.red(wanted), Color.green(c) - Color.green(wanted), Color.blue(c) - Color.blue(wanted)).all { it in -12..12 })
        }
        near(Color.WHITE, 100)
        near(Color.RED, 245)
    }

    @Test fun aDamagedPresentationIsRefusedSoon() {
        val whole = asset("teqdimat.pptx").readBytes()
        val damaged = File(context.cacheDir, "damaged.pptx").apply { writeBytes(whole.copyOf(whole.size / 2)) }
        assertThrows(IOException::class.java) { runBlocking { withTimeout(60_000) { WordToPdf.convertSlides(context, damaged, File(context.cacheDir, "damaged.pdf")) } } }
    }

    /** A slide without end is no reason for the app to end. */
    @Test fun aPresentationWithImpossibleSlidesIsRefused() {
        val bad = File(context.cacheDir, "endless.pptx")
        ZipFile(asset("teqdimat.pptx")).use { zip ->
            ZipOutputStream(bad.outputStream()).use { out ->
                for (entry in zip.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    out.write(if (entry.name == "ppt/presentation.xml") bytes.decodeToString().replace(Regex("""(<p:sldSz[^>]*\scx=")\d+"""), "\$11e999").also { assertTrue("1e999" in it) }.encodeToByteArray() else bytes)
                }
            }
        }
        assertThrows(IOException::class.java) { runBlocking { withTimeout(60_000) { WordToPdf.convertSlides(context, bad, File(context.cacheDir, "endless.pdf")) } } }
    }

    /** What WhatsApp sends has a number for a name and no extension, and cannot be read again later. */
    @Test fun aDocumentWithoutANameGetsAGoodOne() {
        val files = DocumentFiles(context, Recovery(File(context.cacheDir, "recovery")))
        val sent = File(context.cacheDir, "share/test").apply { mkdirs() }
        val made = ArrayList<File>()
        try {
            val file = asset("teqdimat.pptx", File(sent, "DOC-20250409-WA0009."))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val first = files.open(uri)
            made += first.uri.toFile()
            assertTrue(first.nameless && files.isOwn(first.uri))
            assertEquals("DOC-20250409-WA0009.pptx", first.title)
            // The same one again, this time with the name that the sender gave it.
            val again = files.open(uri, "Uçuş.pptx")
            assertEquals(first.uri, again.uri)
            assertEquals("Uçuş.pptx", again.better)
            files.thumbnail(first.uri.toString()).writeText("picture")
            val renamed = files.rename(first.uri, "Uçuş.pptx")!!
            made += renamed.toFile()
            assertEquals("Uçuş.pptx", renamed.toFile().name)
            assertFalse(first.uri.toFile().exists())
            assertTrue(files.thumbnail(renamed.toString()).delete())
            // A name that says something stays, and is told once more.
            assertEquals("Uçuş.pptx", files.open(uri).title)
        } finally {
            made.forEach { it.delete() }
            sent.deleteRecursively()
        }
    }

    /** Android empties the caches when the storage is nearly full, even while a document is opening. */
    @Test fun aDocumentOpensWithoutCaches() {
        val files = DocumentFiles(context, Recovery(File(context.filesDir, "recovery-test")))
        val sent = File(context.cacheDir, "share/test").apply { mkdirs() }
        var made: File? = null
        try {
            val file = asset("teqdimat.pptx", File(sent, "Boş yer.pptx"))
            File(context.cacheDir, "work").deleteRecursively()
            File(context.noBackupFilesDir, "work").deleteRecursively()
            val opened = files.open(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
            made = opened.uri.toFile()
            assertEquals(file.length(), opened.workFile.length())
            assertFalse(opened.workFile.startsWith(context.cacheDir))
            opened.workFile.delete()
        } finally {
            made?.delete()
            sent.deleteRecursively()
        }
    }

    private companion object {
        const val SLIDES = 6
        const val PICTURES = 5
        val WORDS = listOf("Akvakultura və su bioresursları", "Əlavə qeydlər: ğ, ş, ı, ö, ü, ç, ə", "Fitoplankton və zooplankton", "Forma 6", "Acipenser gueldenstaedtii", "Mingəçevir", "Times New Roman, ortada")
    }
}
