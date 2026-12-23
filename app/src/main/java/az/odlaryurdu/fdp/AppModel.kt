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
import az.odlaryurdu.fdp.word.WordFile
import az.odlaryurdu.fdp.word.WordModel
import az.odlaryurdu.fdp.word.WordToPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

enum class Screen { HOME, READER, WORD, SETTINGS, SCAN, ABOUT }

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
    /** The document in the Word editor. The one it was made from stays open behind it. */
    var word by mutableStateOf<WordModel?>(null)
        private set
    var opening by mutableStateOf(false)
        private set
    /** Unsaved work found from a run that the system ended. */
    var recovered by mutableStateOf<Recovered?>(null)
        private set

    val updates = Updates(app, viewModelScope, settings, messages) { storeUnsaved() }

    /** @property uri null for a document that has never been saved */
    class Recovered(val uri: Uri?, val title: String, val file: File)

    private val recoveryFile = File(app.filesDir, "recovery/document.pdf").apply { parentFile!!.mkdirs() }
    private val recoveryWord = File(app.filesDir, "recovery/document.docx")
    private val recoveryInfo = File(app.filesDir, "recovery/info.json")

    init {
        // Development builds are signed differently and could not be replaced anyway.
        if (settings.checkUpdates && !BuildConfig.DEBUG) updates.check(asked = false)
        viewModelScope.launch {
            recovered = withContext(Dispatchers.IO) {
                files.cleanUp()
                val file = listOf(recoveryWord, recoveryFile).firstOrNull { it.exists() } ?: return@withContext null
                runCatching { JSONObject(recoveryInfo.readText()).let { Recovered(it.optString("uri").ifEmpty { null }?.toUri(), it.getString("title"), file) } }.getOrNull()
            }
        }
    }

    // ---- Documents ----------------------------------------------------------------------------

    /** Waits for the user to decide about unsaved changes in the current document. */
    var openNext by mutableStateOf<Uri?>(null)

    fun open(source: Uri) {
        if (opening) return
        if (reader?.isDirty == true || word?.isDirty == true) {
            openNext = source
            return
        }
        opening = true
        viewModelScope.launch {
            try {
                val opened = withContext(Dispatchers.IO) { files.open(source) }
                closeWord(reopen = false)
                val work = opened.workFile
                when {
                    withContext(Dispatchers.IO) { WordFile.isWord(work) } -> {
                        val pdf = files.newWorkFile("x.pdf")
                        withContext(Dispatchers.IO) { WordFile.check(work) }
                        WordToPdf.convert(getApplication(), work, pdf)
                        show(opened.uri, opened.title, pdf, unsaved = false, word = work)
                    }
                    // Only the editor can ask for the password of a Word document.
                    withContext(Dispatchers.IO) { WordFile.isEncrypted(work, opened.title) } -> {
                        closeReader()
                        library.update(opened.uri.toString(), opened.title) { it.copy(openedAt = System.currentTimeMillis()) }
                        editWord(opened.uri, opened.title, work, unsaved = false, protected = true)
                    }
                    else -> show(opened.uri, opened.title, work, unsaved = false)
                }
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

    private fun show(uri: Uri, title: String, work: File, unsaved: Boolean, word: File? = null) {
        closeReader()
        reader = ReaderModel(uri, title, work, word, unsaved, viewModelScope, settings, library, files, fonts, messages, ::forgetRecovery)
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

    // ---- Word documents -----------------------------------------------------------------------

    /** Edits the Word document in the reader. What comes out replaces it only when the user saves. */
    fun editWord() {
        val doc = reader ?: return
        val source = doc.word ?: return
        viewModelScope.launch {
            val copy = files.newWorkFile(doc.title)
            withContext(Dispatchers.IO) { source.copyTo(copy, overwrite = true) }
            editWord(doc.uri, doc.title, copy, unsaved = false)
        }
    }

    /** Edits a Word copy of the PDF in the reader. The PDF itself is never changed. */
    fun editAsWord() {
        val doc = reader ?: return
        doc.toWord { file -> editWord(null, doc.title.substringBeforeLast('.') + ".docx", file, unsaved = true) }
    }

    private fun editWord(uri: Uri?, title: String, work: File, unsaved: Boolean, protected: Boolean = false) {
        speech.stop()
        word?.close()
        word = WordModel(getApplication(), uri, title, work, unsaved, protected, viewModelScope, files, settings.author, messages, ::forgetRecovery)
        screen = Screen.WORD
        val w = word
        viewModelScope.launch {
            while (true) {
                delay(KEEP_EVERY)
                if (w == null || w !== word) break
                if (w.hasNews && w.busy == null) withContext(NonCancellable) { storeUnsaved() }
            }
        }
    }

    /** Back to reading: the saved Word document if there is one, else what was open before. */
    fun closeWord() = closeWord(reopen = true)

    fun closeWord(reopen: Boolean) {
        val old = word ?: return
        val saved = old.savedAs
        old.close()
        word = null
        forgetRecovery()
        screen = if (reader != null) Screen.READER else Screen.HOME
        // Unsaved marks in the document behind would be lost; it then stays open instead.
        if (reopen && saved != null && reader?.isDirty != true) open(saved)
    }

    fun createWord(title: String) {
        if (opening) return
        viewModelScope.launch {
            val work = files.newWorkFile(title)
            withContext(Dispatchers.IO) { WordFile.createBlank(work) }
            editWord(null, title, work, unsaved = false)
        }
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
        viewModelScope.launch(NonCancellable) { storeUnsaved() }
    }

    private suspend fun storeUnsaved() {
        reader?.remember()
        val w = word
        if (w != null && w.isDirty) {
            if (!w.snapshot(recoveryWord)) return
            if (w !== word || !w.isDirty) forgetRecovery() else describeRecovery(w.uri, w.title)
            return
        }
        val doc = reader ?: return
        if (!doc.isDirty || !doc.snapshot(recoveryFile)) return
        // Meanwhile the user may have come back and saved or discarded the changes.
        if (doc !== reader || !doc.isDirty) forgetRecovery()
        // Marks on a Word document are kept in a PDF, which must never be written over it.
        else if (doc.word != null) describeRecovery(null, doc.title.substringBeforeLast('.') + ".pdf")
        else describeRecovery(doc.uri, doc.title)
    }

    private fun describeRecovery(uri: Uri?, title: String) = recoveryInfo.writeText(JSONObject().put("uri", uri?.toString().orEmpty()).put("title", title).toString())

    fun restoreRecovered() {
        val r = recovered ?: return
        recovered = null
        viewModelScope.launch {
            val work = files.newWorkFile(r.title)
            withContext(Dispatchers.IO) { r.file.copyTo(work, overwrite = true) }
            if (r.file == recoveryWord) {
                closeReader()
                editWord(r.uri, r.title, work, unsaved = true)
            } else {
                // Without a place of its own it gets one in the app.
                val uri = r.uri ?: withContext(Dispatchers.IO) { files.newOwnFile(r.title).also { work.copyTo(it) } }.toUri()
                show(uri, r.title, work, unsaved = r.uri != null)
            }
        }
    }

    fun discardRecovered() {
        recovered = null
        forgetRecovery()
    }

    private fun forgetRecovery() {
        recoveryFile.delete()
        recoveryWord.delete()
        recoveryInfo.delete()
    }

    override fun onCleared() {
        word?.close()
        reader?.close()
        speech.shutdown()
        updates.close()
    }

    private companion object {
        /** Unsaved work in the Word editor is kept safe this often. */
        const val KEEP_EVERY = 45_000L
    }
}

