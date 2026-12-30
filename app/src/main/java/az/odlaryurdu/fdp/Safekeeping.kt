package az.odlaryurdu.fdp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import az.odlaryurdu.fdp.data.Recovery
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.word.SlidesModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Keeps copies of unsaved work, and offers them when the system has ended the app before it was saved. */
class Safekeeping(private val app: AppModel, private val recovery: Recovery) {
    private val found = mutableStateListOf<Recovery.Found>().apply { addAll(recovery.find()) }
    /** What was found is being opened: the next one has to wait, or it would come between. */
    private var restoring by mutableStateOf(false)
    /** Unsaved work from a run that the system ended, as soon as there is a place to open it. */
    val recovered: Recovery.Found?
        get() = if (app.opening || restoring || app.editor != null) null else found.firstOrNull { f -> f.isOffice || app.readers.none { it.isDirty && it.uri.toString() == f.uri } }

    /** Keeps the changes in [doc] every now and then, for as long as it is open. */
    fun watch(doc: ReaderModel) {
        app.scope.launch {
            while (true) {
                delay(5000)
                if (doc !in app.readers) break
                if (doc.saving.wantsKeeping()) withContext(NonCancellable) { storeReader(doc) }
            }
        }
    }

    /** What was restored could not be opened, like without its password: it is offered again. */
    fun offer(work: Recovery.Found) {
        found += work
    }

    /** Called when the app leaves the screen; from then on the system may end it at any time. */
    fun onBackground() {
        app.scope.launch(NonCancellable) { storeUnsaved() }
    }

    /** Returns false when unsaved work could not be kept. */
    suspend fun storeUnsaved(): Boolean {
        app.reader?.remember()
        // Marks on a PDF can wait behind its Word copy or another document, so all are kept.
        var kept = storeEditor()
        for (doc in app.readers.toList()) kept = storeReader(doc) && kept
        return kept
    }

    /** The copies are written one after the other: two at once would write into the same file. */
    private val storing = Mutex()

    private suspend fun storeEditor(): Boolean = storing.withLock {
        val e = app.editor?.takeIf { it.isDirty } ?: return true
        // There is nothing to copy yet, and nothing has failed.
        if (!e.isOpen) return false
        val slot = if (e is SlidesModel) recovery.slides else recovery.word
        store(slot, { slot.describe(e.uri?.toString().orEmpty(), e.title, e.protected) }, e::snapshot) { e === app.editor && e.isDirty }
    }

    private suspend fun storeReader(doc: ReaderModel): Boolean = storing.withLock {
        val slot = app.places[doc]?.slot ?: return true
        // Restored work that waits for its password still has its copy.
        if (doc.phase != ReaderModel.Phase.Ready) return true
        if (!doc.isDirty) {
            // Changes that have been undone must not be offered again.
            slot.forget()
            return true
        }
        // Marks on a Word document are kept in a PDF, which must never be written over it.
        val asPdf = doc.word != null
        store(
            slot,
            { if (asPdf) slot.describe("", doc.title.substringBeforeLast('.') + ".pdf") else slot.describe(doc.uri.toString(), doc.title, bookmarks = doc.bookmarks.moved) },
            doc.saving::snapshot,
        ) { doc in app.readers && doc.isDirty }
    }

    private suspend fun store(slot: Recovery.Slot, describe: () -> Unit, copy: suspend (File) -> Boolean, wanted: () -> Boolean): Boolean {
        // Before, so that the system can never end the app between a copy and its name; and after, because the
        // document may have been saved in another place meanwhile.
        if (runCatching(describe).isFailure || !copy(slot.file)) {
            if (wanted()) app.messages.trySend(Message(R.string.msg_not_kept))
            return false
        }
        // Meanwhile the user may have come back and saved or discarded the changes.
        if (wanted()) runCatching(describe) else slot.forget()
        return true
    }

    fun restore() {
        val r = recovered ?: return
        found -= r
        restoring = true
        app.scope.launch {
            try {
                val work = app.files.newWorkFile(r.title)
                withContext(Dispatchers.IO) { r.file.copyTo(work, overwrite = true) }
                val uri = r.uri.ifEmpty { null }?.toUri()
                if (r.isWord) {
                    app.editWord(uri, r.title, work, unsaved = true, protected = r.protected)
                    recovery.word.adopt(r)
                } else if (r.isSlides) {
                    app.editSlides(uri, r.title, work, unsaved = true)
                    recovery.slides.adopt(r)
                } else if (uri != null) {
                    app.show(uri, r.title, work, unsaved = true, bookmarks = r.bookmarks)
                    val slot = app.places[app.reader]?.slot
                    // A copy of another document that is still being written may have had this place before.
                    storing.withLock { slot?.adopt(r) }
                } else {
                    // Without a place of its own it gets one in the app.
                    val own = withContext(Dispatchers.IO) { app.files.newOwnFile(r.title).also { work.copyTo(it) } }
                    app.show(own.toUri(), r.title, work, unsaved = false)
                    recovery.discard(r)
                }
            } catch (e: IOException) {
                // The copy stays where it is and is offered again at the next start.
                app.messages.trySend(Message.of(e))
            } finally {
                restoring = false
            }
        }
    }

    fun discard() {
        val r = recovered ?: return
        found -= r
        recovery.discard(r)
    }

    /** Keeps what is written in the editor that is open now, every now and then until it is closed. */
    fun watchEditor() {
        val e = app.editor
        app.scope.launch {
            while (true) {
                delay(1000)
                if (e == null || e !== app.editor) break
                if (e.wantsKeeping()) withContext(NonCancellable) { storeEditor() }
            }
        }
    }
}
