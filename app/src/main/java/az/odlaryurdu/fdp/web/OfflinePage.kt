package az.odlaryurdu.fdp.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import az.odlaryurdu.fdp.R
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * A page of the app itself in a web view that is cut off from everything: it gets its files from the
 * app, every other address is refused, and the network is switched off.
 */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
abstract class OfflinePage(
    context: Context,
    /** Called on the main thread. */
    internal var on: (event: String, value: Any?) -> Unit,
) : WebView(context) {

    private val main = Handler(Looper.getMainLooper())
    protected var closed = false
        private set
    private var loaded = false

    init {
        settings.apply {
            javaScriptEnabled = true
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = false
            // The phone's font size setting must not change the layout of a page.
            textZoom = 100
            setSupportZoom(false)
        }
        setBackgroundColor(Color.TRANSPARENT)
        // Without this a web view takes the height of its page, and a page that fills the screen has none of its own.
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        overScrollMode = OVER_SCROLL_NEVER
        webViewClient = Client()
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        addJavascriptInterface(Bridge(), "app")
    }

    /** The script of the page is ready to be called. */
    protected abstract fun start()

    /** Whether the page has something to show. One that is made ahead gets that later and says so with [begin]. */
    protected open val hasWork get() = true

    protected fun begin() {
        if (loaded) start()
    }

    /** The page shows whole sheets of paper, which the phone makes as small as it must. */
    protected fun showSheets() {
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
    }

    /** Lets fingers move the page and make it larger, and nothing else. */
    fun beLookedAt() {
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        isHapticFeedbackEnabled = false
        setOnLongClickListener { true }
    }

    /** Type and contents of a file of the page, or null when it has none by that name. Not called on the main thread. */
    protected abstract fun file(path: String): Pair<String, InputStream>?

    /** Takes a piece of a file that the page writes. Not called on the main thread. */
    protected open fun receive(id: String, part: String) = Unit

    /** Runs a function of the page; [answer] gets its result as JSON. */
    fun call(function: String, vararg args: Any?, answer: ((Any?) -> Unit)? = null) {
        if (closed) return
        val list = args.joinToString(",") { quote(it) }
        evaluateJavascript("fdp.$function($list)", answer?.let { a -> { text -> a(read(text)) } })
    }

    /** What the page answers may be anything. */
    private fun read(json: String?): Any? = runCatching { JSONTokener(json.orEmpty()).nextValue() }.getOrNull().takeIf { it != JSONObject.NULL }

    private fun quote(value: Any?): String = when (value) {
        null -> "null"
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    fun close() {
        if (closed) return
        closed = true
        removeJavascriptInterface("app")
        stopLoading()
        (parent as? ViewGroup)?.removeView(this)
        destroy()
    }

    /** What the page may call. Texts and numbers only; it can neither name files nor start anything. */
    private inner class Bridge {
        @JavascriptInterface
        fun on(event: String, value: String?) {
            val v = value?.let(::read)
            main.post {
                if (closed) return@post
                if (event == "loaded") {
                    loaded = true
                    if (hasWork) start()
                } else on.invoke(event, v)
            }
        }

        @JavascriptInterface
        fun data(id: String, part: String) = receive(id, part)
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url
            val path = url.path.orEmpty().removePrefix("/")
            if (url.scheme != "https" || url.host != HOST || ".." in path) return refused()
            return try {
                file(path)?.let { (type, body) -> answer(type, body) } ?: refused()
            } catch (_: IOException) {
                refused()
            } catch (_: OutOfMemoryError) {
                refused()
            }
        }

        /** With "nosniff" a document can never pass for a script, whatever it contains. */
        private fun answer(type: String, body: InputStream) =
            WebResourceResponse(type, if (type.startsWith("text/")) "utf-8" else null, 200, "OK", mapOf("X-Content-Type-Options" to "nosniff"), body)

        private fun refused() = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        /** The page never leaves its place; links are followed by the app only after a question. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

        override fun onPageFinished(view: WebView, url: String) {
            // The script answers before the page counts as finished, unless the web view does not understand it.
            main.postDelayed({ if (!closed && !loaded) on("error", context.getString(R.string.webview_old)) }, 3000)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Mostly too little memory. The app itself goes on.
            if (!closed) on("gone", detail.didCrash())
            return true
        }
    }

    protected companion object {
        /** Reserved by RFC 6761: no such computer can exist. */
        private const val HOST = "word.invalid"
        const val ORIGIN = "https://$HOST/"

        fun typeOf(path: String) = when (path.substringAfterLast('.')) {
            "html" -> "text/html"
            "js" -> "text/javascript"
            "css" -> "text/css"
            "ttf" -> "font/ttf"
            "woff2" -> "font/woff2"
            else -> "application/octet-stream"
        }
    }
}
