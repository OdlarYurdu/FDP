package az.odlaryurdu.fdp.word

import android.content.Context
import android.print.PdfPrint
import android.os.SystemClock
import android.print.PrintAttributes
import android.view.View
import az.odlaryurdu.fdp.KnownProblem
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.office.OfficePdf
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.web.OfflinePage
import com.artifex.mupdf.fitz.PDFDocument
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.File
import java.io.IOException
import kotlin.math.ceil

class WordPasswordException : IOException()

/** Lays a Word document or a presentation out in its pages and writes them as a PDF, so that it can be read like one. */
object WordToPdf {
    /** So long nothing may be heard of a document that is laid out. */
    private const val TIMEOUT = 120_000L
    /** And so long it may take altogether, whatever is heard. */
    private const val LONGEST = 900_000L
    private const val STEP = 1000L
    private const val PX_PER_INCH = 96f
    private const val MAX_SIDE = 20_000
    private const val PAINTING = 1000L

    /** @param preview shows the document as soon as something of it is there; whoever gave it closes it, too */
    suspend fun convert(context: Context, source: File, target: File, password: String? = null, preview: Preview? = null) {
        if (password == null && OfficePdf.word(context, source, target, preview)) return
        convert(context, target, preview) { on -> WordPage(context, source, printing = true, author = "", password = password, on = on) }
    }

    /** Returns false when a slide could not be drawn and its page is empty. */
    suspend fun convertSlides(context: Context, source: File, target: File, preview: Preview? = null): Boolean {
        if (OfficePdf.slides(context, source, target, preview)) return true
        var whole = true
        convert(context, target, preview) { on -> SlidesPage(context, source) { event, value -> if (event == "blank") whole = false else on(event, value) } }
        return whole
    }

    private suspend fun convert(context: Context, target: File, preview: Preview?, open: (on: (String, Any?) -> Unit) -> OfflinePage) = withContext(Dispatchers.Main) {
        val sizes = CompletableDeferred<List<Pair<Int, Int>>>()
        val began = SystemClock.elapsedRealtime()
        var heard = began
        var shown: OfflinePage? = null
        var isShown = false
        val painted = CompletableDeferred<Unit>()
        val page = open { event, value ->
            // A document full of faults must not keep it waiting with them.
            if (event != "problem") heard = SystemClock.elapsedRealtime()
            when (event) {
                // The first slide is drawn, or the text has its pages.
                "slide", "pages" -> shown?.takeIf { !isShown }?.let { p ->
                    isShown = true
                    fun seen() { painted.complete(Unit); (p as? SlidesPage)?.call("painted") }
                    preview?.show(p, ::seen) ?: seen()
                }
                "print" -> try {
                    val all = value as JSONArray
                    val list = List(all.length()) { all.getJSONArray(it).let { p -> p.getInt(0) to p.getInt(1) } }
                    if (list.any { (w, h) -> w !in 1..MAX_SIDE || h !in 1..MAX_SIDE }) throw IOException("Bad size of pages")
                    sizes.complete(list)
                } catch (e: Exception) {
                    // Whatever a document has made of the page, it must not take the app with it.
                    sizes.completeExceptionally(IOException(e))
                }
                "password" -> sizes.completeExceptionally(WordPasswordException())
                "error" -> sizes.completeExceptionally(IOException(value.toString()))
                "old" -> sizes.completeExceptionally(KnownProblem(R.string.webview_old))
                "gone" -> sizes.completeExceptionally(KnownProblem(R.string.too_heavy))
            }
        }
        shown = page
        try {
            // It may never be shown, but without a size it would lay nothing out.
            page.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, 1200, 1600)
            // A long document takes longer, but every page and slide of it is told.
            fun goesOn() = SystemClock.elapsedRealtime().let { it - heard < TIMEOUT && it - began < LONGEST }
            while (!sizes.isCompleted && goesOn()) withTimeoutOrNull(STEP) { sizes.join() }
            if (!sizes.isCompleted) throw KnownProblem(R.string.too_heavy)
            val pages = sizes.await()
            if (pages.isEmpty()) throw IOException("No pages")
            // Printing keeps the page busy, and nothing would be seen of it until the end.
            if (isShown) withTimeoutOrNull(PAINTING) { painted.await() }
            print(page, pages, target)
        } catch (e: TimeoutCancellationException) {
            throw KnownProblem(R.string.too_heavy, e)
        } finally {
            if (preview?.page !== page) page.close()
        }
    }

    private suspend fun print(page: OfflinePage, pages: List<Pair<Int, Int>>, target: File) {
        // All sheets of a print have one size; pages that are smaller are cut out of theirs afterwards.
        val width = pages.maxOf { it.first }
        val height = pages.maxOf { it.second }
        fun mils(px: Int) = ceil(px / PX_PER_INCH * 1000).toInt()
        val attributes = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize("fdp", "FDP", mils(width), mils(height)))
            .setResolution(PrintAttributes.Resolution("fdp", "FDP", 300, 300))
            .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        val done = CompletableDeferred<Exception?>()
        val raw = File(target.path + ".raw")
        try {
            PdfPrint(attributes).write(page.createPrintDocumentAdapter("FDP"), raw) { done.complete(it) }
            withTimeout(TIMEOUT) { done.await() }?.let { throw it }
            withContext(Engine.dispatcher) { cut(raw, pages, target) }
        } finally {
            raw.delete()
        }
    }

    private fun cut(raw: File, pages: List<Pair<Int, Int>>, target: File) {
        val doc = PDFDocument.openDocument(raw.path) as PDFDocument
        try {
            while (doc.countPages() > pages.size) doc.deletePage(doc.countPages() - 1)
            for (i in 0 until doc.countPages()) {
                val (w, h) = pages[i].let { it.first * 72 / PX_PER_INCH to it.second * 72 / PX_PER_INCH }
                val page = doc.findPage(i)
                val media = doc.loadPage(i).run {
                    try { bounds } finally { destroy() }
                }
                if (media.x1 - w < 2 && media.y1 - h < 2) continue
                val box = doc.newArray()
                for (v in floatArrayOf(0f, media.y1 - h, w, media.y1)) box.push(v)
                page.put("MediaBox", box)
                page.delete("CropBox")
            }
            doc.save(target.path, "compress,garbage=compact")
        } finally {
            doc.destroy()
        }
    }
}
