package az.odlaryurdu.fdp.web

import android.content.Context
import android.print.PdfPrint
import android.print.PrintAttributes
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.text.TextPages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException

/**
 * Prints text, Markdown, tables and web pages into a PDF, so that they can be read like one. A web page may come from
 * anyone: here it has no scripts, no network and no files, and shows only what it brings along itself.
 */
object TextToPdf {
    private const val TIMEOUT = 120_000L
    /** Reserved by RFC 6761: no such computer can exist. */
    private const val ADDRESS = "https://text.invalid/"
    private const val RULES = "sandbox; default-src 'none'; style-src 'unsafe-inline' data:; img-src data:; font-src data:; form-action 'none'; base-uri 'none'"

    suspend fun convert(context: Context, source: File, kind: String, target: File) {
        val sheet = withContext(Dispatchers.IO) {
            try {
                TextPages.sheet(source, kind) { rows, columns -> context.getString(R.string.table_cut, rows, columns) }
            } catch (e: TextPages.TooLarge) {
                throw IOException(context.getString(R.string.too_heavy), e)
            }
        }
        print(context, sheet, target)
    }

    suspend fun print(context: Context, sheet: TextPages.Sheet, target: File) {
        withContext(Dispatchers.Main) {
            val ready = CompletableDeferred<Unit>()
            val page = page(context, sheet.html.toByteArray(), ready)
            try {
                page.measure(View.MeasureSpec.makeMeasureSpec(sheet.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(sheet.height, View.MeasureSpec.EXACTLY))
                page.layout(0, 0, sheet.width, sheet.height)
                page.loadUrl(ADDRESS)
                withTimeout(TIMEOUT) { ready.await() }
                val margin = mils(sheet.margin)
                val attributes = PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize("fdp", "FDP", mils(sheet.width), mils(sheet.height)))
                    // The web view takes dots for points where margins are concerned, so both have to be the same. Letters and lines have no resolution.
                    .setResolution(PrintAttributes.Resolution("fdp", "FDP", 72, 72))
                    .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                    .setMinMargins(PrintAttributes.Margins(margin, margin, margin, margin))
                    .build()
                val done = CompletableDeferred<Exception?>()
                PdfPrint(attributes).write(page.createPrintDocumentAdapter("FDP"), target) { done.complete(it) }
                withTimeout(TIMEOUT) { done.await() }?.let { throw it }
            } catch (e: TimeoutCancellationException) {
                throw IOException(context.getString(R.string.too_heavy), e)
            } finally {
                page.stopLoading()
                page.destroy()
            }
        }
    }

    private fun mils(px: Int) = px * 1000 / 96

    private fun page(context: Context, html: ByteArray, ready: CompletableDeferred<Unit>) = WebView(context).apply {
        settings.apply {
            javaScriptEnabled = false
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = false
            textZoom = 100
        }
        webViewClient = object : WebViewClient() {
            private var given = false

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val isPage = request.isForMainFrame && request.url.toString() == ADDRESS && !given
                if (isPage) given = true
                return WebResourceResponse(
                    if (isPage) "text/html" else "text/plain", "utf-8", if (isPage) 200 else 404, if (isPage) "OK" else "Not found",
                    mapOf("Content-Security-Policy" to RULES, "X-Content-Type-Options" to "nosniff"), (if (isPage) html else ByteArray(0)).inputStream(),
                )
            }

            /** It stays where it is, whatever it asks for. */
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun onPageFinished(view: WebView, url: String) {
                // Only then its pictures are on the page as well.
                view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        ready.complete(Unit)
                    }
                })
                // A view that nobody sees need not ever be drawn.
                view.postDelayed({ ready.complete(Unit) }, 700)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                ready.completeExceptionally(IOException(context.getString(R.string.too_heavy)))
                return true
            }
        }
    }
}
