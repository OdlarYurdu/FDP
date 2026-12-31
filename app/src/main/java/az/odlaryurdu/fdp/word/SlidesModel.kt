package az.odlaryurdu.fdp.word

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.reader.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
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

/** A presentation whose text is being changed. Only the slides with new text are written anew; the rest of the file stays as it is. */
@Stable
class SlidesModel(
    private val context: Context,
    uri: Uri?,
    title: String,
    private val source: File,
    unsaved: Boolean,
    start: Int,
    parent: CoroutineScope,
    private val files: DocumentFiles,
    private val messages: Channel<Message>,
    private val onSaved: () -> Unit,
) : OpenEditor {
    sealed interface Phase {
        data object Loading : Phase
        data class Failed(@param:StringRes val reason: Int, val detail: String? = null) : Phase
        data object Ready : Phase
    }

    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val saving = Mutex()
    /** What the page is to answer when the document is written. One that is gone never does. */
    private var parts: CompletableDeferred<JSONObject?>? = null

    override var uri by mutableStateOf(uri)
        private set
    override var title by mutableStateOf(title)
        private set
    override var isDirty by mutableStateOf(unsaved)
        private set
    override var savedAs: Uri? = null
        private set
    override val protected get() = false
    override val isOpen get() = phase != Phase.Loading
    var phase by mutableStateOf<Phase>(Phase.Loading)
        private set
    override var busy by mutableStateOf<Int?>(null)
        private set
    var slide by mutableIntStateOf(start)
        private set
    var count by mutableIntStateOf(0)
        private set
    /** How many texts of the slide can be changed. */
    var texts by mutableIntStateOf(0)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** The text that is being changed; [id] is what the page calls it. */
    class Chosen(val id: Int, text: String) {
        var value by mutableStateOf(TextFieldValue(text, TextRange(text.length)))
        internal var sent = text
        internal var waiting = false
    }
    var chosen by mutableStateOf<Chosen?>(null)
        private set

    /** What kind of presentation this is, whatever its name says. */
    var extension by mutableStateOf("pptx")
        private set

    init {
        scope.launch { extension = withContext(Dispatchers.IO) { runCatching { WordFile.slidesExtension(source) }.getOrDefault("pptx") } }
    }

    private var changes = 0
    /** The changes from before the page was loaded again; the page counts from zero. */
    private var earlier = 0
    /** The changes that [source] already has. */
    private var kept = 0
    private var changedAt = 0L
    private var keptAt = SystemClock.elapsedRealtime()
    /** What to do once the file the user is choosing is written. */
    var afterSave: () -> Unit = {}

    var page by mutableStateOf(newPage())
        private set

    private fun newPage() = SlidesPage(context, source, slide, ::on)

    private fun on(event: String, value: Any?) {
        when (event) {
            "ready" -> {
                count = value as? Int ?: 0
                phase = Phase.Ready
            }
            "state" -> (value as? JSONObject)?.let {
                slide = it.optInt("slide")
                texts = it.optInt("texts")
                canUndo = it.optBoolean("undo")
                canRedo = it.optBoolean("redo")
                val now = earlier + it.optInt("changes")
                if (now != changes) {
                    changes = now
                    changedAt = SystemClock.elapsedRealtime()
                    isDirty = true
                }
            }
            "chosen" -> chosen = (value as? JSONObject)?.let { Chosen(it.getInt("id"), it.getString("text")) }
            "error" -> phase = Phase.Failed(R.string.msg_damaged, value?.toString())
            "old" -> phase = Phase.Failed(R.string.webview_old)
            "gone" -> {
                val now = SystemClock.elapsedRealtime()
                if (phase != Phase.Ready || now - resumedAt < 60_000) phase = Phase.Failed(if (value == true) R.string.webview_old else R.string.too_heavy)
                else {
                    retry()
                    if (isDirty) messages.trySend(Message(R.string.word_resumed))
                }
            }
        }
    }

    private var resumedAt = -60_000L

    /** Loads the page again, from the last copy. */
    fun retry() {
        resumedAt = SystemClock.elapsedRealtime()
        phase = Phase.Loading
        chosen = null
        writing = null
        parts?.complete(null)
        canUndo = false
        canRedo = false
        earlier = changes
        page.close()
        page = newPage()
    }

    fun show(index: Int) = then("show", index)
    fun next(by: Int) = then("step", by)
    fun leave() = then("leave")
    fun undo() = then("undo")
    fun redo() = then("redo")

    /** What was written comes before whatever is done next. */
    private fun then(function: String, vararg args: Any) {
        flush()
        page.call(function, *args)
    }

    fun write(value: TextFieldValue) {
        val c = chosen ?: return
        c.value = value
        writing = c
        if (!c.waiting) send(c)
    }

    private var writing: Chosen? = null

    /** Sends the last letters now, without waiting for the page to be ready with those before them. */
    private fun flush() {
        writing?.let(::send)
    }

    /** One after the other: a slow phone draws only what is latest. */
    private fun send(c: Chosen) {
        val text = c.value.text
        if (text == c.sent) return
        c.sent = text
        c.waiting = true
        page.call("write", c.id, text) {
            c.waiting = false
            send(c)
        }
    }

    // ---- Saving -------------------------------------------------------------------------------

    fun canSaveInPlace() = uri?.let(files::canWrite) == true

    override fun wantsKeeping(): Boolean {
        if (changes == kept || busy != null || phase != Phase.Ready) return false
        val now = SystemClock.elapsedRealtime()
        return now - keptAt > KEEP_EVERY && (now - changedAt > PAUSE || now - keptAt > KEEP_AT_LAST)
    }

    /** Writes the presentation as it is now. Returns which of the [changes] it has. */
    private suspend fun writeTo(file: File): Int = saving.withLock {
        if (phase is Phase.Failed) {
            withContext(Dispatchers.IO) { source.copyTo(file, overwrite = true) }
            return@withLock kept
        }
        if (phase != Phase.Ready) throw IOException("Not open")
        try {
            flush()
            val answer = CompletableDeferred<JSONObject?>().also { parts = it }
            page.call("parts") { answer.complete(it as? JSONObject) }
            val before = earlier
            val o = withTimeout(60_000) { answer.await() } ?: throw IOException("The slides could not be written")
            val changed = o.getJSONObject("files").let { f -> f.keys().asSequence().associateWith(f::getString) }
            withContext(Dispatchers.IO) {
                WordFile.replaceParts(source, file, changed)
                val part = File(source.path + ".part")
                try {
                    file.copyTo(part, overwrite = true)
                    if (!part.renameTo(source)) throw IOException("The copy could not be kept")
                } finally {
                    part.delete()
                }
            }
            kept = before + o.getInt("changes")
            kept
        } finally {
            keptAt = SystemClock.elapsedRealtime()
        }
    }

    private fun task(block: suspend () -> Unit) {
        if (busy != null) return
        busy = R.string.busy_saving
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                messages.trySend(Message.of(e))
            } catch (e: Exception) {
                messages.trySend(Message.of(e))
            } finally {
                busy = null
            }
        }
    }

    fun save(to: Uri = uri!!, then: () -> Unit = {}) = task {
        val file = files.newWorkFile("x.pptx")
        try {
            val has = writeTo(file)
            withContext(Dispatchers.IO) { files.write(file, to) }
            uri = to
            savedAs = to
            title = withContext(Dispatchers.IO) { files.displayName(to) }
            if (changes == has) isDirty = false
            onSaved()
            messages.trySend(Message(if (phase is Phase.Failed && changes != has) R.string.msg_saved_older else R.string.msg_saved))
            then()
        } finally {
            file.delete()
        }
    }

    fun share(then: (File) -> Unit) = task {
        val file = files.shareFile(title)
        writeTo(file)
        then(file)
    }

    override suspend fun snapshot(file: File): Boolean {
        if (!isDirty || !isOpen) return false
        val part = File(file.path + ".part")
        return runCatching {
            writeTo(part)
            part.renameTo(file)
        }.getOrDefault(false).also { part.delete() }
    }

    override fun close() {
        parts?.complete(null)
        scope.cancel()
        page.close()
        source.delete()
    }

    private companion object {
        const val KEEP_EVERY = 30_000L
        const val PAUSE = 3_000L
        /** Somebody who never stops writing is not left without a copy either. */
        const val KEEP_AT_LAST = 120_000L
    }
}
