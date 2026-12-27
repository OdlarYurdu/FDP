package az.odlaryurdu.fdp.word

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import az.odlaryurdu.fdp.web.OfflinePage
import java.io.File
import java.io.IOException
import java.io.InputStream

/** SuperDoc, the free Word editor, with one document. */
@SuppressLint("ViewConstructor")
class WordPage(
    context: Context,
    @Volatile private var document: File?,
    printing: Boolean,
    author: String,
    private var password: String? = null,
    on: (event: String, value: Any?) -> Unit,
) : OfflinePage(context, on) {

    /** Where the page writes to, under which name, and how much more it may. */
    private var saving: File? = null
    private var savingAs = ""
    private var left = 0L
    private var saves = 0
    private val lock = Any()
    /** The names of the drawings, whose numbers the page asks for. To look for them each time would take long with many. */
    @Volatile private var drawings: List<String>? = null

    init {
        isVerticalScrollBarEnabled = !printing
        if (printing) showSheets()
        loadUrl(ORIGIN + "index.html?" + (if (printing) "print=1&" else "") + "author=" + Uri.encode(author))
    }

    override val hasWork get() = document != null

    /** For a page that was made without one. */
    fun give(file: File, password: String?) {
        document = file
        this.password = password
        begin()
    }

    override fun start() = call("open", password)

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = super.onCreateInputConnection(outAttrs)?.let(::DeletingConnection)

    override fun file(path: String): Pair<String, InputStream>? = document?.let { ofDocument(path, it) } ?: when {
        path.startsWith("fonts/") -> typeOf(path) to context.assets.open(path)
        // Shared with the formula editor.
        path == "math.js" -> typeOf(path) to context.assets.open("formula/$path")
        path.endsWith(".html") || path.endsWith(".js") || path.endsWith(".css") -> typeOf(path) to context.assets.open("word/$path")
        else -> null
    }

    private fun ofDocument(path: String, document: File): Pair<String, InputStream>? = when {
        path == "document.docx" -> typeOf(path) to document.inputStream()
        path == "has-math" -> "text/plain" to (if (WordFile.hasEquations(document)) "1" else "0").byteInputStream()
        path == "drawings" -> "text/plain" to WordFile.drawings(document).also { drawings = it }.joinToString("\n").byteInputStream()
        path.startsWith("drawing/") -> drawings?.getOrNull(path.substring(8).toIntOrNull() ?: -1)?.let { "application/octet-stream" to WordFile.drawing(document, it).inputStream() }
        else -> null
    }

    /**
     * Stores the document in [to]. The answer comes as the event "saved". A copy that is stored [quietly] leaves the
     * word that is being written to the keyboard. Returns the name that the answer has: when one takes too long and
     * another is begun, nothing of the first may get into the second.
     */
    fun save(to: File, quietly: Boolean = false): String {
        val id = synchronized(lock) {
            to.delete()
            saving = to
            left = WordFile.MAX_UNPACKED
            "save-${++saves}".also { savingAs = it }
        }
        call(if (quietly) "keep" else "save", id)
        return id
    }

    override fun receive(id: String, part: String) {
        val bytes = Base64.decode(part, Base64.DEFAULT)
        synchronized(lock) {
            if (id != savingAs) return
            left -= bytes.size
            if (left < 0) throw IOException("The document is too large")
            saving?.appendBytes(bytes)
        }
    }
}
