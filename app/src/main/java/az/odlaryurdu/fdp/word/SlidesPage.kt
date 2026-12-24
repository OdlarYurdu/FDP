package az.odlaryurdu.fdp.word

import android.annotation.SuppressLint
import android.content.Context
import az.odlaryurdu.fdp.web.OfflinePage
import java.io.File
import java.io.InputStream

/** Lays out all the slides of a presentation, one under the other, to be printed. See word/src/slides.js. */
@SuppressLint("ViewConstructor")
class SlidesPage(context: Context, private val document: File, on: (event: String, value: Any?) -> Unit) : OfflinePage(context, on) {

    init {
        loadUrl(ORIGIN + "index.html")
    }

    override fun start() = call("open")

    override fun file(path: String): Pair<String, InputStream>? = when {
        path == "document.pptx" -> typeOf(path) to document.inputStream()
        path.startsWith("fonts/") -> typeOf(path) to context.assets.open(path)
        path.endsWith(".html") || path.endsWith(".js") || path.endsWith(".css") -> typeOf(path) to context.assets.open("slides/$path")
        else -> null
    }
}
