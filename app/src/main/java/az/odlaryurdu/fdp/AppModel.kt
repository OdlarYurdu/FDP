package az.odlaryurdu.fdp

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import az.odlaryurdu.fdp.data.Bookmark
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.data.Library
import az.odlaryurdu.fdp.data.LibraryEntry
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.data.Recovery
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.data.Updates
import az.odlaryurdu.fdp.table.TableModel
import az.odlaryurdu.fdp.table.XlsxBook
import az.odlaryurdu.fdp.table.old.OldBook
import az.odlaryurdu.fdp.text.TextPages
import az.odlaryurdu.fdp.ui.GridFonts
import az.odlaryurdu.fdp.web.TextToPdf
import kotlinx.coroutines.CancellationException
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.engine.word.old.OldWord
import az.odlaryurdu.fdp.engine.word.old.OldSlides
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.Ocr
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.Speech
import az.odlaryurdu.fdp.ui.forgetPictures
import az.odlaryurdu.fdp.ui.forgetThumbnails
import az.odlaryurdu.fdp.word.OpenEditor
import az.odlaryurdu.fdp.word.OLD_SLIDES
import az.odlaryurdu.fdp.word.Preview
import az.odlaryurdu.fdp.word.SLIDES_TYPES
import az.odlaryurdu.fdp.word.SlidesModel
import az.odlaryurdu.fdp.word.WordFile
import az.odlaryurdu.fdp.word.WordModel
import az.odlaryurdu.fdp.word.WordToPdf
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

enum class Screen { HOME, READER, WORD, SLIDES, SETTINGS, SCAN, PICTURES, ABOUT }

/** Holds the app together across screens and configuration changes. */
class AppModel(app: Application) : AndroidViewModel(app) {
    val messages = Channel<Message>(Channel.UNLIMITED)
    /** What is told at the lower edge, one after the other. What waits there already is not told twice. */
    val told = mutableStateListOf<Message>()
    /** For all work of the app. What goes wrong unexpectedly, as with a full storage, is told and does not end the app. */
    val scope = CoroutineScope(viewModelScope.coroutineContext + CoroutineExceptionHandler { _, e -> messages.trySend(Message.of(e)) })
    val settings = Settings(app)
    private val recovery = Recovery(File(app.filesDir, "recovery"))
    val files = DocumentFiles(app, recovery)
    /** Writes one after the other, so that the latest state is what stays. */
    private val writer = Dispatchers.IO.limitedParallelism(1)
    val library = Library(File(app.filesDir, "library.json")) { work -> scope.launch(writer + NonCancellable) { work() } }
    val ocr = Ocr(app)
    val speech = Speech(app, scope)
    internal val fonts = BundledFonts(app)
    private val gridFonts = GridFonts(app)
    internal val converter = Converter(app, files, fonts)

    var screen by mutableStateOf(Screen.HOME)
    /** All open documents, in the order of their names above the page. */
    val readers = mutableStateListOf<ReaderModel>()
    /** The one of them that is on the screen. */
    var reader by mutableStateOf<ReaderModel?>(null)
        private set
    /** @property slot where its unsaved work is kept safe */
    internal class Place(val slot: Recovery.Slot) {
        var shownAt = 0L
        /** The editor has written the file anew since it was read. */
        var isOutdated = false
    }
    internal val places = HashMap<ReaderModel, Place>()
    /** The document in the Word editor. The one it was made from stays open behind it. */
    var word by mutableStateOf<WordModel?>(null)
        private set
    /** The presentation whose text is being changed, in the same way. */
    var slides by mutableStateOf<SlidesModel?>(null)
        private set
    internal val editor: OpenEditor? get() = word ?: slides
    var opening by mutableStateOf(false)
        internal set
    /** The document that is being opened, while its pages are still being made. */
    var preview by mutableStateOf<Preview?>(null)
        private set
    /** Whether the first screen shows what it is there for: the list, or a page of the document that FDP was started with. */
    val isSeen get() = preview?.isSeen == true || !opening && (screen != Screen.READER || reader?.let { it.phase != ReaderModel.Phase.Loading && (it.phase != ReaderModel.Phase.Ready || it.renderer.base.isNotEmpty()) && it.table?.page != TableModel.Page.Loading } == true)
    /** Unsaved work, for when the system ends the app. */
    val safe = Safekeeping(this, recovery)
    /** Everything that makes new documents. */
    val maker = DocumentMaker(this, writer)
    val updates = Updates(app, scope, settings, messages) { safe.storeUnsaved() }

