package az.odlaryurdu.fdp

import android.view.View
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.WordExport
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.word.WordPage
import az.odlaryurdu.fdp.word.WordPasswordException
import az.odlaryurdu.fdp.word.WordToPdf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class WordTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun asset(name: String) = File(context.cacheDir, name).also { f ->
        instrumentation.context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
    }

    private fun <T> inPdf(file: File, block: PdfSession.() -> T): T = runBlocking {
        withContext(Engine.dispatcher) { PdfSession.open(file, null, BundledFonts(context)).run { try { block() } finally { close() } } }
    }

    @Test fun showsAWordDocumentAsPages() {
        println("web view " + WebView.getCurrentWebViewPackage()?.versionName)
        val pdf = File(context.cacheDir, "hesabat.pdf")
        runBlocking { WordToPdf.convert(context, asset("hesabat.docx"), pdf) }
        inPdf(pdf) {
            assertEquals(3, pageSizes().size)
            assertEquals(595f, pageSizes()[0].width, 1.5f)
            assertEquals(842f, pageSizes()[0].height, 1.5f)
            val text = plainText(0)
            for (word in listOf("Uçuş idarəetmə sistemləri", "Giroskop", "Sensor 8", "işarələnmiş")) assertTrue("$word is missing in $text", word in text)
        }
    }

    @Test fun asksForThePasswordOfAWordDocument() {
        val locked = asset("locked.docx")
        val pdf = File(context.cacheDir, "locked.pdf")
        for (password in listOf(null, "yanlış")) assertThrows(WordPasswordException::class.java) { runBlocking { WordToPdf.convert(context, locked, pdf, password) } }
        runBlocking { WordToPdf.convert(context, locked, pdf, "abc123") }
        inPdf(pdf) { assertTrue(plainText(0).length > 20) }
    }

    /** SuperDoc says nothing about a file that it cannot read. The user must not wait for minutes. */
    @Test fun aDamagedDocumentIsRefusedSoon() {
        val whole = asset("hesabat.docx")
        val damaged = File(context.cacheDir, "damaged.docx")
        ZipFile(whole).use { zip ->
            ZipOutputStream(damaged.outputStream()).use { out ->
                for (part in zip.entries()) {
                    val bytes = zip.getInputStream(part).readBytes()
                    out.putNextEntry(ZipEntry(part.name))
                    out.write(if (part.name == "word/document.xml") bytes.copyOf(bytes.size / 2) else bytes)
                    out.closeEntry()
                }
            }
        }
        val e = assertThrows(IOException::class.java) { runBlocking { withTimeout(60_000) { WordToPdf.convert(context, damaged, File(context.cacheDir, "damaged.pdf")) } } }
        println("damaged: ${e.message}")
    }

    @Test fun turnsAPdfIntoWordAndBack() {
        val folder = File(context.cacheDir, "pictures")
        val docx = File(context.cacheDir, "avionika.docx")
        val pages = inPdf(asset("avionika.pdf")) {
            WordExport(folder).use { export ->
                for (i in pageSizes().indices) export.add(this, i)
                docx.outputStream().use { export.write(it, "Avionika") }
                assertTrue(export.letters > 1000)
            }
            pageSizes().size
        }
        assertFalse("Pictures are left behind", folder.exists())
        val xml = ZipFile(docx).use { zip ->
            assertTrue("The drawings are missing", zip.entries().asSequence().any { it.name.startsWith("word/media/") })
            zip.getInputStream(zip.getEntry("word/document.xml")).readBytes().decodeToString()
        }
        for (part in listOf("Avionikanın əsasları", "Heading1", "<w:tbl>", "Hündürlük", "<w:hyperlink", "<w:drawing>")) assertTrue("$part is missing", part in xml)
        val pdf = File(context.cacheDir, "back.pdf")
        runBlocking { WordToPdf.convert(context, docx, pdf) }
        inPdf(pdf) {
            assertEquals(pages, pageSizes().size)
            assertTrue("Müasir avionika sistemləri" in plainText(1).replace(Regex("\\s+"), " "))
        }
    }

    /** A document can name pictures, templates and frames on the internet. Opening it must not tell anybody. */
    @Test fun aDocumentReachesNobody() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val visits = AtomicInteger()
            thread(isDaemon = true) {
                while (true) runCatching { server.accept().close(); visits.incrementAndGet() }.onFailure { return@thread }
            }
            val here = "http://127.0.0.1:${server.localPort}"
            val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            val spy = File(context.cacheDir, "spy.docx")
            // The usual document, but with its picture and a template taken from the server.
            ZipFile(asset("hesabat.docx")).use { from ->
                ZipOutputStream(spy.outputStream()).use { to ->
                    for (entry in from.entries()) {
                        var bytes = from.getInputStream(entry).readBytes()
                        if (entry.name == "word/_rels/document.xml.rels") bytes = bytes.decodeToString()
                            .replace(Regex("""Target="media/([^"]+)""""), """Target="$here/$1" TargetMode="External"""")
                            .replace("</Relationships>", """<Relationship Id="spy1" Type="$rel/attachedTemplate" Target="$here/template.dotm" TargetMode="External"/></Relationships>""")
                            .encodeToByteArray()
                        to.putNextEntry(ZipEntry(entry.name))
                        to.write(bytes)
                    }
                }
            }
            val pdf = File(context.cacheDir, "spy.pdf")
            runBlocking { WordToPdf.convert(context, spy, pdf) }
            inPdf(pdf) { assertTrue("Giroskop" in plainText(0)) }
            // Neither can the page itself, even if a document managed to run a script in it.
            val laidOut = CompletableDeferred<Unit>()
            // Kept here: a web view that nobody holds is cleared away, and then it never answers.
            lateinit var view: WordPage
            instrumentation.runOnMainSync {
                view = WordPage(context, spy, printing = true, author = "") { event, value ->
                    if (event == "print") laidOut.complete(Unit)
                    if (event == "error" || event == "gone") laidOut.completeExceptionally(AssertionError("$event: $value"))
                }
                view.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 1200, 1600)
            }
            runBlocking {
                withTimeout(120_000) { laidOut.await() }
                withContext(Dispatchers.Main) {
                    val tried = CompletableDeferred<String>()
                    view.evaluateJavascript(
                        """(() => { fetch('$here/fetch').catch(() => 0); new Image().src = '$here/image'; navigator.sendBeacon('$here/beacon', 'x');
                            const f = document.createElement('iframe'); f.src = '$here/frame'; document.body.append(f); location.href = '$here/page'; return 'tried' })()""",
                    ) { tried.complete(it) }
                    assertEquals("\"tried\"", withTimeout(30_000) { tried.await() })
                }
                delay(5000)
                withContext(Dispatchers.Main) { view.close() }
            }
            assertEquals(0, visits.get())
        }
    }

    /** res/xml/network.xml: no other address is trusted, whatever part of the app tries it. */
    @Test fun onlyGitHubIsTrusted() {
        val policy = android.security.NetworkSecurityPolicy.getInstance()
        assertFalse(policy.isCleartextTrafficPermitted("example.com"))
        assertFalse(policy.isCleartextTrafficPermitted("api.github.com"))
        for (address in listOf("https://example.com/", "https://www.google.com/", "https://gist.github.com/")) {
            assertThrows(address, IOException::class.java) { (URL(address).openConnection() as HttpURLConnection).apply { connectTimeout = 10_000; readTimeout = 10_000 }.responseCode }
        }
        // The updates themselves must get through. A device without internet cannot tell.
        for (address in listOf("https://api.github.com/", "https://github.com/", "https://release-assets.githubusercontent.com/", "https://objects.githubusercontent.com/")) {
            try {
                (URL(address).openConnection() as HttpURLConnection).apply { connectTimeout = 10_000; readTimeout = 10_000 }.responseCode
            } catch (e: javax.net.ssl.SSLException) {
                throw AssertionError("$address is not trusted", e)
            } catch (_: IOException) {
            }
        }
    }
}
