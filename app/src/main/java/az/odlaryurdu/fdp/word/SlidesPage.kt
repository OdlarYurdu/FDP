package az.odlaryurdu.fdp.word

import android.annotation.SuppressLint
import android.content.Context
import az.odlaryurdu.fdp.web.OfflinePage
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/** Lays out all the slides of a presentation, one under the other, to be printed, or the one with the number [editing] to change its text. See word/src/slides.js. */
@SuppressLint("ViewConstructor")
class SlidesPage(context: Context, @Volatile private var document: File?, private val editing: Int? = null, on: (event: String, value: Any?) -> Unit) : OfflinePage(context, on) {

    init {
        if (editing == null) showSheets()
        loadUrl(ORIGIN + "index.html")
    }

    override val hasWork get() = document != null

    /** For a page that was made without one. */
    fun give(file: File) {
        document = file
        begin()
    }

    override fun start() = call("open", editing?.let { JSONObject().put("at", it) })

    override fun file(path: String): Pair<String, InputStream>? = when {
        path == "document.pptx" -> document?.let { typeOf(path) to it.inputStream() }
        path.startsWith("fonts/") -> typeOf(path) to context.assets.open(path)
        path.endsWith(".html") || path.endsWith(".js") || path.endsWith(".css") -> typeOf(path) to context.assets.open("slides/$path")
        else -> null
    }
}
