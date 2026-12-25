package az.odlaryurdu.fdp

import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.data.Recovery
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.WordExport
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

    @Test fun showsEverySlideAsAPage() {
        val pdf = File(context.cacheDir, "teqdimat.pdf")
        val start = System.currentTimeMillis()
        runBlocking { WordToPdf.convertSlides(context, asset("teqdimat.pptx"), pdf) }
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

    private companion object {
        const val SLIDES = 6
        val WORDS = listOf("Akvakultura və su bioresursları", "Əlavə qeydlər: ğ, ş, ı, ö, ü, ç, ə", "Fitoplankton və zooplankton", "Forma 6", "Acipenser gueldenstaedtii", "Mingəçevir", "Times New Roman, ortada")
    }
}
