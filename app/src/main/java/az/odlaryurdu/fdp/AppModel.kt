package az.odlaryurdu.fdp

import android.app.ActivityManager
import android.app.Application
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import az.odlaryurdu.fdp.data.NoSpace
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.data.Recovery
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.data.Updates
import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.PageEditor
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.PasswordRequiredException
import az.odlaryurdu.fdp.word.WordPasswordException
import az.odlaryurdu.fdp.table.Book
import az.odlaryurdu.fdp.table.TextBook
import az.odlaryurdu.fdp.table.XlsxBook
import az.odlaryurdu.fdp.table.old.OldBook
import az.odlaryurdu.fdp.table.old.OldBookLocked
import az.odlaryurdu.fdp.table.old.OldBookTooOld
import az.odlaryurdu.fdp.text.TextPages
import az.odlaryurdu.fdp.ui.GridFonts
import az.odlaryurdu.fdp.web.BookToPdf
import az.odlaryurdu.fdp.web.TextToPdf
import kotlinx.coroutines.CancellationException
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.Picture
import az.odlaryurdu.fdp.engine.PictureLayout
import az.odlaryurdu.fdp.engine.PicturePdf
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.engine.word.old.OldWord
import az.odlaryurdu.fdp.engine.word.old.OldSlides
import az.odlaryurdu.fdp.engine.word.old.OldSlidesLocked
import az.odlaryurdu.fdp.engine.word.old.OldWordLocked
import az.odlaryurdu.fdp.engine.word.old.TooOldSlides
import az.odlaryurdu.fdp.engine.word.old.TooOldWord
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.Ocr
import az.odlaryurdu.fdp.reader.PickedPicture
import az.odlaryurdu.fdp.reader.PictureList
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.ScanSession
import az.odlaryurdu.fdp.reader.ScannedPage
import az.odlaryurdu.fdp.reader.Speech
import az.odlaryurdu.fdp.reader.workAhead
import az.odlaryurdu.fdp.scan.onPage
import az.odlaryurdu.fdp.ui.forgetPictures
import az.odlaryurdu.fdp.ui.forgetThumbnails
import az.odlaryurdu.fdp.word.OpenEditor
import az.odlaryurdu.fdp.word.OLD_SLIDES
import az.odlaryurdu.fdp.word.PageAhead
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

enum class Screen { HOME, READER, WORD, SLIDES, SETTINGS, SCAN, PICTURES, ABOUT }

