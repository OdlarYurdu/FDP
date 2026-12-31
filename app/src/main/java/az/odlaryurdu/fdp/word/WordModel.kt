package az.odlaryurdu.fdp.word

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.engine.SearchOptions
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.SearchState
import az.odlaryurdu.fdp.web.FormulaDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** How the text at the caret looks and what can be done with it. */
data class WordState(
    val on: Set<String> = emptySet(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val selected: Boolean = false,
    val inTable: Boolean = false,
    val size: Float? = null,
    val font: String? = null,
    val align: String? = null,
    val style: String? = null,
    val color: String? = null,
    val highlight: String? = null,
    val link: String? = null,
) {
    companion object {
        fun of(o: JSONObject): WordState {
            fun text(key: String) = o.opt(key)?.takeIf { it is String || it is Number }?.toString()?.ifBlank { null }
            val on = o.optJSONArray("on")
            return WordState(
                on = List(on?.length() ?: 0) { on!!.getString(it) }.toSet(),
                canUndo = o.optBoolean("undo"), canRedo = o.optBoolean("redo"), selected = o.optBoolean("selected"), inTable = o.optBoolean("table"),
                size = text("font-size")?.removeSuffix("pt")?.toFloatOrNull(),
                font = text("font-family")?.substringBefore(',')?.trim('"', '\'', ' '),
                align = text("text-align"), style = text("linked-style"), color = text("text-color"), highlight = text("highlight-color"), link = text("link"),
            )
        }
    }
}

/** One Word document that is being edited. */
@Stable
class WordModel(
    private val context: Context,
    /** Where the document lives, or null while it exists only here, like one made from a PDF. */
    uri: Uri?,
    title: String,
    private val source: File,
    unsaved: Boolean,
    /** Had a password. The editor writes files without one, so the original must not be replaced. */
    protected: Boolean,
    /** Made from a PDF, so that a PDF is all the user may want of it. */
    private val fromPdf: Boolean,
    parent: CoroutineScope,
    private val files: DocumentFiles,
    private val author: String,
    private val messages: Channel<Message>,
    private val onSaved: () -> Unit,
) : OpenEditor {
    sealed interface Phase {
        data object Loading : Phase
        data class Password(val wrong: Boolean) : Phase
        data class Failed(@param:StringRes val reason: Int, val detail: String? = null) : Phase
        data object Ready : Phase
    }

    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val saving = Mutex()
    private var saved: CompletableDeferred<String?>? = null
    private var password: String? = null

    override var protected = protected
        private set
    override var uri by mutableStateOf(uri)
        private set
    override var title by mutableStateOf(title)
        private set
    var phase by mutableStateOf<Phase>(Phase.Loading)
        private set
    var state by mutableStateOf(WordState())
        private set
    var pages by mutableIntStateOf(0)
        private set
    override var isDirty by mutableStateOf(unsaved)
        private set
    override var busy by mutableStateOf<Int?>(null)
        private set
    /** Paragraph styles the document has, by their Word names. */
    var styles by mutableStateOf<List<String>>(emptyList())
        private set
    /** Cut, copy and paste are shown after a long press. */
    var clipboardMenu by mutableStateOf(false)
    /** The menu was called where nothing is selected, to paste there. It stays until something else happens. */
    private var pasting = false
    /** Where the document was last saved, as a Word file or a PDF. */
    override var savedAs: Uri? = null
        private set
    /** The equation that is being written. */
    var formula by mutableStateOf<FormulaDraft<Int>?>(null)
    /** Counts changes, so that a change made while saving is not taken for saved. */
    private var changes = 0
    /** The changes from before the page was loaded again; the page counts from zero. */
    private var earlier = 0
    /** The changes that the file written last has. */
    private var written = 0
    /** The name of the latest attempt to write the document. */
    private var attempt = ""
    /** The changes that [source] already has. */
    private var kept = 0
    private var changedAt = 0L
    private var keptAt = SystemClock.elapsedRealtime()

    /** Keeping a long document safe takes a moment in which nobody can write, so a pause in the writing is used. */
    override fun wantsKeeping(): Boolean {
        if (changes == kept || busy != null || phase != Phase.Ready) return false
        val now = SystemClock.elapsedRealtime()
        return now - keptAt > KEEP_EVERY && now - changedAt > PAUSE || now - keptAt > KEEP_AT_LAST
    }

    /** What to do once the file the user is choosing is written. Turning the phone meanwhile must not lose it. */
    var afterSave: () -> Unit = {}

    /** Lives as long as the document: turning the phone must not load it again. */
    var page by mutableStateOf(newPage())
        private set

    private fun newPage() = WordPage(context, source, printing = false, author, password, ::on)

    private fun on(event: String, value: Any?) {
        when (event) {
            "ready" -> phase = Phase.Ready
            "state" -> (value as? JSONObject)?.let {
                state = WordState.of(it)
                if (!state.selected && !pasting) clipboardMenu = false
            }
            "styles" -> (value as? org.json.JSONArray)?.let { a -> styles = List(a.length()) { a.getString(it) } }
            "hold" -> {
                pasting = true
                clipboardMenu = true
            }
            // A key that is held down asks for the same equation again and again.
            "formula" -> if (formula == null) (value as? JSONObject)?.let {
                formula = FormulaDraft(it.getInt("at"), it.getString("latex"), it.optBoolean("start"))
                clipboardMenu = false
                hideKeyboard()
            }
            "pages" -> pages = (value as? Int) ?: pages
            "changed" -> {
                changes = earlier + (value as? Int ?: 0)
                changedAt = SystemClock.elapsedRealtime()
                isDirty = true
                pasting = false
                if (!state.selected) clipboardMenu = false
            }
            "found" -> (value as? JSONObject)?.let { search = search.copy(current = it.getInt("current"), running = false); found = it.getInt("count") }
            "locked" -> say(R.string.msg_word_locked)
            "replaced" -> say(R.string.msg_replaced, value ?: 0)
            "password" -> phase = Phase.Password(wrong = value == "password-invalid")
            "keyboard" -> {
                // The end of a long press leaves its menu open.
                if (value != true) {
                    pasting = false
                    clipboardMenu = state.selected
                }
                showKeyboard()
            }
            // The answer to an earlier attempt may come late.
            "saved" -> (value as? JSONObject)?.takeIf { it.optString("id") == attempt }?.let {
                written = earlier + it.optInt("changes")
                saved?.complete(it.optString("error").ifEmpty { null })
            }
            "error" -> if (phase != Phase.Ready) phase = Phase.Failed(R.string.msg_damaged, value?.toString()) else say(R.string.msg_unexpected)
            "badImage" -> say(R.string.msg_bad_image)
            "old" -> phase = Phase.Failed(R.string.webview_old)
            "gone" -> {
                saved?.completeExceptionally(IOException("The Word page stopped"))
                // A web view that crashes before the page has even appeared is too old for it; else the memory was too short.
                if (phase == Phase.Loading) phase = Phase.Failed(if (value == true) R.string.webview_old else R.string.too_heavy) else resume()
            }
        }
    }

    /** The system may end the web view when memory is short. The document goes on from its last copy. */
    private fun resume() {
        val now = SystemClock.elapsedRealtime()
        if (phase != Phase.Ready || now - resumedAt < 60_000) {
            phase = Phase.Failed(R.string.word_stopped)
            return
        }
        resumedAt = now
        state = WordState()
        reload()
        if (isDirty) say(R.string.word_resumed)
    }

    private var resumedAt = -60_000L

    /** After the editor has stopped: once more from the last copy. */
    fun retry() {
        resumedAt = SystemClock.elapsedRealtime()
        state = WordState()
        reload()
    }

    fun open(withPassword: String) {
        password = withPassword
        reload()
    }

    private fun reload() {
        phase = Phase.Loading
        earlier = changes
        page.close()
        page = newPage()
    }

    private var asked = 0
    private val askAgain: Runnable = Runnable {
        if (asked < 5 && page.hasWindowFocus() && page.hasFocus() && page.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false) askForKeyboard()
    }

    private fun showKeyboard() {
        asked = 0
        askForKeyboard()
    }

    /**
     * The web view hears a moment later than this that its page takes letters now. The system can forget what it was asked
     * before that, so it is asked again while no keyboard has come.
     */
    private fun askForKeyboard() {
        asked++
        page.requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(page, 0)
        page.removeCallbacks(askAgain)
        page.postDelayed(askAgain, 500)
    }

    private fun hideKeyboard() {
        page.removeCallbacks(askAgain)
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(page.windowToken, 0)
    }

    fun say(text: Int, vararg args: Any) = messages.trySend(Message(text, *args))

    // ---- Editing ------------------------------------------------------------------------------

    /** Runs a command of the editor on the selection or at the caret. */
    fun run(command: String, value: String? = null) = page.call("run", command, value)
    fun setLink(address: String?) {
        val whole = address?.let(::wholeAddress)
        page.call("run", "link", JSONObject().put("href", whole ?: JSONObject.NULL)) { if (it == false) say(R.string.msg_failed, whole.orEmpty()) }
    }
    fun addTable(rows: Int, columns: Int) = page.call("run", "table-insert", JSONObject().put("rows", rows).put("cols", columns))
    fun setStyle(id: String) = page.call("setStyle", id)

    // ---- Search -------------------------------------------------------------------------------

    var search by mutableStateOf(SearchState())
        private set
    /** How many matches there are. */
    var found by mutableIntStateOf(0)
        private set

    fun find(query: String, options: SearchOptions = search.options) {
        search = SearchState(query, options, running = query.isNotBlank())
        if (query.isBlank()) found = 0
        page.call("find", query, JSONObject().put("whole", options.wholeWord).put("matchCase", options.matchCase).put("accents", options.ignoreDiacritics))
    }
    fun nextHit(step: Int) = page.call("findStep", step)
    fun replaceHit(new: String) = page.call("replaceFound", new)
    fun replaceAllHits(new: String) = page.call("replaceAllFound", new)
    fun endSearch() {
        search = SearchState(options = search.options)
        found = 0
        page.call("endFind")
    }

    fun undo() = run("undo")
    fun redo() = run("redo")
    fun selectAll() = page.call("selectAll")

    fun copy(cut: Boolean = false) = page.call("copy") { answer ->
        val o = answer as? JSONObject ?: return@call
        val clip = ClipData.newHtmlText(title, o.optString("text"), o.optString("html"))
        runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
            .onSuccess { if (cut) page.call("removeCopied") }.onFailure { messages.trySend(Message.of(it)) }
    }

    fun paste() {
        val item = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return
        // A copied file has only an address, and that is no text.
        val text = item.text?.toString() ?: item.htmlText?.let { item.coerceToText(context).toString() }
        if (text == null) say(R.string.msg_nothing_to_paste) else page.call("paste", item.htmlText, text)
    }

    fun addImage(bytes: ByteArray, type: String) = page.call("addImage", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP), type)

    fun writeFormula() {
        formula = FormulaDraft()
        hideKeyboard()
        page.call("prepareMath")
    }

    /** Puts the equation that was written in its place, or takes the old one away when there is none. */
    fun setFormula(draft: FormulaDraft<Int>, omml: String?) {
        // Two quick taps must not put it there twice.
        if (formula !== draft) return
        formula = null
        page.requestFocus()
        page.call("addFormula", omml, draft.place, draft.original.takeIf { draft.place != null })
    }

    // ---- Saving -------------------------------------------------------------------------------

    fun canSaveInPlace() = !protected && uri?.let(files::canWrite) == true

    /** Writes the document as it is now to a private file. Returns which of the [changes] it has. */
    private suspend fun writeTo(file: File, quietly: Boolean = false): Int = saving.withLock {
        if (phase is Phase.Failed) {
            // The last copy is all there is. It may lack the latest changes.
            withContext(Dispatchers.IO) { source.copyTo(file, overwrite = true) }
            return@withLock kept
        }
        if (phase != Phase.Ready) throw IOException("Not open")
        val answer = CompletableDeferred<String?>()
        saved = answer
        try {
            attempt = page.save(file, quietly)
            withTimeout(60_000) { answer.await() }?.let { throw IOException(it) }
            withContext(Dispatchers.IO) {
                if (!WordFile.isWord(file)) throw IOException("The document could not be written")
                val part = File(source.path + ".part")
                file.copyTo(part, overwrite = true)
                if (!part.renameTo(source)) throw IOException("The copy could not be kept")
            }
            // The editor writes without a password.
            password = null
            kept = written
            written
        } finally {
            // After a failure it must not be tried again every second.
            keptAt = SystemClock.elapsedRealtime()
            saved = null
        }
    }

    private fun task(label: Int, block: suspend () -> Unit) {
        if (busy != null) return
        busy = label
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                if (e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                messages.trySend(Message.of(e))
            } catch (e: Exception) {
                messages.trySend(Message.of(e))
            } finally {
                busy = null
            }
        }
    }

    fun save(to: Uri = uri!!, then: () -> Unit = {}) = task(R.string.busy_saving) {
        val file = files.newWorkFile("x.docx")
        try {
            val has = writeTo(file)
            // The editor writes without a password. After it has stopped, the file may still be the one with it.
            val opened = protected && withContext(Dispatchers.IO) { WordFile.isWord(file) }
            withContext(Dispatchers.IO) { files.write(file, to) }
            if (opened) protected = false
            uri = to
            savedAs = to
            title = withContext(Dispatchers.IO) { files.displayName(to) }
            if (changes == has) isDirty = false
            onSaved()
            sayWritten(has, if (opened) R.string.msg_saved_open else R.string.msg_saved)
            then()
        } finally {
            file.delete()
        }
    }

    /** Writes the document as a PDF; the Word document stays as it is. */
    fun savePdf(to: Uri, then: () -> Unit = {}) = task(R.string.busy_saving) {
        val pdf = files.newWorkFile("x.pdf")
        try {
            val has = pdfTo(pdf)
            withContext(Dispatchers.IO) { files.write(pdf, to) }
            savedAs = to
            // A copy made from a PDF is meant to become one again; nothing is left to save.
            if (fromPdf && uri == null && changes == has) {
                isDirty = false
                onSaved()
            }
            sayWritten(has, R.string.msg_saved)
            then()
        } finally {
            pdf.delete()
        }
    }

    private fun sayWritten(has: Int, usual: Int) = say(if (phase is Phase.Failed && changes != has) R.string.msg_saved_older else usual)

    private suspend fun pdfTo(pdf: File): Int {
        val word = files.newWorkFile("x.docx")
        try {
            return writeTo(word).also { WordToPdf.convert(context, word, pdf) }
        } finally {
            word.delete()
        }
    }

    fun share(asPdf: Boolean, then: (File) -> Unit) = task(R.string.busy_saving) {
        val file = files.shareFile(title.substringBeforeLast('.') + if (asPdf) ".pdf" else ".docx")
        if (asPdf) pdfTo(file) else writeTo(file)
        // The editor writes without a password, and whoever gets the copy can open it.
        if (protected && withContext(Dispatchers.IO) { asPdf || WordFile.isWord(file) }) say(R.string.msg_saved_open)
        then(file)
    }

    override val isOpen get() = phase == Phase.Ready || phase is Phase.Failed

    override suspend fun snapshot(file: File): Boolean {
        if (!isDirty || phase != Phase.Ready && phase !is Phase.Failed) return false
        val part = File(file.path + ".part")
        return runCatching {
            writeTo(part, quietly = true)
            part.renameTo(file)
        }.getOrDefault(false).also { part.delete() }
    }

    override fun close() {
        scope.cancel()
        // Whoever waits for a copy need not wait any longer.
        saved?.completeExceptionally(IOException("The document was closed"))
        page.close()
        source.delete()
    }

    private companion object {
        /** Unsaved work is kept safe this often, in a pause of this length, or at the latest after that long (ms). */
        const val KEEP_EVERY = 45_000L
        const val PAUSE = 4_000L
        const val KEEP_AT_LAST = 300_000L
    }
}

/** An address as people write it, with all that makes it one. */
internal fun wholeAddress(text: String): String = when {
    // Something like "example.com:8080" is no scheme.
    text.startsWith("#") || Regex("[A-Za-z][A-Za-z0-9+.-]*:(?!\\d).*").matches(text) -> text
    Regex("[^\\s/@]+@[^\\s/@]+").matches(text) -> "mailto:$text"
    else -> "https://$text"
}
