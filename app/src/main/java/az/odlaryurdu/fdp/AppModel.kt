package az.odlaryurdu.fdp

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.data.Library
import az.odlaryurdu.fdp.data.LibraryEntry
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.data.Updates
import az.odlaryurdu.fdp.engine.PageEditor
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.Ocr
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.ScanSession
import az.odlaryurdu.fdp.reader.Speech
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

enum class Screen { HOME, READER, SETTINGS, SCAN, ABOUT }

/** Holds the app together across screens and configuration changes. */
class AppModel(app: Application) : AndroidViewModel(app) {
    val settings = Settings(app)
    val files = DocumentFiles(app)
    private val writer = Mutex()
    val library = Library(File(app.filesDir, "library.json")) { work ->
        viewModelScope.launch(Dispatchers.IO + NonCancellable) { writer.withLock { work() } }
    }
    val messages = Channel<Message>(Channel.UNLIMITED)
    val ocr = Ocr(app)
    val speech = Speech(app, viewModelScope)
    private val fonts = BundledFonts(app)

    var screen by mutableStateOf(Screen.HOME)
    var reader by mutableStateOf<ReaderModel?>(null)
        private set
    var opening by mutableStateOf(false)
        private set
    /** Unsaved work found from a run that the system ended. */
    var recovered by mutableStateOf<Recovered?>(null)
        private set

    val updates = Updates(app, viewModelScope, settings, messages) { reader?.let { storeUnsaved(it) } }

    class Recovered(val uri: Uri, val title: String)

    private val recoveryFile = File(app.filesDir, "recovery/document.pdf").apply { parentFile!!.mkdirs() }
    private val recoveryInfo = File(app.filesDir, "recovery/info.json")

    init {
        // Development builds are signed differently and could not be replaced anyway.
        if (settings.checkUpdates && !BuildConfig.DEBUG) updates.check(asked = false)
        viewModelScope.launch {
            recovered = withContext(Dispatchers.IO) {
                files.cleanUp()
                if (!recoveryFile.exists()) return@withContext null
                runCatching { JSONObject(recoveryInfo.readText()).let { Recovered(it.getString("uri").toUri(), it.getString("title")) } }.getOrNull()
            }
        }
    }

    // ---- Documents ----------------------------------------------------------------------------

    /** Waits for the user to decide about unsaved changes in the current document. */
    var openNext by mutableStateOf<Uri?>(null)

    fun open(source: Uri) {
        if (opening) return
        if (reader?.isDirty == true) {
            openNext = source
            return
        }
        opening = true
        viewModelScope.launch {
            try {
                val opened = withContext(Dispatchers.IO) { files.open(source) }
                show(opened.uri, opened.title, opened.workFile, unsaved = false)
            } catch (e: Exception) {
                messages.trySend(Message(R.string.msg_cannot_open, e.message.orEmpty()))
                // The file is gone or access was withdrawn: such an entry is only in the way.
                val gone = e is FileNotFoundException || e.cause is SecurityException
                if (gone && library[source.toString()] != null) library.remove(source.toString())
            } finally {
                opening = false
            }
        }
    }

    private fun show(uri: Uri, title: String, work: File, unsaved: Boolean) {
        closeReader()
        reader = ReaderModel(uri, title, work, unsaved, viewModelScope, settings, library, files, fonts, messages, ::forgetRecovery)
        screen = Screen.READER
        // Documents that exist only in the app leave the list only when the user deletes them.
        library.trim { files.isOwn(it.uri.toUri()) }.forEach { files.forget(it.uri.toUri()) }
    }

    fun closeReader() {
        val old = reader ?: return
        speech.stop()
        old.close()
        reader = null
        forgetRecovery()
        if (screen == Screen.READER) screen = Screen.HOME
    }

    fun remove(entry: LibraryEntry) {
        library.remove(entry.uri)
        viewModelScope.launch(Dispatchers.IO) { files.forget(entry.uri.toUri()) }
    }

    fun togglePin(entry: LibraryEntry) = library.update(entry.uri, entry.title) { it.copy(pinned = !it.pinned) }

    /** Creates a document in the app's own folder and opens it. */
    private fun create(title: String, done: () -> Unit = {}, build: (File) -> Unit) {
        if (opening) return
        opening = true
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) { files.newOwnFile(title) }
                withContext(Engine.dispatcher) { build(file) }
                val work = files.newWorkFile(file.name)
                withContext(Dispatchers.IO) { file.copyTo(work) }
                show(file.toUri(), file.name, work, unsaved = false)
                done()
            } catch (e: Exception) {
                messages.trySend(Message(R.string.msg_failed, e.message.orEmpty()))
            } finally {
                opening = false
            }
        }
    }

    fun createBlank(title: String) = create(title) { PageEditor.createBlank(it) }

    fun createFromImages(title: String, sources: List<Uri>) = create(title) { file ->
        PageEditor.createFromImages(sources.map { Images.forPdf(files.readBytes(it)) }, file)
    }

    /** Turns the scanned pages into a document. They are given up only once it exists. */
    fun createFromScan(title: String, pictures: List<ByteArray>) = create(title, scan::clear) { PageEditor.createFromImages(pictures, it) }

    // ---- Scanning -----------------------------------------------------------------------------

    val scan = ScanSession(File(app.filesDir, "scan"))

    /** After the system has ended the app behind the camera, the photo must find its way back. */
    fun returnFromCamera() {
        if (scan.pendingPhoto != null) screen = Screen.SCAN
    }

    // ---- Recovery -----------------------------------------------------------------------------

    /** Called when the app leaves the screen; from then on the system may end it at any time. */
    fun onBackground() {
        val doc = reader ?: return
        viewModelScope.launch(NonCancellable) { storeUnsaved(doc) }
    }

    private suspend fun storeUnsaved(doc: ReaderModel) {
        doc.remember()
        if (!doc.isDirty || !doc.snapshot(recoveryFile)) return
        // Meanwhile the user may have come back and saved or discarded the changes.
        if (doc !== reader || !doc.isDirty) forgetRecovery()
        else recoveryInfo.writeText(JSONObject().put("uri", doc.uri.toString()).put("title", doc.title).toString())
    }

    fun restoreRecovered() {
        val r = recovered ?: return
        recovered = null
        viewModelScope.launch {
            val work = files.newWorkFile(r.title)
            withContext(Dispatchers.IO) { recoveryFile.copyTo(work, overwrite = true) }
            show(r.uri, r.title, work, unsaved = true)
        }
    }

    fun discardRecovered() {
        recovered = null
        forgetRecovery()
    }

    private fun forgetRecovery() {
        recoveryFile.delete()
        recoveryInfo.delete()
    }

    override fun onCleared() {
        reader?.close()
        speech.shutdown()
        updates.close()
    }
}