    init {
        scope.launch { for (m in messages) if (m !in told) told += m }
        if (library.isDamaged) scope.launch { library.find(withContext(Dispatchers.IO) { files.own().map { LibraryEntry(it.toUri().toString(), it.name, it.lastModified()) } }) }
    }

    /** Loads the engine for pages, once. */
    private val engine by lazy { scope.launch(Engine.dispatcher) { PdfSession.warmUp() } }

    private var isSettled = false

    /** Does what can wait until there is something on the screen, so that nothing keeps that waiting. */
    fun settle() {
        if (isSettled) return
        isSettled = true
        engine
        // Development builds are signed differently and could not be replaced anyway.
        if (settings.checkUpdates && !BuildConfig.DEBUG) updates.check(asked = false)
        scope.launch(Dispatchers.IO) { files.cleanUp() }
    }

    // ---- Documents ----------------------------------------------------------------------------

    /** Waits for the user to decide about unsaved changes in the editor. */
    var openNext by mutableStateOf<Uri?>(null)

    /** Names that came along with documents, see [open]. */
    private val hints = HashMap<Uri, String>()

    /** Came from another app while a document was being opened. */
    private var next: Uri? = null

    /** Opens a document when the work on the one that is open is done. */
    private var waiting: Job? = null

    /** Closing the document now would end work on it that takes long, like the recognition of its text. */
    internal fun isBusy() = readers.any { it.busy != null } || editor?.busy != null

    private fun readerOf(uri: Uri) = readers.firstOrNull { it.uri == uri }

