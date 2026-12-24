package az.odlaryurdu.fdp.word

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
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

    /**
     * Stores the document in [to]. The answer comes as the event "saved". A copy that is stored [quietly] leaves the
     * word that is being written to the keyboard.
     */
    fun save(to: File, quietly: Boolean = false) {
        to.delete()
        saving = to
        call(if (quietly) "keep" else "save", to.name)
    }

    /** The word that the keyboard was writing has been finished by the page. It must begin anew. */
    fun restartKeyboard() {
        if (trial > 0) context.getSystemService(InputMethodManager::class.java).restartInput(this)
    }

    /** Whether the caret is in a word. */
    @Volatile private var inWord = false

    /**
     * A keyboard asks whether the next letter should be a capital one. While the page is drawn anew the web view knows
     * no text for a moment and says yes, even in the middle of a word.
     */
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs) ?: return null
        android.util.Log.i("fdpime", "create inWord=$inWord caps=${outAttrs.initialCapsMode} type=${outAttrs.inputType} sel=${outAttrs.initialSelStart} before=${outAttrs.getInitialTextBeforeCursor(12, 0)}")
        if (inWord) outAttrs.initialCapsMode = 0
        if (inWord && trial == 2) outAttrs.inputType = outAttrs.inputType and android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES.inv()
        return object : InputConnectionWrapper(connection, true) {
            override fun getCursorCapsMode(reqModes: Int): Int = super.getCursorCapsMode(reqModes).let {
                android.util.Log.i("fdpime", "caps inWord=$inWord was=$it")
                if (inWord) 0 else it
            }
            override fun getTextBeforeCursor(n: Int, flags: Int) = super.getTextBeforeCursor(n, flags).also { android.util.Log.i("fdpime", "before $n '${it?.takeLast(12)}'") }
            override fun getSurroundingText(b: Int, a: Int, flags: Int) = super.getSurroundingText(b, a, flags).also { android.util.Log.i("fdpime", "around '${it?.text?.takeLast(20)}' ${it?.selectionStart} ${it?.offset}") }
            override fun getExtractedText(r: android.view.inputmethod.ExtractedTextRequest?, flags: Int) = super.getExtractedText(r, flags).also { android.util.Log.i("fdpime", "extracted ${it?.text?.length} ${it?.selectionStart}") }
            override fun setComposingText(text: CharSequence?, p: Int) = super.setComposingText(text, p).also { android.util.Log.i("fdpime", "compose '$text'") }
            override fun commitText(text: CharSequence?, p: Int) = super.commitText(text, p).also { android.util.Log.i("fdpime", "commit '$text'") }
            override fun setComposingRegion(s: Int, e: Int) = super.setComposingRegion(s, e).also { android.util.Log.i("fdpime", "region $s $e") }
            override fun finishComposingText() = super.finishComposingText().also { android.util.Log.i("fdpime", "finish") }
        }
    }

    override fun receive(id: String, part: String) {
        if (id == "caret") inWord = part.isNotEmpty()
        saving?.takeIf { it.name == id }?.appendBytes(Base64.decode(part, Base64.DEFAULT))
    }

    companion object { @JvmField var trial = 1 }
}
