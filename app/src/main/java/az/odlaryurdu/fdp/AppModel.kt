package az.odlaryurdu.fdp

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.data.Library
import az.odlaryurdu.fdp.data.LibraryEntry
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.data.Recovery
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.data.Updates
import az.odlaryurdu.fdp.engine.PageEditor
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.Ocr
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.ScanSession
import az.odlaryurdu.fdp.reader.Speech
import az.odlaryurdu.fdp.word.SLIDES_TYPES
import az.odlaryurdu.fdp.word.WordFile
import az.odlaryurdu.fdp.word.WordModel
import az.odlaryurdu.fdp.word.WordToPdf
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

enum class Screen { HOME, READER, WORD, SETTINGS, SCAN, ABOUT }

/** Holds the app together across screens and configuration changes. */
class AppModel(app: Application) : AndroidViewModel(app) {
    val messages = Channel<Message>(Channel.UNLIMITED)
    /** For all work of the app. What goes wrong unexpectedly, as with a full storage, is told and does not end the app. */
    val scope = CoroutineScope(viewModelScope.coroutineContext + CoroutineExceptionHandler { _, e -> messages.trySend(Message(R.string.msg_failed, e.message ?: e.javaClass.simpleName)) })
    val settings = Settings(app)
    val files = DocumentFiles(app)
    private val writer = Mutex()
    val library = Library(File(app.filesDir, "library.json")) { work ->
        scope.launch(Dispatchers.IO + NonCancellable) { writer.withLock { work() } }
    }
    val ocr = Ocr(app)
    val speech = Speech(app, scope)
    private val fonts = BundledFonts(app)

    var screen by mutableStateOf(Screen.HOME)
    var reader by mutableStateOf<ReaderModel?>(null)
        private set
    /** The document in the Word editor. The one it was made from stays open behind it. */
    var word by mutableStateOf<WordModel?>(null)
        private set
    var opening by mutableStateOf(false)
        private set
    private val recovery = Recovery(File(app.filesDir, "recovery"))
    private val found = mutableStateListOf<Recovery.Found>().apply { addAll(recovery.find()) }
    /** Unsaved work from a run that the system ended, as soon as there is a place to open it. */
    val recovered: Recovery.Found?
        get() = if (opening || word != null) null else found.firstOrNull { it.isWord || reader?.isDirty != true }

    val updates = Updates(app, scope, settings, messages) { storeUnsaved() }

    init {
        // Development builds are signed differently and could not be replaced anyway.
        if (settings.checkUpdates && !BuildConfig.DEBUG) updates.check(asked = false)
        scope.launch(Dispatchers.IO) { files.cleanUp() }
        // The first document need not wait for the engine then.
        scope.launch(Engine.dispatcher) { PdfSession.warmUp() }
    }

    // ---- Documents ----------------------------------------------------------------------------

    /** Waits for the user to decide about unsaved changes in the current document. */
    var openNext by mutableStateOf<Uri?>(null)

    /** Names that came along with documents, see [open]. */
    private val hints = HashMap<Uri, String>()

    /** @param hint what the app that sends the document calls it, for when the document itself has no name */
    fun open(source: Uri, hint: String? = null) {
        if (opening) return
        if (hint != null) hints[source] = hint
        if (hasUnsaved()) {
            openNext = source
            return
        }
        opening = true
        scope.launch {
            var made: Uri? = null
            try {
                val opened = named(withContext(Dispatchers.IO) { files.open(source, hints.remove(source)) })
                if (opened.isNew || isStray(opened.uri)) made = opened.uri
                // Getting the file can take long, and meanwhile one can go on writing in the open one.
                if (hasUnsaved()) {
                    opened.workFile.delete()
                    openNext = opened.uri
                    return@launch
                }
                closeWord(reopen = false)
                val work = opened.workFile
                val isWord = withContext(Dispatchers.IO) { WordFile.isWord(work) }
                val isSlides = !isWord && withContext(Dispatchers.IO) { WordFile.isSlides(work) }
                when {
                    isWord || isSlides -> {
                        val pdf = files.newWorkFile("x.pdf")
                        withContext(Dispatchers.IO) { WordFile.check(work); if (isWord) WordFile.useUsualNames(work) }
                        val known = withContext(Dispatchers.IO) { files.laidOut(opened.uri, work) }
                        if (!withContext(Dispatchers.IO) { files.takeLaidOut(known, pdf) }) {
                            if (isSlides) WordToPdf.convertSlides(getApplication(), work, pdf) else WordToPdf.convert(getApplication(), work, pdf)
                            withContext(Dispatchers.IO) { files.keepLaidOut(pdf, known) }
                        }
                        show(opened.uri, opened.title, pdf, unsaved = false, word = work, isSlides = isSlides)
                    }
                    // Only the editor can ask for the password of a Word document.
                    withContext(Dispatchers.IO) { WordFile.isEncrypted(work, opened.title) } -> {
                        closeReader()
                        library.update(opened.uri.toString(), opened.title) { it.copy(openedAt = System.currentTimeMillis()) }
                        editWord(opened.uri, opened.title, work, unsaved = false, protected = true)
                    }
                    withContext(Dispatchers.IO) { WordFile.isCompound(work) } -> {
                        val slides = opened.title.substringAfterLast('.').lowercase() in SLIDES_TYPES
                        throw IOException(getApplication<Application>().getString(if (slides) R.string.slides_protected else R.string.office_old))
                    }
                    else -> show(opened.uri, opened.title, work, unsaved = false)
                }
            } catch (e: Exception) {
                messages.trySend(Message(R.string.msg_cannot_open, e.message.orEmpty()))
                // The file is gone or access was withdrawn: such an entry is only in the way.
                val gone = e is FileNotFoundException || e.cause is SecurityException
                if (gone && library[source.toString()] != null) library.remove(source.toString())
                // A copy of what cannot be opened is nowhere to be seen, so nobody could delete it.
                made?.takeIf(::isStray)?.let(files::forget)
            } finally {
                opening = false
            }
        }
    }

