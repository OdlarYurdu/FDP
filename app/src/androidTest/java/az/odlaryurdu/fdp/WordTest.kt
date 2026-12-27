package az.odlaryurdu.fdp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.View
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.engine.LinkTarget
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.WordExport
import az.odlaryurdu.fdp.office.OfficePdf
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.web.OfflinePage
import az.odlaryurdu.fdp.word.SlidesPage
import az.odlaryurdu.fdp.word.WordFile
import az.odlaryurdu.fdp.word.WordPage
import az.odlaryurdu.fdp.word.WordPasswordException
import az.odlaryurdu.fdp.word.WordToPdf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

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
        val docx = asset("hesabat.docx")
        val times = List(3) { measureTimeMillis { assertTrue(runBlocking { OfficePdf.word(context, docx, pdf) }) } }
        println("Word document in $times ms, ${pdf.length()} bytes")
        inPdf(pdf) {
            assertEquals(3, pageSizes().size)
            assertEquals(595f, pageSizes()[0].width, 1.5f)
            assertEquals(842f, pageSizes()[0].height, 1.5f)
            val text = plainText(0)
            for (word in listOf("Uçuş idarəetmə sistemləri", "Giroskop", "Sensor 8", "işarələnmiş")) assertTrue("$word is missing in $text", word in text)
        }
    }

    /** Photos stay as they are, however many files the pages are written in, and links and headings lead to their places. */
    @Test fun keepsPhotosLinksAndHeadings() {
        val photo = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF20A040.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }.toByteArray()
        // Large pictures of another kind make the app write in parts.
        val chart = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(2800, 2800, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2040C0.toInt()) }.compress(Bitmap.CompressFormat.PNG, 90, out)
        }.toByteArray()
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        fun picture(id: String) = """<w:p><w:r><w:drawing><wp:inline><wp:extent cx="4572000" cy="4572000"/><a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic><pic:blipFill><a:blip r:embed="$id"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="4572000" cy="4572000"/></a:xfrm><a:prstGeom prst="rect"/></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"""
        val end = """<w:p><w:pPr><w:pageBreakBefore/><w:outlineLvl w:val="0"/></w:pPr>"""
        val body = """<w:p><w:hyperlink w:anchor="son"><w:r><w:t>Sona</w:t></w:r></w:hyperlink></w:p>""" + picture("photo") + List(3) { """$end<w:r><w:t>Fəsil ${it + 1}</w:t></w:r></w:p>""" + picture("chart$it") }.joinToString("") +
            """$end<w:bookmarkStart w:id="1" w:name="son"/><w:r><w:t>Əlavə</w:t></w:r></w:p>""" + picture("photo")
        val docx = File(context.cacheDir, "photos.docx")
        ZipOutputStream(docx.outputStream()).use { zip ->
            fun add(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            add("_rels/.rels", """<Relationships><Relationship Id="a" Type="$rel/officeDocument" Target="word/document.xml"/></Relationships>""".toByteArray())
            add("word/_rels/document.xml.rels", ("<Relationships>" + (List(3) { "chart$it" to "c$it.png" } + ("photo" to "p.jpg")).joinToString("") { (id, f) -> """<Relationship Id="$id" Type="$rel/image" Target="media/$f"/>""" } + "</Relationships>").toByteArray())
            add("word/document.xml", ("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="$rel" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><w:body>$body<w:sectPr/></w:body></w:document>""").toByteArray())
            add("word/media/p.jpg", photo)
            repeat(3) { add("word/media/c$it.png", chart) }
        }
        val pdf = File(context.cacheDir, "photos.pdf")
        assertTrue(runBlocking { OfficePdf.word(context, docx, pdf) })
        inPdf(pdf) {
            assertEquals(5, pageSizes().size)
            assertEquals(listOf("Fəsil 1" to 1, "Fəsil 2" to 2, "Fəsil 3" to 3, "Əlavə" to 4), outline().map { it.title to it.page })
            assertEquals(listOf(4), links(0).map { (it.target as LinkTarget.Internal).page })
            assertTrue("Əlavə" in plainText(4))
        }
        PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { all ->
            for (i in 0 until all.pageCount) all.openPage(i).use { page ->
                val seen = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888).also { page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                val colour = seen.getPixel(page.width / 2, 300)
                assertTrue("Page $i has ${Integer.toHexString(colour)}", if (i == 0 || i == 4) Color.green(colour) > 140 && Color.blue(colour) < 90 else Color.blue(colour) > 170 && Color.green(colour) < 90)
            }
        }
        assertFalse(File(pdf.path + ".0").exists())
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

    /**
     * Whatever is written in a document is text: as a web page, none of it may become a script, a frame or a link that runs
     * something. Here every text and many properties of a document are such an attempt.
     */
    @Test fun aDocumentCannotRunScripts() {
        for (name in listOf("hesabat.docx", "teqdimat.pptx")) {
            val attack = attacked(asset(name), File(context.cacheDir, "attack-$name"))
            val events = CopyOnWriteArrayList<String>()
            val laidOut = CompletableDeferred<Unit>()
            val listen = { event: String, value: Any? ->
                events += event
                if (event == "print") laidOut.complete(Unit)
                if (event == "error" || event == "gone") laidOut.completeExceptionally(AssertionError("$name: $event: $value"))
            }
            lateinit var view: WebView
            instrumentation.runOnMainSync {
                view = if (name.endsWith(".docx")) WordPage(context, attack, printing = true, author = "", on = listen) else SlidesPage(context, attack, on = listen)
                view.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 1200, 1600)
            }
            fun ask(script: String): String = runBlocking {
                val answer = CompletableDeferred<String>()
                withContext(Dispatchers.Main) { view.evaluateJavascript(script) { answer.complete(it) } }
                withTimeout(30_000) { answer.await() }
            }
            runBlocking { withTimeout(120_000) { laidOut.await() } }
            assertEquals("$name: the attack is not in the document", "true", ask("document.body.textContent.includes('onerror')"))
            val found = ask(
                """(() => { const bad = []; const look = (root) => root.querySelectorAll('*').forEach((e) => {
                    for (const a of e.attributes) if (/^on/i.test(a.name) || /^\s*javascript:/i.test(a.value)) bad.push(e.tagName + ' ' + a.name);
                    if (/^(iframe|object|embed)${'$'}/i.test(e.tagName) || /^script${'$'}/i.test(e.tagName) && !e.src) bad.push(e.tagName);
                    if (e.shadowRoot) look(e.shadowRoot) }); look(document); return bad.join() })()""",
            )
            assertEquals(name, "\"\"", found)
            // Neither the files of the phone nor the private ones of the app are to be had, however they are asked for.
            ask(
                """Promise.all(['file:///system/etc/hosts', 'content://settings/system', 'https://example.com/', '/..%2fshared_prefs%2fsettings.xml', '/fonts/..%2f..%2fshared_prefs%2fsettings.xml',
                    '/fonts/%2e%2e%2f%2e%2e%2flibrary.json', '//word.invalid/%2fdata%2fsystem%2fpackages.xml'].map((u) => fetch(u).then((r) => r.ok && u, () => false))).then((all) => { window.got = 'done ' + all.filter(Boolean).join() }); 0""",
            )
            Thread.sleep(2000)
            assertEquals(name, "\"done \"", ask("window.got"))
            // Even if one of them got through, the page itself would not run it.
            ask("""(() => { const d = document.createElement('div'); d.innerHTML = '<img src=x onerror="app.on(\'hit\', null)">'; document.body.append(d) })()""")
            Thread.sleep(2000)
            assertFalse("$name ran a script", "hit" in events)
            instrumentation.runOnMainSync { (view as OfflinePage).close() }
        }
    }

    /** On a slow phone one attempt to write the document can still be at work when the next begins. None may get what the other sends. */
    @Test fun twoCopiesAtOnceDoNotMix() {
        val source = asset("hesabat.docx")
        val to = File(context.cacheDir, "copy.docx.part")
        val ready = CompletableDeferred<Unit>()
        val saved = LinkedBlockingQueue<JSONObject>()
        lateinit var view: WordPage
        instrumentation.runOnMainSync {
            view = WordPage(context, source, printing = false, author = "") { event, value ->
                if (event == "ready") ready.complete(Unit)
                if (event == "error" || event == "gone") ready.completeExceptionally(AssertionError("$event: $value"))
                if (event == "saved") saved += value as JSONObject
            }
            view.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1200, 1600)
        }
        runBlocking { withTimeout(120_000) { ready.await() } }
        val names = ArrayList<String>()
        instrumentation.runOnMainSync { repeat(2) { names += view.save(to) } }
        assertEquals(2, names.toSet().size)
        val answers = List(2) { saved.poll(60, TimeUnit.SECONDS)!! }.associateBy { it.getString("id") }
        assertEquals(names.toSet(), answers.keys)
        assertEquals(answers.getValue(names.last()).getLong("size"), to.length())
        assertTrue(WordFile.isWord(to))
        WordFile.check(to)
        instrumentation.runOnMainSync { view.close() }
    }

    /** A copy of a document in which texts and properties try to leave their place in the page. */
    private fun attacked(from: File, to: File): File {
        val tries = listOf(
            "<img src=x onerror=\"app.on('hit', null)\">", "\"><img src=x onerror=app.on('hit',null)>", "'><svg onload=app.on('hit',null)>",
            "</style><script>app.on('hit', null)</script><b title=onerror>", "\" onfocus=\"app.on('hit', null)\" autofocus x=\"onerror",
            "</text></svg><iframe srcdoc=\"<script>parent.app.on('hit', null)</script>\" onerror=1>",
        )
        var n = 0
        fun next() = tries[n++ % tries.size].replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val texts = Regex("""(<(?:w:t|a:t|m:t|w:instrText|dc:title|dc:creator)(?: [^>]*)?>)([^<]*[^<\s][^<]*)(?=</)""")
        val properties = Regex(""" (descr|title|name|typeface|tooltip|w:author|w:ascii|w:hAnsi|w:anchor|w:tooltip|w:color|w:fill)="[^"]*"""")
        val parts = Regex("""word/(document|styles|numbering|header\d*|footer\d*|footnotes|comments|fontTable)\.xml|ppt/(slides|slideLayouts|slideMasters|theme)/[^/]*\.xml|docProps/core\.xml""")
        ZipFile(from).use { zip ->
            ZipOutputStream(to.outputStream()).use { out ->
                for (entry in zip.entries()) {
                    var bytes = zip.getInputStream(entry).readBytes()
                    if (parts.matches(entry.name)) bytes = bytes.decodeToString()
                        .replace(texts) { it.groupValues[1] + next() }
                        .replace(properties) { " ${it.groupValues[1]}=\"${next()}\"" }
                        .encodeToByteArray()
                    if (entry.name.endsWith(".rels")) bytes = bytes.decodeToString().replace(Regex("Target=\"https?:[^\"]*\""), "Target=\"javascript:app.on('hit',null)\"").encodeToByteArray()
                    out.putNextEntry(ZipEntry(entry.name))
                    out.write(bytes)
                }
            }
        }
        assertTrue(n > 20)
        return to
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
