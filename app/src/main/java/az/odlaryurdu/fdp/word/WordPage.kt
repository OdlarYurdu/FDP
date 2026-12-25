package az.odlaryurdu.fdp.word

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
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

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = super.onCreateInputConnection(outAttrs)?.let(::DeletingConnection)

    override fun file(path: String): Pair<String, InputStream>? = when {
        path == "document.docx" -> typeOf(path) to document.inputStream()
        path == "has-math" -> "text/plain" to (if (WordFile.hasEquations(document)) "1" else "0").byteInputStream()
        path == "drawings" -> "text/plain" to WordFile.drawings(document).joinToString("\n").byteInputStream()
        path.startsWith("drawing/") -> WordFile.drawings(document).getOrNull(path.substring(8).toIntOrNull() ?: -1)?.let { "application/octet-stream" to WordFile.drawing(document, it).inputStream() }
        path.startsWith("fonts/") -> typeOf(path) to context.assets.open(path)
        // Shared with the formula editor.
        path == "math.js" -> typeOf(path) to context.assets.open("formula/$path")
        path.endsWith(".html") || path.endsWith(".js") || path.endsWith(".css") -> typeOf(path) to context.assets.open("word/$path")
        else -> null
    }

    /**
     * Stores the document in [to]. The answer comes as the event "saved". A copy that is stored [quietly] leaves the
     * word that is being written to the keyboard.
     */
    fun save(to: File, quietly: Boolean = false) {
        to.delete()
        saving = to
        call(if (quietly) "keep" else "save", to.name)
    }

    override fun receive(id: String, part: String) {
        saving?.takeIf { it.name == id }?.appendBytes(Base64.decode(part, Base64.DEFAULT))
    }
}