    /**
     * WhatsApp hides what the sender called a document and gives it a number. Its own title is a better name for the copy
     * in the app then; without one the number stays.
     */
    private suspend fun named(opened: DocumentFiles.Opened): DocumentFiles.Opened {
        if (!files.isOwn(opened.uri) || reader?.uri == opened.uri || word?.uri == opened.uri || library[opened.uri.toString()]?.named == true) return opened
        val kind = Names.extension(opened.title)
        val title = when {
            !opened.nameless || opened.better != null -> null
            kind == "pdf" -> withContext(Engine.dispatcher) { runCatching { PdfSession.open(opened.workFile, null, fonts).use { it.info().title } }.getOrNull() }
            else -> withContext(Dispatchers.IO) { Names.officeTitle(opened.workFile) }
        }
        val name = opened.better?.takeIf { opened.nameless } ?: title?.let(Names::fromTitle)?.let { if (kind == null) it else "$it.$kind" } ?: opened.title
        val uri = withContext(Dispatchers.IO) { files.rename(opened.uri, name) } ?: return opened
        if (uri == opened.uri) return opened
        library.move(opened.uri.toString(), uri.toString(), uri.toFile().name)
        return DocumentFiles.Opened(uri, uri.toFile().name, opened.workFile, isNew = opened.isNew)
    }

    /** Gives a document that lives in the app another name. */
    fun rename(entry: LibraryEntry, name: String) {
        val uri = entry.uri.toUri()
        if (opening || reader?.uri == uri || word?.uri == uri) return
        scope.launch {
            val title = Names.tidy(name, null).let { if (Names.extension(it) == Names.extension(entry.title)) it else "$it.${entry.title.substringAfterLast('.')}" }
            val to = withContext(Dispatchers.IO) { files.rename(uri, title) }
            if (to == null) messages.trySend(Message(R.string.msg_failed, entry.title)) else library.move(entry.uri, to.toString(), to.toFile().name, byUser = true)
        }
    }

    /** Whether [uri] is a copy in the app that is not in the list, like of a document that could not be opened. */
    private fun isStray(uri: Uri) = files.isOwn(uri) && library[uri.toString()] == null

    /** The user goes on with the document that is open. */
    fun stay() {
        openNext?.takeIf(::isStray)?.let(files::forget)
        openNext = null
    }

    /** Restored work whose password has not been given yet is not lost when something else opens. */
    private fun hasUnsaved() = word?.isDirty == true || reader?.let { it.isDirty && it.phase == ReaderModel.Phase.Ready } == true

    private fun show(uri: Uri, title: String, work: File, unsaved: Boolean, word: File? = null, isSlides: Boolean = false) {
        closeReader()
        reader = ReaderModel(uri, title, work, word, isSlides, unsaved, scope, settings, library, files, fonts, messages, recovery.reader::forget)
        screen = Screen.READER
        // Documents that exist only in the app leave the list only when the user deletes them.
        library.trim { files.isOwn(it.uri.toUri()) }.forEach { files.forget(it.uri.toUri()) }
    }

    fun closeReader() {
        val old = reader ?: return
        speech.stop()
        old.close()
        reader = null
        // Restored work that could not be opened, like without its password, is offered again.
        if (old.isDirty && old.phase != ReaderModel.Phase.Ready) recovery.reader.release()?.let(found::add) else recovery.reader.forget()
        if (!old.isDirty && old.phase != ReaderModel.Phase.Ready && isStray(old.uri)) files.forget(old.uri)
        if (screen == Screen.READER) screen = Screen.HOME
    }

    // ---- Word documents -----------------------------------------------------------------------

    /**
     * Edits the Word document in the reader. What comes out replaces it only when the user saves.
     * @param first what has to be done before, like saving marks as a PDF, after which the reader shows that PDF
     */
    fun editWord(first: (then: () -> Unit) -> Unit = { it() }) {
        val doc = reader ?: return
        val source = doc.word?.takeUnless { doc.isSlides } ?: return
        val uri = doc.uri
        val title = doc.title
        scope.launch {
            val copy = files.newWorkFile(title)
            withContext(Dispatchers.IO) { source.copyTo(copy, overwrite = true) }
            first { editWord(uri, title, copy, unsaved = false) }
        }
    }