    /** @param hint what the app that sends the document calls it, for when the document itself has no name */
    fun open(source: Uri, hint: String? = null) {
        if (hint != null) hints[source] = hint
        if (opening) {
            next = source
            return
        }
        waiting?.cancel()
        if (isBusy()) {
            waiting = scope.launch {
                val idle = snapshotFlow { isBusy() }
                if (withTimeoutOrNull(500) { idle.first { !it } } == null) {
                    messages.trySend(Message(R.string.msg_opens_later))
                    idle.first { !it }
                }
                waiting = null
                open(source)
            }
            return
        }
        if (editor?.isDirty == true) {
            openNext = source
            return
        }
        // Reading it anew would end the changes in it.
        readerOf(source)?.takeIf { it.isDirty }?.let {
            closeEditor(reopen = false)
            return switchTo(it)
        }
        if (readerOf(source) == null && readers.size >= MOST_OPEN && leastUsed() == null) {
            messages.trySend(Message(R.string.msg_too_many_open, MOST_OPEN))
            return
        }
        opening = true
        // While the file is still being fetched.
        engine
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var made: Uri? = null
            try {
                val opened = named(withContext(Dispatchers.IO) { files.open(source, hints.remove(source)) })
                if (opened.isNew || isStray(opened.uri)) made = opened.uri
                val work = opened.workFile
                if (later(opened)) return@launch
                val isWord = withContext(Dispatchers.IO) { WordFile.isWord(work) }
                val isOldSlides = !isWord && withContext(Dispatchers.IO) { OldSlides.isOldSlides(work) }
                val isSlides = isOldSlides || !isWord && withContext(Dispatchers.IO) { WordFile.isSlides(work) }
                val isOldWord = !isWord && !isSlides && withContext(Dispatchers.IO) { OldWord.isOldWord(work) }
                val isOffice = isWord || isSlides || isOldWord
                val book = if (isOffice) null else withContext(Dispatchers.IO) { converter.bookOf(work, opened.title) }
                val text = if (isOffice || book != null) null else withContext(Dispatchers.IO) { TextPages.kindOf(work, opened.title) }
                when {
                    isOffice -> showOffice(opened, isSlides, isOld = isOldWord || isOldSlides)
                    book != null -> if (!later(opened)) {
                        val source = ReaderModel.TableSource(book, gridFonts, getApplication<Application>().resources.displayMetrics.density) { pdf -> converter.print(book, opened.uri, work, pdf) }
                        show(opened.uri, opened.title, files.newWorkFile("x.pdf"), unsaved = false, word = work, table = source)
                    }
                    text != null -> showText(opened, text)
                    // Only the editor can ask for the password of a Word document.
                    withContext(Dispatchers.IO) { WordFile.isEncrypted(work, opened.title) } -> {
                        if (later(opened)) return@launch
                        library.update(opened.uri.toString(), opened.title) { it.copy(openedAt = System.currentTimeMillis()) }
                        editWord(opened.uri, opened.title, work, unsaved = false, protected = true)
                    }
                    withContext(Dispatchers.IO) { WordFile.isCompound(work) } -> {
                        val kind = opened.title.substringAfterLast('.').lowercase()
                        // It says itself what is wrong with it.
                        if (kind in OldBook.TYPES) withContext(Dispatchers.IO) { converter.oldBook(work) }
                        throw IOException(getApplication<Application>().getString(if (kind in SLIDES_TYPES) R.string.slides_protected else if (kind in XlsxBook.TYPES) R.string.table_protected else R.string.office_old))
                    }
                    else -> if (!later(opened)) show(opened.uri, opened.title, work, unsaved = false)
                }
            } catch (e: CancellationException) {
                made?.takeIf(::isStray)?.let(files::forget)
                throw e
            } catch (e: Throwable) {
                notOpened(e, source, made)
            } finally {
                preview?.close()
                preview = null
                opening = false
                next?.let { next = null; if (it != source) open(it) }
            }
        }
        opener = job
        job.start()
    }

    private var opener: Job? = null

    /**
     * Getting and converting the file can take long, and meanwhile one can go on writing in the open one.
     * @return whether [opened] cannot be shown now; its file is gone then
     */
    private suspend fun later(opened: DocumentFiles.Opened): Boolean {
        snapshotFlow { isBusy() }.first { !it }
        if (editor?.isDirty != true) {
            closeEditor(reopen = false)
            val changed = readerOf(opened.uri)?.takeIf { it.isDirty } ?: return false
            opened.workFile.delete()
            switchTo(changed)
            return true
        }
        opened.workFile.delete()
        openNext = opened.uri
        return true
    }

    /** Makes the pages of a document of Word or a presentation, or takes those of the last time, and shows them. */
    private suspend fun showOffice(opened: DocumentFiles.Opened, isSlides: Boolean, isOld: Boolean) {
        val work = opened.workFile
        val pdf = files.newWorkFile("x.pdf")
        val known = withContext(Dispatchers.IO) { files.laidOut(opened.uri, work) }
        val office = if (isOld) converter.fromOld(work, isSlides) else work
        try {
            withContext(Dispatchers.IO) { WordFile.check(office); if (!isSlides) WordFile.useUsualNames(office) }
            if (!withContext(Dispatchers.IO) { files.takeLaidOut(known, pdf) }) {
                // Where one has read before comes with the finished pages.
                if (editor == null && library[opened.uri.toString()]?.let { it.page > 0 || it.fraction > 0 } != true) preview = Preview(opened.title, settings.colorMode.isDark) { opener?.cancel() }
                val whole = if (isSlides) WordToPdf.convertSlides(getApplication(), office, pdf, preview) else { WordToPdf.convert(getApplication(), office, pdf, preview = preview); true }
                // Next time a slide that is missing now may be drawn.
                if (whole) withContext(Dispatchers.IO) { files.keepLaidOut(pdf, known) }
            }
        } catch (e: Throwable) {
            office.delete()
            pdf.delete()
            throw e
        }
        if (later(opened)) { office.delete(); pdf.delete() } else {
            preview?.place()?.let { (page, part) -> library.update(opened.uri.toString(), opened.title) { it.copy(page = page, fraction = part) } }
            show(opened.uri, opened.title, pdf, unsaved = false, word = office, isSlides = isSlides)
            reader?.let { new ->
                withTimeoutOrNull(3000) { snapshotFlow { new.phase }.first { it != ReaderModel.Phase.Loading } }
                // Until its first page is drawn as well.
                if (preview?.isSeen == true) withTimeoutOrNull(1500) { snapshotFlow { new.phase != ReaderModel.Phase.Ready || new.renderer.base.isNotEmpty() }.first { it } }
            }
        }
    }

    /** Makes the pages of a text of the given [kind], or takes those of the last time, and shows them. */
    private suspend fun showText(opened: DocumentFiles.Opened, kind: String) {
        val work = opened.workFile
        val pdf = files.newWorkFile("x.pdf")
        try {
            val known = withContext(Dispatchers.IO) { files.laidOut(opened.uri, work) }
            if (!withContext(Dispatchers.IO) { files.takeLaidOut(known, pdf) }) {
                TextToPdf.convert(getApplication(), work, kind, pdf)
                withContext(Dispatchers.IO) { files.keepLaidOut(pdf, known) }
            }
        } catch (e: Throwable) {
            work.delete()
            pdf.delete()
            throw e
        }
        if (later(opened)) pdf.delete() else show(opened.uri, opened.title, pdf, unsaved = false, word = work)
    }

    /** Says why [source] is not on the screen, and takes away what would only be in the way. */
    private fun notOpened(e: Throwable, source: Uri, made: Uri?) {
        // A document that is too large for the memory is one that cannot be opened.
        if (e !is Exception && e !is OutOfMemoryError) throw e
        messages.trySend(Message.of(e, R.string.msg_cannot_open))
        // Access was withdrawn or the copy in the app is gone: such an entry is only in the way. Any other document
        // may be on a card or in a cloud that cannot be reached at the moment.
        val gone = if (source.scheme == "file") !source.toFile().exists() else e.cause is SecurityException
        val entry = library[source.toString()]
        // What the user has pinned or marked stays until the user removes it.
        if (gone && entry != null && !entry.pinned && entry.bookmarks.isEmpty()) {
            library.remove(entry.uri)
            files.forget(source)
        }
        // A copy of what cannot be opened is nowhere to be seen, so nobody could delete it.
        made?.takeIf(::isStray)?.let(files::forget)
    }

    /**
     * WhatsApp hides what the sender called a document and gives it a number. Its own title is a better name for the copy
     * in the app then; without one the number stays.
     */
    private suspend fun named(opened: DocumentFiles.Opened): DocumentFiles.Opened {
        if (!files.isOwn(opened.uri) || readerOf(opened.uri) != null || editor?.uri == opened.uri || library[opened.uri.toString()]?.named == true) return opened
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
        if (opening || readerOf(uri) != null || editor?.uri == uri) return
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

    /** Shows one more document. If it is open already, this takes the place of what was read before. */
    internal fun show(uri: Uri, title: String, work: File, unsaved: Boolean, word: File? = null, isSlides: Boolean = false, bookmarks: List<Bookmark>? = null, table: ReaderModel.TableSource? = null) {
        val old = readerOf(uri)
        val at = if (old != null) readers.indexOf(old).also { end(old, replaced = true) } else {
            while (readers.size >= MOST_OPEN) {
                val one = leastUsed() ?: break
                messages.trySend(Message(R.string.msg_closed_for_room, one.title, MOST_OPEN))
                end(one)
            }
            readers.size
        }
        val place = Place(recovery.place(places.values.map { it.slot }))
        val new = ReaderModel(uri, title, work, word, isSlides, unsaved, bookmarks, scope, settings, library, files, fonts, messages, table) { place.slot.forget(); overwritten(place) }
        readers.add(at, new)
        places[new] = place
        bringUp(new)
        new.begin()
        safe.watch(new)
        // Documents that exist only in the app leave the list only when the user deletes them.
        library.trim { files.isOwn(it.uri.toUri()) || readerOf(it.uri.toUri()) != null }.forEach { files.forget(it.uri.toUri()) }
    }

    /** The open document that has been out of sight longest and can be closed without asking anybody. */
    private fun leastUsed() = readers.filter { it !== reader && !it.isDirty && it.busy == null }.minByOrNull { places.getValue(it).shownAt }

    private fun bringUp(doc: ReaderModel) {
        speech.stop()
        reader?.takeIf { it !== doc }?.rest()
        reader = doc
        places.getValue(doc).shownAt = SystemClock.elapsedRealtime()
        screen = Screen.READER
        doc.wake()
    }

    /** Goes to another open document. */
    fun switchTo(doc: ReaderModel) {
        if (doc in readers && !(doc === reader && screen == Screen.READER) && !isBusy()) goTo(doc)
    }

    private fun goTo(doc: ReaderModel) {
        bringUp(doc)
        if (places.getValue(doc).isOutdated && !doc.isDirty) open(doc.uri)
    }

    /** Closes the document on the screen. The one beside it comes in its place. */
    fun closeReader() {
        val old = reader ?: return
        val at = readers.indexOf(old)
        speech.stop()
        end(old)
        val next = readers.getOrNull(at) ?: readers.lastOrNull()
        if (next != null && screen == Screen.READER) goTo(next) else {
            reader = next
            if (screen == Screen.READER) screen = Screen.HOME
        }
    }

    /** Closes [doc], which may have left the screen while it was being saved. */
    fun close(doc: ReaderModel) = if (doc === reader) closeReader() else if (doc in readers) end(doc) else Unit

    /** The document of [by] has been saved. Where it went, another open document may have been. */
    private fun overwritten(by: Place) {
        val doc = readers.firstOrNull { places[it] === by } ?: return
        readers.filter { it !== doc && it.uri == doc.uri && !it.isDirty }.forEach { end(it) }
    }

    /** @param replaced whether the same document is opened anew in its place */
    internal fun end(old: ReaderModel, replaced: Boolean = false) {
        old.close()
        readers -= old
        if (reader === old) reader = null
        val slot = places.remove(old)?.slot ?: return
        // Restored work that could not be opened, like without its password, is offered again.
        if (old.isDirty && old.phase != ReaderModel.Phase.Ready) slot.release()?.let(safe::offer) else slot.forget()
        if (!replaced && !old.isDirty && old.phase != ReaderModel.Phase.Ready && isStray(old.uri)) files.forget(old.uri)
    }

    // ---- Word documents -----------------------------------------------------------------------

    /**
     * Edits the Word document in the reader. What comes out replaces it only when the user saves.
     * @param first what has to be done before, like saving marks as a PDF, after which the reader shows that PDF
     */
    fun editWord(first: (then: () -> Unit) -> Unit = { it() }) {
        val doc = reader ?: return
        val source = doc.word?.takeUnless { doc.isSlides || doc.isText } ?: return
        if (isComing(doc)) return
        // A document of the old Word was only read: what is written goes to a new one.
        val isOld = Names.extension(doc.title) == "doc"
        val uri = doc.uri.takeUnless { isOld }
        val title = if (isOld) doc.title.substringBeforeLast('.') + ".docx" else doc.title
        scope.launch {
            val copy = copyOf(doc, source, title)
            first { editWord(uri, title, copy, unsaved = false) }
        }
    }

    /** The editor has written the file of [doc], and what it says now is on its way to the screen. */
    private fun isComing(doc: ReaderModel) = opening && places[doc]?.isOutdated == true

    /** The document of [doc] for an editor. What was read of it before the last changes would undo these. */
    private suspend fun copyOf(doc: ReaderModel, source: File, title: String): File {
        val copy = files.newWorkFile(title)
        withContext(Dispatchers.IO) { if (places[doc]?.isOutdated == true) files.copy(doc.uri, copy) else source.copyTo(copy, overwrite = true) }
        return copy
    }

    /** Edits a Word copy of the PDF in the reader. The PDF itself is never changed. */
    fun editAsWord() {
        val doc = reader ?: return
        doc.copies.toWord { file -> editWord(null, doc.title.substringBeforeLast('.') + ".docx", file, unsaved = true, fromPdf = true) }
    }

    internal fun editWord(uri: Uri?, title: String, work: File, unsaved: Boolean, protected: Boolean = false, fromPdf: Boolean = false) {
        speech.stop()
        editor?.close()
        slides = null
        word = WordModel(getApplication(), uri, title, work, unsaved, protected, fromPdf, scope, files, settings.author, messages, recovery.word::forget)
        screen = Screen.WORD
        safe.watchEditor()
    }

    /** Changes the text of the presentation in the reader. The file is written only when the user saves. */
    fun editSlides(first: (then: () -> Unit) -> Unit = { it() }) {
        val doc = reader ?: return
        val source = doc.word?.takeIf { doc.isSlides } ?: return
        if (isComing(doc)) return
        // Like one of the old Word, a presentation of the old PowerPoint is never written over.
        val isOld = Names.extension(doc.title) in OLD_SLIDES
        val uri = doc.uri.takeUnless { isOld }
        val title = if (isOld) doc.title.substringBeforeLast('.') + ".pptx" else doc.title
        val at = doc.currentPage
        scope.launch {
            val copy = copyOf(doc, source, title)
            first { editSlides(uri, title, copy, unsaved = false, at) }
        }
    }

    internal fun editSlides(uri: Uri?, title: String, work: File, unsaved: Boolean, at: Int = 0) {
        speech.stop()
        editor?.close()
        word = null
        slides = SlidesModel(getApplication(), uri, title, work, unsaved, at, scope, files, messages, recovery.slides::forget)
        screen = Screen.SLIDES
        safe.watchEditor()
    }

    /** Back to reading: the saved document of the editor if there is one, else what was open before. */
    fun closeEditor() = closeEditor(reopen = true)

    fun closeEditor(reopen: Boolean) {
        val old = editor ?: return
        val saved = old.savedAs
        old.close()
        word = null
        slides = null
        recovery.word.forget()
        recovery.slides.forget()
        screen = if (reader != null) Screen.READER else Screen.HOME
        if (saved == null) return
        readerOf(saved)?.let { places.getValue(it).isOutdated = true }
        // Marks that are not saved keep the document open that they are in.
        if (reopen) open(saved)
    }

    fun remove(entry: LibraryEntry) = remove(listOf(entry))

    fun remove(gone: List<LibraryEntry>) {
        library.remove(gone.mapTo(HashSet()) { it.uri })
        scope.launch(Dispatchers.IO) { gone.forEach { files.forget(it.uri.toUri()) } }
    }

    fun togglePin(entry: LibraryEntry) = library.update(entry.uri, entry.title) { it.copy(pinned = !it.pinned) }

    private var isNew = true

    /**
     * Call before anything is opened. After the system has ended the app, what was being made [comesBack].
     * @param scanning whether the scanner was on the screen: pictures may be on their way to it from the gallery
     */
    fun begin(comesBack: Boolean, scanning: Boolean = false) {
        // Turning the phone makes only the screen anew.
        if (!isNew) return
        isNew = false
        if (!comesBack) {
            // The permission to read the pictures of others ends with the app.
            val old = maker.pictures.items
            if (old.isNotEmpty()) scope.launch {
                val gone = withContext(Dispatchers.IO) { old.filterNot { files.canRead(it.uri) } }
                if (gone.isNotEmpty()) maker.pictures.remove(gone.mapTo(HashSet()) { it.id })
            }
        } else if (scanning || maker.scan.isInterrupted) screen = Screen.SCAN else if (maker.pictures.items.isNotEmpty() && reader == null && editor == null) screen = Screen.PICTURES
    }

    // ---- Memory and the end ---------------------------------------------------------------------

    /** Android needs memory. What FDP can make again goes, so that the app itself need not be ended. */
    fun spareMemory() {
        readers.forEach { it.renderer.spare() }
        forgetThumbnails()
        forgetPictures()
        scope.launch(Engine.dispatcher) { PdfSession.spareMemory() }
    }

    override fun onCleared() {
        editor?.close()
        readers.forEach(ReaderModel::close)
        speech.shutdown()
        updates.close()
        ocr.close()
    }

    companion object {
        /** So many documents can be open at the same time: enough to compare, and few enough for the memory of small phones. */
        const val MOST_OPEN = 5
    }
}

