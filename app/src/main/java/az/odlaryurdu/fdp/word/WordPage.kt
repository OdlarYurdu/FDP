package az.odlaryurdu.fdp.word

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import az.odlaryurdu.fdp.web.OfflinePage
import java.io.File
import java.io.InputStream

/** SuperDoc, the free Word editor, with one document. */
@SuppressLint("ViewConstructor")
class WordPage(
    context: Context,
    private val document: File,
    printing: Boolean,
    author: String,
    private val password: String? = null,
    on: (event: String, value: Any?) -> Unit,
) : OfflinePage(context, on) {

    @Volatile private var saving: File? = null

    init {
        isVerticalScrollBarEnabled = !printing
        loadUrl(ORIGIN + "index.html?" + (if (printing) "print=1&" else "") + "author=" + Uri.encode(author))
    }

    override fun start() = call("open", password)

    override fun file(path: String): Pair<String, InputStream>? = when {
        path == "document.docx" -> typeOf(path) to document.inputStream()
        path == "has-math" -> "text/plain" to (if (WordFile.hasEquations(document)) "1" else "0").byteInputStream()
        path.startsWith("fonts/") -> typeOf(path) to context.assets.open(path)
        // Shared with the formula editor.
        path == "math.js" -> typeOf(path) to context.assets.open("formula/$path")
        path.endsWith(".html") || path.endsWith(".js") || path.endsWith(".css") -> typeOf(path) to context.assets.open("word/$path")
        else -> null
    }

    /** Stores the document in [to]. The answer comes as the event "saved". */
    fun save(to: File) {
        to.delete()
        saving = to
        call("save", to.name)
    }

    override fun receive(id: String, part: String) {
        saving?.takeIf { it.name == id }?.appendBytes(Base64.decode(part, Base64.DEFAULT))
    }
}