/** A document that is being made of many pictures. */
class Making(val total: Int, val cancel: () -> Unit) {
    var done by mutableIntStateOf(0)
}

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
    private val fonts = BundledFonts(app)
    private val gridFonts = GridFonts(app)

    var screen by mutableStateOf(Screen.HOME)
    /** All open documents, in the order of their names above the page. */
    val readers = mutableStateListOf<ReaderModel>()
    /** The one of them that is on the screen. */
    var reader by mutableStateOf<ReaderModel?>(null)
        private set
    /** @property slot where its unsaved work is kept safe */
    private class Place(val slot: Recovery.Slot) {
        var shownAt = 0L
        /** The editor has written the file anew since it was read. */
        var isOutdated = false
    }
    private val places = HashMap<ReaderModel, Place>()
    /** The document in the Word editor. The one it was made from stays open behind it. */
    var word by mutableStateOf<WordModel?>(null)
        private set
    /** The presentation whose text is being changed, in the same way. */
    var slides by mutableStateOf<SlidesModel?>(null)
        private set
    private val editor: OpenEditor? get() = word ?: slides
    var opening by mutableStateOf(false)
        private set
    /** The document that is being opened, while its pages are still being made. */
    var preview by mutableStateOf<Preview?>(null)
        private set
    private val found = mutableStateListOf<Recovery.Found>().apply { addAll(recovery.find()) }
    /** What was found is being opened: the next one has to wait, or it would come between. */
    private var restoring by mutableStateOf(false)
    /** Unsaved work from a run that the system ended, as soon as there is a place to open it. */
    val recovered: Recovery.Found?
        get() = if (opening || restoring || editor != null) null else found.firstOrNull { f -> f.isOffice || readers.none { it.isDirty && it.uri.toString() == f.uri } }

    val updates = Updates(app, scope, settings, messages) { storeUnsaved() }

    init {
        scope.launch { for (m in messages) if (m !in told) told += m }
        // Development builds are signed differently and could not be replaced anyway.
        if (settings.checkUpdates && !BuildConfig.DEBUG) updates.check(asked = false)
        scope.launch {
            val own = withContext(Dispatchers.IO) {
                files.cleanUp()
                if (library.isDamaged) files.own().map { LibraryEntry(it.toUri().toString(), it.name, it.lastModified()) } else emptyList()
            }
            library.find(own)
        }
        // The first document need not wait for the engine then.
        scope.launch(Engine.dispatcher) { PdfSession.warmUp() }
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
    private fun isBusy() = readers.any { it.busy != null } || editor?.busy != null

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
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var made: Uri? = null
            try {
                // Meanwhile the file is copied.
                launch { withContext(Dispatchers.IO) { runCatching { officeKind(source, hint) }.getOrNull() }?.takeIf { it }?.let { PageAhead.prepare(getApplication(), it) } }
                val opened = named(withContext(Dispatchers.IO) { files.open(source, hints.remove(source)) })
                if (opened.isNew || isStray(opened.uri)) made = opened.uri
                val work = opened.workFile
                // Getting and converting the file can take long, and meanwhile one can go on writing in the open one.
                suspend fun later(): Boolean {
                    snapshotFlow { isBusy() }.first { !it }
                    if (editor?.isDirty != true) {
                        closeEditor(reopen = false)
                        val changed = readerOf(opened.uri)?.takeIf { it.isDirty } ?: return false
                        work.delete()
                        switchTo(changed)
                        return true
                    }
                    work.delete()
                    openNext = opened.uri
                    return true
                }
                if (later()) return@launch
                val isWord = withContext(Dispatchers.IO) { WordFile.isWord(work) }
                val isOldSlides = !isWord && withContext(Dispatchers.IO) { OldSlides.isOldSlides(work) }
                val isSlides = isOldSlides || !isWord && withContext(Dispatchers.IO) { WordFile.isSlides(work) }
                val isOldWord = !isWord && !isSlides && withContext(Dispatchers.IO) { OldWord.isOldWord(work) }
                val isOffice = isWord || isSlides || isOldWord
                val book = if (isOffice) null else withContext(Dispatchers.IO) { bookOf(work, opened.title) }
                val text = if (isOffice || book != null) null else withContext(Dispatchers.IO) { TextPages.kindOf(work, opened.title) }
                when {
                    isOffice -> {
                        val pdf = files.newWorkFile("x.pdf")
                        val known = withContext(Dispatchers.IO) { files.laidOut(opened.uri, work) }
                        val office = if (isOldWord || isOldSlides) fromOld(work, isOldSlides) else work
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
                        if (later()) { office.delete(); pdf.delete() } else {
                            preview?.place()?.let { (page, part) -> library.update(opened.uri.toString(), opened.title) { it.copy(page = page, fraction = part) } }
                            show(opened.uri, opened.title, pdf, unsaved = false, word = office, isSlides = isSlides)
                            reader?.let { new ->
                                withTimeoutOrNull(3000) { snapshotFlow { new.phase }.first { it != ReaderModel.Phase.Loading } }
                                // Until its first page is drawn as well.
                                if (preview?.page != null) delay(250)
                            }
                        }
                    }
                    book != null -> if (!later()) {
                        val source = ReaderModel.TableSource(book, gridFonts, getApplication<Application>().resources.displayMetrics.density) { pdf -> printBook(book, opened.uri, work, pdf) }
                        show(opened.uri, opened.title, files.newWorkFile("x.pdf"), unsaved = false, word = work, table = source)
                    }
                    text != null -> {
                        val pdf = files.newWorkFile("x.pdf")
                        try {
                            val known = withContext(Dispatchers.IO) { files.laidOut(opened.uri, work) }
                            if (!withContext(Dispatchers.IO) { files.takeLaidOut(known, pdf) }) {
                                TextToPdf.convert(getApplication(), work, text, pdf)
                                withContext(Dispatchers.IO) { files.keepLaidOut(pdf, known) }
                            }
                        } catch (e: Throwable) {
                            work.delete()
                            pdf.delete()
                            throw e
                        }
                        if (later()) pdf.delete() else show(opened.uri, opened.title, pdf, unsaved = false, word = work)
                    }
                    // Only the editor can ask for the password of a Word document.
                    withContext(Dispatchers.IO) { WordFile.isEncrypted(work, opened.title) } -> {
                        if (later()) return@launch
                        library.update(opened.uri.toString(), opened.title) { it.copy(openedAt = System.currentTimeMillis()) }
                        editWord(opened.uri, opened.title, work, unsaved = false, protected = true)
                    }
                    withContext(Dispatchers.IO) { WordFile.isCompound(work) } -> {
                        val kind = opened.title.substringAfterLast('.').lowercase()
                        // It says itself what is wrong with it.
                        if (kind in OldBook.TYPES) withContext(Dispatchers.IO) { oldBook(work) }
                        throw IOException(getApplication<Application>().getString(if (kind in SLIDES_TYPES) R.string.slides_protected else if (kind in XlsxBook.TYPES) R.string.table_protected else R.string.office_old))
                    }
                    else -> if (!later()) show(opened.uri, opened.title, work, unsaved = false)
                }
            } catch (e: CancellationException) {
                made?.takeIf(::isStray)?.let(files::forget)
                throw e
            } catch (e: Throwable) {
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
            } finally {
                preview?.close()
                preview = null
                opening = false
                if (!PageAhead.isWorth(getApplication())) PageAhead.forget()
                next?.let { next = null; if (it != source) open(it) }
            }
        }
        opener = job
        job.start()
    }

    private var opener: Job? = null

    /** Whether [source] seems to be a presentation, or a Word document, whose pages have yet to be made. Null for all else. Blocking. */
    private fun officeKind(source: Uri, hint: String?): Boolean? {
        if (files.hasLaidOut(source)) return null
        return isSlides(hint ?: library[source.toString()]?.title ?: files.displayName(source))
    }

    private fun isSlides(name: String): Boolean? = when (Names.extension(name)) {
        in SLIDES_TYPES, in OLD_SLIDES -> true
        "docx", "docm", "dotx", "dotm", "doc" -> false
        else -> null
    }

    /** Who reads Word documents or presentations opens the next one sooner. Called when the list of documents has nothing else to do. */
    fun prepareAhead() {
        if (opening || !PageAhead.isWorth(getApplication())) return
        library.entries.maxByOrNull { it.openedAt }?.let { isSlides(it.title) }?.takeIf { it }?.let { PageAhead.prepare(getApplication(), it) }
    }

    /** The document of Word or the presentation of PowerPoint 97 to 2003 in [work] as a DOCX or PPTX, which takes its place. */
    private suspend fun fromOld(work: File, isSlides: Boolean): File {
        val new = files.newWorkFile(if (isSlides) "x.pptx" else "x.docx")
        try {
            withContext(Dispatchers.IO) { if (isSlides) OldSlides.convert(work, new) else OldWord.convert(work, new) }
        } catch (e: IOException) {
            new.delete()
            val reason = when (e) {
                is OldWordLocked -> R.string.old_word_locked
                is OldSlidesLocked -> R.string.slides_protected
                is TooOldWord, is TooOldSlides -> R.string.office_old
                else -> throw e
            }
            throw IOException(getApplication<Application>().getString(reason), e)
        }
        work.delete()
        return new
    }

    /** The workbook of Excel 5 to 2003 in [work]. Blocking. */
    private fun oldBook(work: File): Book = try {
        OldBook(work)
    } catch (e: OldBookLocked) {
        throw IOException(getApplication<Application>().getString(R.string.table_protected), e)
    } catch (e: OldBookTooOld) {
        throw IOException(getApplication<Application>().getString(R.string.office_old), e)
    }

    /** The document as a table, or null when it is none. Blocking. */
    private fun bookOf(work: File, title: String): Book? {
        if (XlsxBook.isBook(work)) return XlsxBook(work)
        if (OldBook.isOldBook(work)) return oldBook(work)
        val kind = TextPages.kindOf(work, title)
        return if (kind == "csv" || kind == "tsv") TextBook(work, Names.withoutExtension(title), kind == "tsv") else null
    }

    /** Makes the pages that show [book], or takes those of the last time. */
    private suspend fun printBook(book: Book, uri: Uri, work: File, pdf: File) {
        val known = withContext(Dispatchers.IO) { files.laidOut(uri, work) }
        if (withContext(Dispatchers.IO) { files.takeLaidOut(known, pdf) }) return
        try {
            if (book is TextBook) TextToPdf.convert(getApplication(), work, if (book.isTabbed) "tsv" else "csv", pdf) else BookToPdf.convert(getApplication(), book, fonts, pdf)
        } catch (e: OutOfMemoryError) {
            throw IOException(getApplication<Application>().getString(R.string.too_heavy), e)
        }
        withContext(Dispatchers.IO) { files.keepLaidOut(pdf, known) }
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
    private fun show(uri: Uri, title: String, work: File, unsaved: Boolean, word: File? = null, isSlides: Boolean = false, bookmarks: List<Bookmark>? = null, table: ReaderModel.TableSource? = null) {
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
        scope.launch {
            while (true) {
                delay(5000)
                if (new !in readers) break
                if (new.wantsKeeping()) withContext(NonCancellable) { storeReader(new) }
            }
        }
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
    private fun end(old: ReaderModel, replaced: Boolean = false) {
        old.close()
        readers -= old
        if (reader === old) reader = null
        val slot = places.remove(old)?.slot ?: return
        // Restored work that could not be opened, like without its password, is offered again.
        if (old.isDirty && old.phase != ReaderModel.Phase.Ready) slot.release()?.let(found::add) else slot.forget()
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
        doc.toWord { file -> editWord(null, doc.title.substringBeforeLast('.') + ".docx", file, unsaved = true, fromPdf = true) }
    }

    private fun editWord(uri: Uri?, title: String, work: File, unsaved: Boolean, protected: Boolean = false, fromPdf: Boolean = false) {
        speech.stop()
        editor?.close()
        slides = null
        word = WordModel(getApplication(), uri, title, work, unsaved, protected, fromPdf, scope, files, settings.author, messages, recovery.word::forget)
        screen = Screen.WORD
        keepSafe()
    }

    private fun keepSafe() {
        val e = editor
        scope.launch {
            while (true) {
                delay(1000)
                if (e == null || e !== editor) break
                if (e.wantsKeeping()) withContext(NonCancellable) { storeEditor() }
            }
        }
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

    private fun editSlides(uri: Uri?, title: String, work: File, unsaved: Boolean, at: Int = 0) {
        speech.stop()
        editor?.close()
        word = null
        slides = SlidesModel(getApplication(), uri, title, work, unsaved, at, scope, files, messages, recovery.slides::forget)
        screen = Screen.SLIDES
        keepSafe()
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

    fun createWord(title: String) {
        if (opening) return
        scope.launch {
            val work = files.newWorkFile(title)
            withContext(Dispatchers.IO) { WordFile.createBlank(work) }
            editWord(null, title, work, unsaved = false)
        }
    }

    fun remove(entry: LibraryEntry) = remove(listOf(entry))

    fun remove(gone: List<LibraryEntry>) {
        library.remove(gone.mapTo(HashSet()) { it.uri })
        scope.launch(Dispatchers.IO) { gone.forEach { files.forget(it.uri.toUri()) } }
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
                // In the list from now on: closing it before it is on the screen must not take it for a leftover.
                library.update(file.toUri().toString(), file.name)
                show(file.toUri(), file.name, work, unsaved = false)
                done()
            } catch (e: Exception) {
                messages.trySend(Message.of(e))
            } finally {
                opening = false
            }
        }
    }

    fun createBlank(title: String) = create(title) { PageEditor.createBlank(it) }

    // ---- Pictures -----------------------------------------------------------------------------

    /** Not null while a document is being made of pictures. */
    var making by mutableStateOf<Making?>(null)
        private set

    /**
     * Creates a document with one of [items] on every page and opens it. One picture after the other goes into the file,
     * so there may be any number of them.
     * @param picture null when it cannot be read; the others are still wanted then
     * @param expected how many bytes it will have, as far as one can know
     * @param finish what is left to do with the file when all pages are there; it gets the item of every page
     */
    private fun <T> make(
        title: String, items: List<T>, layout: PictureLayout, atOnce: Int, turns: (T) -> Int, expected: Long, done: () -> Unit,
        finish: suspend (File, List<T>) -> Unit = { _, _ -> }, picture: suspend (T) -> Picture?,
    ) {
        if (opening || making != null || items.isEmpty()) return
        val job = Job(scope.coroutineContext[Job])
        val state = Making(items.size, job::cancel)
        making = state
        scope.launch(job) {
            var file: File? = null
            var work: File? = null
            var made = false
            try {
                // It is written twice: the document and the copy that is worked on.
                if (expected * 2 > files.freeSpace()) throw NoSpace()
                val own = withContext(Dispatchers.IO) { files.newOwnFile(title) }
                file = own
                val placed = ArrayList<T>()
                withContext(Dispatchers.IO) {
                    PicturePdf(own.outputStream(), layout).use { pdf ->
                        workAhead(items, atOnce, picture) { item, p ->
                            if (p != null) {
                                pdf.add(p, turns(item))
                                placed += item
                            }
                            state.done++
                        }
                        if (placed.isEmpty()) throw IOException(getApplication<Application>().getString(R.string.msg_bad_image))
                        pdf.finish()
                    }
                    finish(own, placed)
                    work = files.newWorkFile(own.name).also { own.copyTo(it) }
                }
                made = true
                // In the list from now on: closing it before it is on the screen must not take it for a leftover.
                library.update(own.toUri().toString(), own.name)
                // Something else may have been opened from another app meanwhile.
                if (opening || editor != null) work?.delete() else show(own.toUri(), own.name, checkNotNull(work), unsaved = false)
                done()
                if (placed.size < items.size) messages.trySend(Message(R.string.msg_pictures_left_out, items.size - placed.size))
            } catch (e: IOException) {
                val full = e is NoSpace || files.freeSpace() < 16L * 1024 * 1024
                messages.trySend(if (full) Message(R.string.msg_no_space) else Message.of(e))
            } finally {
                making = null
                // Half a document is of no use to anyone and could not be found either.
                if (!made) {
                    file?.delete()
                    work?.delete()
                }
                job.cancel()
            }
        }
    }


    /** Joins documents to a new one, in this order. Those of Word and slides become pages first. */
    fun merge(parts: List<LibraryEntry>, title: String) {
        if (opening || making != null || parts.isEmpty()) return
        val job = Job(scope.coroutineContext[Job])
        val state = Making(parts.size, job::cancel)
        making = state
        scope.launch(job) {
            val used = ArrayList<File>()
            var own: File? = null
            var whole: PdfSession? = null
            try {
                for (part in parts) {
                    try {
                        val file = pagesOf(part, used)
                        withContext(Engine.dispatcher) { whole?.let { it.pages.insertDocument(it.pageCount, file) } ?: run { whole = PdfSession.open(file, null, fonts) } }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        // Which of them is the useful part of what can be told.
                        if (e is PasswordRequiredException || e is WordPasswordException) messages.trySend(Message(R.string.msg_merge_locked, part.title))
                        else messages.trySend(Message(R.string.msg_merge_failed, part.title))
                        return@launch
                    }
                    state.done++
                }
                val file = withContext(Dispatchers.IO) { files.newOwnFile(title) }
                own = file
                withContext(Engine.dispatcher) { whole!!.saver.save(file, Encryption.Remove) }
                val work = files.newWorkFile(file.name)
                withContext(Dispatchers.IO) { file.copyTo(work) }
                library.update(file.toUri().toString(), file.name)
                own = null
                if (opening || editor != null) work.delete() else show(file.toUri(), file.name, work, unsaved = false)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                messages.trySend(Message.of(e))
            } finally {
                making = null
                withContext(NonCancellable + Engine.dispatcher) { whole?.close() }
                used.forEach(File::delete)
                own?.delete()
                job.cancel()
            }
        }
    }

    /** The document as a PDF in a file that goes to [used]. */
    private suspend fun pagesOf(entry: LibraryEntry, used: MutableList<File>): File {
        var file = files.newWorkFile(entry.title).also(used::add)
        withContext(Dispatchers.IO) { files.copy(entry.uri.toUri(), file) }
        val isOldSlides = withContext(Dispatchers.IO) { OldSlides.isOldSlides(file) }
        if (isOldSlides || withContext(Dispatchers.IO) { OldWord.isOldWord(file) }) file = fromOld(file, isOldSlides).also(used::add)
        withContext(Dispatchers.IO) { if (XlsxBook.isBook(file)) XlsxBook(file) else if (OldBook.isOldBook(file)) oldBook(file) else null }?.let { book ->
            return files.newWorkFile("x.pdf").also(used::add).also { BookToPdf.convert(getApplication(), book, fonts, it) }
        }
        withContext(Dispatchers.IO) { TextPages.kindOf(file, entry.title) }?.let { kind ->
            return files.newWorkFile("x.pdf").also(used::add).also { TextToPdf.convert(getApplication(), file, kind, it) }
        }
        val isWord = withContext(Dispatchers.IO) { WordFile.isWord(file) }
        if (!isWord && !withContext(Dispatchers.IO) { WordFile.isSlides(file) }) {
            if (withContext(Dispatchers.IO) { WordFile.isCompound(file) }) throw WordPasswordException()
            return file
        }
        val pdf = files.newWorkFile("x.pdf").also(used::add)
        withContext(Dispatchers.IO) { WordFile.check(file); if (isWord) WordFile.useUsualNames(file) }
        if (isWord) WordToPdf.convert(getApplication(), file, pdf) else WordToPdf.convertSlides(getApplication(), file, pdf)
        return pdf
    }

    val pictures = PictureList(File(app.filesDir, "pictures.json")) { work ->
        scope.launch(writer + NonCancellable) { work() }
    }

    /** Shows the list of pictures with [uris] added to it, when the work on what is open is done. */
    fun addPictures(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val busy = { making != null || opening || isBusy() }
        if (busy()) {
            messages.trySend(Message(R.string.msg_opens_later))
            scope.launch {
                snapshotFlow(busy).first { !it }
                addPictures(uris)
            }
            return
        }
        if (editor?.isDirty == true || readers.any { it.isDirty }) {
            messages.trySend(Message(R.string.msg_save_first))
            return
        }
        closeEditor(reopen = false)
        speech.stop()
        readers.toList().forEach { end(it) }
        val new = pictures.add(uris)
        screen = Screen.PICTURES
        scope.launch {
            // For hundreds of pictures this takes a while, so what is known already is shown.
            for (some in new.chunked(50)) pictures.learn(withContext(Dispatchers.IO) { some.associate { it.id to files.describe(it) } })
        }
    }

    /** How large the document will be, judged by a few of its pictures. Null when nothing is known. */
    suspend fun expectedSize(items: List<PickedPicture>, quality: Images.Quality): Long? = withContext(Dispatchers.Default) {
        val known = items.filter { it.size > 0 }
        if (known.isEmpty()) return@withContext null
        val step = maxOf(1, known.size / 6)
        var before = 0L
        var after = 0L
        for (p in known.filterIndexed { i, _ -> i % step == 0 }.take(6)) {
            ensureActive()
            // The same picture is looked at again and again while others are added.
            val size = seen.getOrPut(p.uri to quality) { runCatching { Images.forPage(files.readBytes(p.uri), quality).data.size.toLong() }.getOrDefault(0) }
            if (size == 0L) continue
            before += p.size
            after += size
        }
        if (before == 0L) null else (items.sumOf { p -> p.size.takeIf { it > 0 } ?: (known.sumOf { it.size } / known.size) } * (after.toDouble() / before)).toLong()
    }

    private val seen = ConcurrentHashMap<Pair<Uri, Images.Quality>, Long>()

    fun createFromPictures(title: String, expected: Long?) {
        val quality = settings.pictureQuality
        make(title, pictures.items, settings.pictureLayout, atOnce(), PickedPicture::turns, expected ?: 0, { pictures.change(emptyList()) }) { p ->
            val read = { q: Images.Quality -> runCatching { Images.forPage(files.readBytes(p.uri), q) } }
            // A giant picture is better smaller than not at all.
            read(quality).recoverCatching { if (it is OutOfMemoryError) read(Images.Quality.SMALL).getOrThrow() else throw it }.getOrNull()
        }
    }

    /** How many large pictures can be worked on at the same time. */
    private fun atOnce(): Int {
        val memory = ActivityManager.MemoryInfo().also { getApplication<Application>().getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return if (memory.lowMemory) 1 else (memory.availMem / (300L * 1024 * 1024)).toInt().coerceIn(1, minOf(4, Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1))
    }

    // ---- Scanning -----------------------------------------------------------------------------

    val scan = ScanSession(File(app.filesDir, "scan"), ocr.scanner, scope, { settings.scanFilter }) { e ->
        messages.trySend(if (e == null || e is ImageDecoder.DecodeException) Message(R.string.msg_bad_image) else Message.of(e, R.string.msg_bad_image))
    }

    /** Turns the scanned pages into a document in which one can search. They are given up only once it exists. */
    fun createFromScan(title: String) {
        // Several pages are finished at the same time.
        val words = ConcurrentHashMap<ScannedPage, List<OcrWord>>()
        val widths = ConcurrentHashMap<ScannedPage, Int>()
        val all = scan.pages.toList()
        var placed = emptyList<ScannedPage>()
        val done: () -> Unit = {
            // A page that had to be left out stays, to be looked at or taken again.
            if (placed.size == all.size) endScan() else {
                scan.removeAll(placed)
                scope.launch { ocr.rest() }
            }
        }
        make(title, all, PictureLayout.PICTURE, 1, { 0 }, 0, done, finish = { file, pages ->
            placed = pages
            if (words.values.any { it.isNotEmpty() }) withContext(Engine.dispatcher) {
                val part = files.newWorkFile("x.pdf")
                try {
                    PdfSession.open(file, null, fonts).use { pdf ->
                        val sizes = pdf.pageSizes()
                        pdf.pages.addTextLayer(pages.withIndex().associate { (i, p) -> i to words.getValue(p).onPage(widths.getValue(p), sizes[i].width) })
                        pdf.saver.save(part)
                    }
                    part.copyTo(file, overwrite = true)
                } finally {
                    part.delete()
                }
            }
        }) { page ->
            scan.finished(page)?.let {
                words[page] = it.words
                widths[page] = it.picture.width
                it.picture
            }
        }
    }

    /** Gives up the scanned pages, and the memory of the models with them. */
    fun endScan() {
        scan.clear()
        scope.launch { ocr.rest() }
    }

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
            val old = pictures.items
            if (old.isNotEmpty()) scope.launch {
                val gone = withContext(Dispatchers.IO) { old.filterNot { files.canRead(it.uri) } }
                if (gone.isNotEmpty()) pictures.remove(gone.mapTo(HashSet()) { it.id })
            }
        } else if (scanning || scan.isInterrupted) screen = Screen.SCAN else if (pictures.items.isNotEmpty() && reader == null && editor == null) screen = Screen.PICTURES
    }

    // ---- Recovery -----------------------------------------------------------------------------

    /** Android needs memory. What FDP can make again goes, so that the app itself need not be ended. */
    fun spareMemory() {
        PageAhead.forget()
        readers.forEach { it.renderer.spare() }
        forgetThumbnails()
        forgetPictures()
        scope.launch(Engine.dispatcher) { PdfSession.spareMemory() }
    }

    private var away: Job? = null

    fun onForeground() {
        away?.cancel()
        away = null
    }

    /** Called when the app leaves the screen; from then on the system may end it at any time. */
    fun onBackground() {
        // Choosing a document in another app takes a moment, too.
        away?.cancel()
        away = scope.launch { delay(60_000); PageAhead.forget() }
        scope.launch(NonCancellable) { storeUnsaved() }
    }

    /** Returns false when unsaved work could not be kept. */
    private suspend fun storeUnsaved(): Boolean {
        reader?.remember()
        // Marks on a PDF can wait behind its Word copy or another document, so all are kept.
        var kept = storeEditor()
        for (doc in readers.toList()) kept = storeReader(doc) && kept
        return kept
    }

    /** The copies are written one after the other: two at once would write into the same file. */
    private val storing = Mutex()

    private suspend fun storeEditor(): Boolean = storing.withLock {
        val e = editor?.takeIf { it.isDirty } ?: return true
        // There is nothing to copy yet, and nothing has failed.
        if (!e.isOpen) return false
        val slot = if (e is SlidesModel) recovery.slides else recovery.word
        store(slot, { slot.describe(e.uri?.toString().orEmpty(), e.title, e.protected) }, e::snapshot) { e === editor && e.isDirty }
    }

    private suspend fun storeReader(doc: ReaderModel): Boolean = storing.withLock {
        val slot = places[doc]?.slot ?: return true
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
            { if (asPdf) slot.describe("", doc.title.substringBeforeLast('.') + ".pdf") else slot.describe(doc.uri.toString(), doc.title, bookmarks = doc.movedBookmarks) },
            doc::snapshot,
        ) { doc in readers && doc.isDirty }
    }

    private suspend fun store(slot: Recovery.Slot, describe: () -> Unit, copy: suspend (File) -> Boolean, wanted: () -> Boolean): Boolean {
        // Before, so that the system can never end the app between a copy and its name; and after, because the
        // document may have been saved in another place meanwhile.
        if (runCatching(describe).isFailure || !copy(slot.file)) {
            if (wanted()) messages.trySend(Message(R.string.msg_not_kept))
            return false
        }
        // Meanwhile the user may have come back and saved or discarded the changes.
        if (wanted()) runCatching(describe) else slot.forget()
        return true
    }

    fun restoreRecovered() {
        val r = recovered ?: return
        found -= r
        restoring = true
        scope.launch {
            try {
                val work = files.newWorkFile(r.title)
                withContext(Dispatchers.IO) { r.file.copyTo(work, overwrite = true) }
                val uri = r.uri.ifEmpty { null }?.toUri()
                if (r.isWord) {
                    editWord(uri, r.title, work, unsaved = true, protected = r.protected)
                    recovery.word.adopt(r)
                } else if (r.isSlides) {
                    editSlides(uri, r.title, work, unsaved = true)
                    recovery.slides.adopt(r)
                } else if (uri != null) {
                    show(uri, r.title, work, unsaved = true, bookmarks = r.bookmarks)
                    val slot = places[reader]?.slot
                    // A copy of another document that is still being written may have had this place before.
                    storing.withLock { slot?.adopt(r) }
                } else {
                    // Without a place of its own it gets one in the app.
                    val own = withContext(Dispatchers.IO) { files.newOwnFile(r.title).also { work.copyTo(it) } }
                    show(own.toUri(), r.title, work, unsaved = false)
                    recovery.discard(r)
                }
            } catch (e: IOException) {
                // The copy stays where it is and is offered again at the next start.
                messages.trySend(Message.of(e))
            } finally {
                restoring = false
            }
        }
    }

    fun discardRecovered() {
        val r = recovered ?: return
        found -= r
        recovery.discard(r)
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

