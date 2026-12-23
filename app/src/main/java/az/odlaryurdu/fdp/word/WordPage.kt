package az.odlaryurdu.fdp.word

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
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
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * SuperDoc, the free Word editor, in a web view that is cut off from everything: it gets the page and
 * the document from the app itself, every other address is refused, and the network is switched off.
 */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
class WordPage(
    context: Context,
    private val document: File,
    private val printing: Boolean,
    author: String,
    private val password: String? = null,
    /** Called on the main thread. */
    private val on: (event: String, value: Any?) -> Unit,
) : WebView(context) {

    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var loaded = false
    private var saving: File? = null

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
        isVerticalScrollBarEnabled = !printing
        overScrollMode = OVER_SCROLL_NEVER
        webViewClient = Client()
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        addJavascriptInterface(Bridge(), "app")
        loadUrl(ORIGIN + "index.html?" + (if (printing) "print=1&" else "") + "author=" + android.net.Uri.encode(author))
    }

    /** Runs a function of the page; [answer] gets its result as JSON. */
    fun call(function: String, vararg args: Any?, answer: ((Any?) -> Unit)? = null) {
        if (closed) return
        val list = args.joinToString(",") { quote(it) }
        evaluateJavascript("fdp.$function($list)", answer?.let { a -> { text -> a(JSONTokener(text).nextValue().takeIf { it != JSONObject.NULL }) } })
    }

    private fun quote(value: Any?): String = when (value) {
        null -> "null"
        is String -> JSONObject.quote(value).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        else -> value.toString()
    }

    /** Stores the document in [to]. The answer comes as the event "saved". */
    fun save(to: File) {
        to.delete()
        saving = to
        call("save", to.name)
    }

    fun close() {
        if (closed) return
        closed = true
        removeJavascriptInterface("app")
        stopLoading()
        (parent as? android.view.ViewGroup)?.removeView(this)
        destroy()
    }

    /** What the page may call. Texts and numbers only; it can neither name files nor start anything. */
    private inner class Bridge {
        @JavascriptInterface
        fun on(event: String, value: String?) {
            val v = value?.let { runCatching { JSONTokener(it).nextValue() }.getOrNull() }.takeIf { it != JSONObject.NULL }
            main.post {
                if (closed) return@post
                if (event == "loaded") {
                    loaded = true
                    call("open", password)
                } else on.invoke(event, v)
            }
        }

        @JavascriptInterface
        fun data(id: String, part: String) {
            val file = saving?.takeIf { it.name == id } ?: return
            file.appendBytes(Base64.decode(part, Base64.DEFAULT))
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url
            val path = url.path.orEmpty().removePrefix("/")
            if (url.scheme != "https" || url.host != HOST || ".." in path) return refused()
            return try {
                when {
                    path == "document.docx" -> answer("application/octet-stream", document.inputStream())
                    path.startsWith("fonts/") -> answer("font/ttf", context.assets.open(path))
                    path == "index.html" -> answer("text/html", context.assets.open("word/$path"))
                    path.endsWith(".js") -> answer("text/javascript", context.assets.open("word/$path"))
                    path.endsWith(".css") -> answer("text/css", context.assets.open("word/$path"))
                    else -> refused()
                }
            } catch (_: FileNotFoundException) {
                refused()
            }
        }

        /** With "nosniff" the document can never pass for a script, whatever it contains. */
        private fun answer(type: String, body: InputStream) =
            WebResourceResponse(type, if (type.startsWith("text/")) "utf-8" else null, 200, "OK", mapOf("X-Content-Type-Options" to "nosniff"), body)

        private fun refused() = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        /** The page never leaves its place; links are followed by the app only after a question. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

        override fun onPageFinished(view: WebView, url: String) {
            // The script answers before the page counts as finished, unless the web view does not understand it.
            main.postDelayed({ if (!closed && !loaded) on("error", context.getString(R.string.word_webview_old)) }, 3000)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Mostly too little memory. The app itself goes on.
            if (!closed) on("gone", null)
            return true
        }
    }

    private companion object {
        /** Reserved by RFC 6761: no such computer can exist. */
        const val HOST = "word.invalid"
        const val ORIGIN = "https://$HOST/"
    }
}