    /** Edits a Word copy of the PDF in the reader. The PDF itself is never changed. */
    fun editAsWord() {
        val doc = reader ?: return
        doc.toWord { file -> editWord(null, doc.title.substringBeforeLast('.') + ".docx", file, unsaved = true, fromPdf = true) }
    }

    private fun editWord(uri: Uri?, title: String, work: File, unsaved: Boolean, protected: Boolean = false, fromPdf: Boolean = false) {
        speech.stop()
        word?.close()
        word = WordModel(getApplication(), uri, title, work, unsaved, protected, fromPdf, scope, files, settings.author, messages, recovery.word::forget)
        screen = Screen.WORD
        val w = word
        scope.launch {
            while (true) {
                delay(1000)
                if (w == null || w !== word) break
                if (w.wantsKeeping()) withContext(NonCancellable) { storeWord() }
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
        recovery.word.forget()
        screen = if (reader != null) Screen.READER else Screen.HOME
        // Unsaved marks in the document behind would be lost; it then stays open instead.
        if (reopen && saved != null && reader?.isDirty != true) open(saved)
    }

    fun createWord(title: String) {
        if (opening) return
        scope.launch {
            val work = files.newWorkFile(title)
            withContext(Dispatchers.IO) { WordFile.createBlank(work) }
            editWord(null, title, work, unsaved = false)
        }
    }

    fun remove(entry: LibraryEntry) {
        library.remove(entry.uri)
        scope.launch(Dispatchers.IO) { files.forget(entry.uri.toUri()) }
    }

    fun togglePin(entry: LibraryEntry) = library.update(entry.uri, entry.title) { it.copy(pinned = !it.pinned) }

    /** Creates a document in the app's own folder and opens it. */
    private fun create(title: String, done: () -> Unit = {}, build: (File) -> Unit) {
        if (opening) return
        opening = true
        scope.launch {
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
        scope.launch(NonCancellable) { storeUnsaved() }
    }

    /** Returns false when unsaved work could not be kept. */
    private suspend fun storeUnsaved(): Boolean {
        reader?.remember()
        // Marks on a PDF can wait behind its Word copy, so both are kept.
        val word = storeWord()
        return storeReader() && word
    }

    /** The copies are written one after the other: two at once would write into the same file. */
    private val storing = Mutex()

    private suspend fun storeWord(): Boolean = storing.withLock {
        val w = word?.takeIf { it.isDirty } ?: return true
        store(recovery.word, { recovery.word.describe(w.uri?.toString().orEmpty(), w.title, w.protected) }, w::snapshot) { w === word && w.isDirty }
    }

    private suspend fun storeReader(): Boolean = storing.withLock {
        val doc = reader?.takeIf { it.isDirty } ?: return true
        // Restored work that waits for its password still has its copy.
        if (doc.phase != ReaderModel.Phase.Ready) return true
        // Marks on a Word document are kept in a PDF, which must never be written over it.
        val asPdf = doc.word != null
        store(
            recovery.reader,
            { if (asPdf) recovery.reader.describe("", doc.title.substringBeforeLast('.') + ".pdf") else recovery.reader.describe(doc.uri.toString(), doc.title) },
            doc::snapshot,
        ) { doc === reader && doc.isDirty }
    }

    private suspend fun store(slot: Recovery.Slot, describe: () -> Unit, copy: suspend (File) -> Boolean, wanted: () -> Boolean): Boolean {
        // Before, so that the system can never end the app between a copy and its name; and after, because the
        // document may have been saved in another place meanwhile.
        if (runCatching(describe).isFailure || !copy(slot.file)) return false
        // Meanwhile the user may have come back and saved or discarded the changes.
        if (wanted()) runCatching(describe) else slot.forget()
        return true
    }

    fun restoreRecovered() {
        val r = recovered ?: return
        found -= r
        scope.launch {
            try {
                val work = files.newWorkFile(r.title)
                withContext(Dispatchers.IO) { r.file.copyTo(work, overwrite = true) }
                val uri = r.uri.ifEmpty { null }?.toUri()
                if (r.isWord) {
                    editWord(uri, r.title, work, unsaved = true, protected = r.protected)
                    recovery.word.adopt(r)
                } else if (uri != null) {
                    show(uri, r.title, work, unsaved = true)
                    recovery.reader.adopt(r)
                } else {
                    // Without a place of its own it gets one in the app.
                    val own = withContext(Dispatchers.IO) { files.newOwnFile(r.title).also { work.copyTo(it) } }
                    show(own.toUri(), r.title, work, unsaved = false)
                    recovery.discard(r)
                }
            } catch (e: IOException) {
                // The copy stays where it is and is offered again at the next start.
                messages.trySend(Message(R.string.msg_failed, e.message.orEmpty()))
            }
        }
    }

    fun discardRecovered() {
        val r = recovered ?: return
        found -= r
        recovery.discard(r)
    }

    override fun onCleared() {
        word?.close()
        reader?.close()
        speech.shutdown()
        updates.close()
    }
}

