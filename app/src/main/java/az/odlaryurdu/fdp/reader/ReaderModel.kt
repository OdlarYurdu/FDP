package az.odlaryurdu.fdp.reader

import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.AiCheck
import az.odlaryurdu.fdp.data.Bookmark
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.data.Library
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.engine.AnnotId
import az.odlaryurdu.fdp.engine.AnnotInfo
import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.AnnotStyle
import az.odlaryurdu.fdp.engine.AnnotationEditor
import az.odlaryurdu.fdp.engine.AttachmentInfo
import az.odlaryurdu.fdp.engine.DocumentInfo
import az.odlaryurdu.fdp.engine.DocumentSaver
import az.odlaryurdu.fdp.engine.Letter
import az.odlaryurdu.fdp.engine.Shrink
import az.odlaryurdu.fdp.engine.Shrinker
import androidx.core.net.toUri
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.FieldKind
import az.odlaryurdu.fdp.engine.FormField
import az.odlaryurdu.fdp.engine.Formula
import az.odlaryurdu.fdp.engine.LayerInfo
import az.odlaryurdu.fdp.engine.LinkTarget
import az.odlaryurdu.fdp.engine.NoRoomException
import az.odlaryurdu.fdp.engine.OcrWord
import az.odlaryurdu.fdp.engine.OutlineNode
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PQuad
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.Note
import az.odlaryurdu.fdp.engine.PageLink
import az.odlaryurdu.fdp.engine.PageText
import az.odlaryurdu.fdp.engine.word.NotesDocument
import az.odlaryurdu.fdp.engine.PasswordRequiredException
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.PicturePdf
import az.odlaryurdu.fdp.engine.SearchHit
import az.odlaryurdu.fdp.engine.SearchOptions
import az.odlaryurdu.fdp.engine.SignatureInfo
import az.odlaryurdu.fdp.engine.UnsupportedGlyphException
import az.odlaryurdu.fdp.engine.WordExport
import az.odlaryurdu.fdp.web.FormulaDraft
import az.odlaryurdu.fdp.table.Book
import az.odlaryurdu.fdp.table.TableModel
import az.odlaryurdu.fdp.text.TextPages
import az.odlaryurdu.fdp.ui.GridFonts
import az.odlaryurdu.fdp.word.OLD_SLIDES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.hypot

class Message(@param:StringRes val text: Int, vararg val args: Any) {
    override fun equals(other: Any?) = other is Message && other.text == text && other.args.contentEquals(args)
    override fun hashCode() = 31 * text + args.contentHashCode()

    companion object {
        /** What went wrong, in words that help. Only what nobody could foresee is told as the system calls it. */
        fun of(e: Throwable, @StringRes other: Int = R.string.msg_failed): Message {
            val causes = generateSequence(e) { it.cause }.take(8).toList()
            return when {
                causes.any { c -> c.message.orEmpty().let { "ENOSPC" in it || "No space left" in it || "EDQUOT" in it } } -> Message(R.string.msg_no_space)
                causes.any { it is OutOfMemoryError } -> Message(R.string.msg_too_large)
                causes.any { it is SecurityException || it is FileNotFoundException && "EACCES" in it.message.orEmpty() } -> Message(R.string.msg_not_allowed)
                causes.any { it is FileNotFoundException } -> Message(R.string.msg_no_access)
                else -> Message(other, e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
            }
        }
    }
}

/** Selected letters: [range] are their numbers on the page, [place] is where they are in its whole text. */
class Selection(val page: Int, val range: IntRange, val place: IntRange, val quads: List<PQuad>, val text: String)

/** What is being read aloud: the sentence, and the word if the voice tells which one it says. */
class Spoken(val page: Int, val revision: Int, val sentence: List<PQuad>, val word: List<PQuad>)

/**
 * A finger that went from [from] to [to] over text. It may begin up to [reach] beside it and then stray from its line by [stray].
 * It takes whole words, unless the letters are at least [exact] high: then it can hit each of them.
 */
class TextTouch(val from: PPoint, val to: PPoint, private val reach: Float, private val stray: Float, private val exact: Float) {
    fun find(text: PageText): IntRange? {
        val letter = text.wordAt(from, reach, whole = false) ?: return null
        val words = text.heightOf(letter.first) < exact
        return text.between(if (words) text.wordAt(from, reach) ?: letter else letter, to, stray, words)
    }
}

/** Interactive things on a page, read after it has been drawn. */
class PageInfo(val links: List<PageLink>, val fields: List<FormField>)

/** A finished stroke or shape that is shown until the page has been drawn again with it. */
class PendingMark(val page: Int, val revision: Int, val tool: Tool, val points: List<PPoint>, val quads: List<PQuad>, val style: AnnotStyle)

/** How a mark looks. [area] is what the [image] shows of the page, a little more than the [rect] of the mark. */
class MarkPicture(val image: ImageBitmap, val area: PRect, val rect: PRect)

/** A mark in the hand of the user, or just put down and shown until its page has been drawn again with it. */
class CarriedMark(val page: Int, val rect: PRect, val picture: MarkPicture?, val revision: Int = Int.MAX_VALUE)

data class SearchState(
    val query: String = "",
    val options: SearchOptions = SearchOptions(),
    val hits: List<SearchHit> = emptyList(),
    val current: Int = -1,
    val running: Boolean = false,
    /** There are more than anyone could look through. */
    val more: Boolean = false,
) {
    /** One match on [page] is not there any more, and [found] is what this page has now. The next one is current. */
    fun replaced(page: Int, found: List<SearchHit>): SearchState {
        val first = hits.indexOfFirst { it.page == page }
        if (first < 0) return this
        val old = hits.count { it.page == page }
        val all = hits.filter { it.page < page } + found + hits.filter { it.page > page }
        // What was written may contain what is looked for. That is not found at once again.
        val next = current + (found.size - (old - 1)).coerceAtLeast(0)
        return copy(hits = all, current = if (all.isEmpty()) -1 else if (next in all.indices) next else 0)
    }

    /** The matches on [page] with their places in the list, which goes from page to page. */
    fun on(page: Int): List<IndexedValue<SearchHit>> {
        val first = hits.binarySearch { if (it.page < page) -1 else 1 }.inv()
        return (first until hits.size).asSequence().takeWhile { hits[it].page == page }.map { IndexedValue(it, hits[it]) }.toList()
    }
}

/** One open document: everything the screens show and every change the user makes. It is empty until [open] is called. */
@Stable
class ReaderModel(
    uri: Uri,
    title: String,
    private var workFile: File,
    word: File?,
    private val fromSlides: Boolean,
    /** True for documents that exist only here so far, such as a restored one. */
    private var unsavedBase: Boolean,
    /** Where the bookmarks are once pages have moved and that is not saved. The list of documents keeps the places in the file. */
    movedBookmarks: List<Bookmark>?,
    parent: CoroutineScope,
    val settings: Settings,
    private val library: Library,
    val files: DocumentFiles,
    private val fonts: BundledFonts,
    private val messages: Channel<Message>,
    source: TableSource? = null,
    private val onSaved: () -> Unit,
) {
    /** @property makePages writes the PDF that shows [book] */
    class TableSource(val book: Book, val fonts: GridFonts, val density: Float, val makePages: suspend (File) -> Unit)

    sealed interface Phase {
        data object Loading : Phase
        /** It is looked at as a table, and not as pages. */
        data object Table : Phase
        data class Password(val wrong: Boolean) : Phase
        data class Failed(val reason: String) : Phase
        data object Ready : Phase
    }

    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    /** Touched on the engine thread only. */
    private var session: PdfSession? = null
    private var password: String? = null

    var uri by mutableStateOf(uri)
        private set
    var title by mutableStateOf(title)
        private set
    /** The Word document or presentation that is shown here as a PDF. */
    var word by mutableStateOf(word)
        private set
    /** Presentations are for reading: there is no editor for them, only for the PDF that shows them. */
    val isSlides get() = fromSlides && word != null
    val table = source?.let { TableModel(it.book, scope, it.fonts, it.density) }
    private val makePages = source?.makePages
    /** Until its pages are saved as a PDF, which is then the document. */
    val isTable get() = table != null && word != null
    /** Text, Markdown, a table or a web page: read as the PDF that shows it, and edited as that. */
    val isText get() = isTable || word != null && Names.extension(title) in TextPages.TYPES
    var phase by mutableStateOf<Phase>(Phase.Loading)
        private set

    // ---- Document facts -----------------------------------------------------------------------

    var pageSizes by mutableStateOf<List<PRect>>(emptyList())
        private set
    val pageCount get() = pageSizes.size
    var isPdf by mutableStateOf(false)
        private set
    var canAnnotate by mutableStateOf(false)
        private set
    var canEdit by mutableStateOf(false)
        private set
    var canFill by mutableStateOf(false)
        private set
    var canCopy by mutableStateOf(true)
        private set
    var isEncrypted by mutableStateOf(false)
        private set
    var outline by mutableStateOf<List<OutlineNode>>(emptyList())
        private set
    var layers by mutableStateOf<List<LayerInfo>>(emptyList())
        private set
    var signatures by mutableStateOf<List<SignatureInfo>>(emptyList())
        private set
    var attachments by mutableStateOf<List<AttachmentInfo>>(emptyList())
        private set

    // ---- Change tracking ----------------------------------------------------------------------

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var isDirty by mutableStateOf(unsavedBase)
        private set
    /** Grows with every change, for lists that have to be read again. */
    var changes by mutableIntStateOf(0)
        private set
    private var epoch by mutableIntStateOf(0)
    private val pageRevisions = mutableStateMapOf<Int, Int>()

    fun revision(page: Int) = epoch * 10_000 + (pageRevisions[page] ?: 0)

    // ---- View ---------------------------------------------------------------------------------

    val viewport = Viewport()
    val renderer = PageRenderer(scope, ::revision, { settings.colorMode.isDark }) { session }
    val pageInfo = mutableStateMapOf<Int, PageInfo>()
    private var crops: List<PRect> = emptyList()

    /** Set to scroll there with an animation; the page view resets it. */
    var scrollRequest by mutableStateOf<ScrollRequest?>(null)

    class ScrollRequest(val page: Int, val target: PRect?)

    /** A pen has been used, so from now on fingers move the page while a drawing tool is on. */
    var hasPen by mutableStateOf(false)

    private val backStack = ArrayDeque<ReadingPosition>()
    var canGoBack by mutableStateOf(false)
        private set

    // ---- Interaction --------------------------------------------------------------------------

    var tool by mutableStateOf(Tool.VIEW)
        private set
    var selection by mutableStateOf<Selection?>(null)
        private set
    var selectedAnnot by mutableStateOf<AnnotInfo?>(null)
        private set
    var openField by mutableStateOf<FormField?>(null)
    var textEdit by mutableStateOf<TextEdit?>(null)
        private set
    /** Place of a new note or text box that waits for its words. */
    var newText by mutableStateOf<Pair<Int, PPoint>?>(null)
    /** Unfinished polygon. */
    var polygon by mutableStateOf<Pair<Int, List<PPoint>>?>(null)
        private set
    // What waits while the user chooses where to save. It is kept here because turning the phone rebuilds the screen.
    var afterSaveAs: () -> Unit = {}
    var wordFile: File? = null
    var attachment: AttachmentInfo? = null
    var notes: NotesDocument? = null
    var saveAsProtection: Encryption = Encryption.Keep
    /** The signature field that the signature being drawn is for. */
    var signatureField: FormField? = null
    /** What has been drawn on the slides of the presentation: strokes per page, as fractions of the screen. */
    val slideDrawings = mutableStateMapOf<Int, List<List<Offset>>>()

    var pending by mutableStateOf<List<PendingMark>>(emptyList())
        private set
    var carried by mutableStateOf<CarriedMark?>(null)
    var search by mutableStateOf(SearchState())
        private set
    var areaCopy by mutableStateOf<Bitmap?>(null)
    /** Name of the running long task and its progress from 0 to 1, or null. */
    var busy by mutableStateOf<Busy?>(null)
        private set

    class Busy(@param:StringRes val label: Int, val progress: Float?, val cancel: (() -> Unit)?)

    var movedBookmarks by mutableStateOf(movedBookmarks)
        private set
    val bookmarks by derivedStateOf { this.movedBookmarks ?: library[this.uri.toString()]?.bookmarks.orEmpty() }
    val currentPage by derivedStateOf { viewport.currentPage }

    init {
        renderer.afterVisible = { page ->
            engine { PageInfo(runCatching { links(page) }.getOrDefault(emptyList()), if (isPdf) runCatching { forms.fields(page) }.getOrDefault(emptyList()) else emptyList()) }
                ?.let { pageInfo[page] = it }
            pending = pending.filter { it.page != page || it.revision > revision(page) }
            if (carried?.let { it.page == page && it.revision <= revision(page) } == true) carried = null
        }
        renderer.lacksText = ::lacksText
        renderer.readText = { textOf(it) }
    }

    // ---- Opening and closing ------------------------------------------------------------------

    /** Runs [block] on the engine thread. Returns null when the document is gone. */
    private suspend fun <T> engine(block: PdfSession.() -> T): T? = withContext(Engine.dispatcher) { session?.block() }

    /** Shows the document for the first time. */
    fun begin() {
        if (table == null) return open(null)
        phase = Phase.Table
        library.update(uri.toString(), title) { it.copy(openedAt = System.currentTimeMillis()) }
        scope.launch {
            val view = table.first() ?: return@launch
            withContext(Dispatchers.IO) { runCatching { files.saveThumbnail(uri.toString(), table.picture(view, THUMB_WIDTH)) } }
        }
    }

    /** Shows a table as pages, where one can make notes, print and all the rest. */
    fun showPages(then: () -> Unit = {}) {
        if (phase != Phase.Table) return
        table?.endSearch()
        if (pageCount > 0) {
            phase = Phase.Ready
            return then()
        }
        longTask(R.string.busy_pages, cancellable = true, measured = false) {
            if (!workFile.exists()) try {
                makePages!!(workFile)
            } catch (e: Throwable) {
                workFile.delete()
                throw e
            }
            withContext(Engine.dispatcher) {
                session?.close()
                session = null
                session = PdfSession.open(workFile, null, fonts)
            }
            loaded(library[uri.toString()]?.let { ReadingPosition(it.page, it.fraction, it.zoom) } ?: ReadingPosition(0))
            phase = Phase.Ready
            remember()
            // The task ends first, or the next one could not begin.
            scope.launch { then() }
        }
    }

    /** From the pages back to the table. What was changed on them goes. */
    fun showTable() {
        if (!isTable || phase != Phase.Ready) return
        val changed = isDirty
        rest()
        if (changed) {
            bringBookmarksBack()
            unsavedBase = false
            isDirty = false
            onSaved()
            // They are read anew the next time.
            pageSizes = emptyList()
        }
        phase = Phase.Table
    }

    fun open(withPassword: String?) {
        phase = Phase.Loading
        scope.launch {
            try {
                withContext(Engine.dispatcher) {
                    session?.close()
                    session = null
                    session = PdfSession.open(workFile, withPassword, fonts)
                }
                password = withPassword
                loaded(library[uri.toString()]?.let { ReadingPosition(it.page, it.fraction, it.zoom) } ?: ReadingPosition(0))
                phase = Phase.Ready
                remember()
                storeThumbnail()
            } catch (_: PasswordRequiredException) {
                phase = Phase.Password(wrong = withPassword != null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phase = Phase.Failed(e.message.orEmpty())
            }
        }
    }

    private suspend fun loaded(at: ReadingPosition) {
        sizing?.cancel()
        loadingExtras?.cancel()
        engine {
            val count = pageCount
            require(count > 0) { "No pages" }
            // In a large file it takes seconds to look at every page. Until that is done, those far away count as alike.
            val here = at.page.coerceIn(0, count - 1)
            val near = (maxOf(0, here - NEAR)..minOf(count - 1, here + NEAR)).associateWith(::pageSize)
            List(count) { near[it] ?: near.getValue(here) }
        }?.let { pageSizes = it }
        engine {
            annotations.author = settings.author
            Facts(isPdf, canAnnotate, canEdit, canFillForms, canCopy, isPdf && info().encryption.let { it.isNotEmpty() && it != "None" })
        }?.let {
            isPdf = it.pdf
            canAnnotate = it.annotate
            canEdit = it.edit
            canFill = it.fill
            canCopy = it.copy
            isEncrypted = it.encrypted
        }
        pageKeys = emptyList()
        everythingChanged()
        if (at.zoom > 0f) viewport.applyFit(FitMode.FREE) else viewport.applyFit(settings.fit)
        viewport.restore(at)
        relayout(at)
        refreshState()
        loadingExtras = scope.launch {
            firstPageDrawn()
            readKeys()
            loadExtras()
        }
        sizing = scope.launch {
            firstPageDrawn()
            readAllSizes(at.page)
        }
    }

    /** Whether nobody has seen it yet. */
    var isNew = true

    /** The pages that somebody who begins to read at [page] comes to next. */
    fun soon(page: Int) = (page + 1..minOf(page + 30, pageCount - 1)).toList()

    private var sizing: Job? = null
    /** Sizes that have been read and are not used yet. */
    private val measured = HashMap<Int, PRect>()

    /** What can wait must not hold up the page that everyone is waiting for. */
    private suspend fun firstPageDrawn() = withTimeoutOrNull(2000) { snapshotFlow { renderer.base.isNotEmpty() }.first { it } }

    /** Looks at the pages that were only assumed to be like the first one shown, in pieces between which others get their turn. */
    private suspend fun readAllSizes(from: Int) {
        measured.clear()
        val rest = pageSizes.indices.filter { abs(it - from) > NEAR }.sortedBy { abs(it - from) }
        var done = 0
        var shown = System.nanoTime()
        while (done < rest.size) {
            val next = engine {
                val end = System.nanoTime() + 6_000_000
                ArrayList<PRect>().also { do it += pageSize(rest[done + it.size]) while (done + it.size < rest.size && System.nanoTime() < end) }
            } ?: return
            for (size in next) measured[rest[done++]] = size
            if (done < rest.size && System.nanoTime() - shown < 500_000_000) continue
            shown = System.nanoTime()
            val sizes = pageSizes.mapIndexed { i, size -> measured[i] ?: size }
            measured.clear()
            if (sizes != pageSizes) {
                // The printed areas belong to the pages, however large these are.
                val keep = printedOf === pageSizes
                pageSizes = sizes
                if (keep) printedOf = pageSizes
                relayout(null)
            }
        }
    }

    private class Facts(val pdf: Boolean, val annotate: Boolean, val edit: Boolean, val fill: Boolean, val copy: Boolean, val encrypted: Boolean)

    /** Contents and other lists come after the first page, so that long documents open at once. */
    private suspend fun loadExtras() {
        outline = engine { runCatching { outline() }.getOrDefault(emptyList()) }.orEmpty()
        layers = engine { runCatching { layers() }.getOrDefault(emptyList()) }.orEmpty()
        attachments = engine { runCatching { attachments() }.getOrDefault(emptyList()) }.orEmpty().map { it.copy(name = Names.honest(it.name)) }
        signatures = readSignatures()
    }

    /** Every page is looked at, in pieces between which others get their turn. */
    private suspend fun readSignatures(): List<SignatureInfo> {
        if (engine { runCatching { forms.hasSignatures }.getOrDefault(false) } != true) return emptyList()
        val found = ArrayList<SignatureInfo>()
        var page = 0
        while (page < pageCount) {
            page = engine {
                val end = System.nanoTime() + 6_000_000
                var next = page
                do found += runCatching { forms.signatures(next++) }.getOrDefault(emptyList()) while (next < pageCount && System.nanoTime() < end)
                next
            } ?: break
        }
        return found
    }

    private fun storeThumbnail() = scope.launch {
        if (isTable) return@launch
        if (isEncrypted) {
            // The list of recent files must not show what the password hides.
            withContext(Dispatchers.IO) { files.thumbnail(uri.toString()).delete() }
            return@launch
        }
        val image = renderer.thumbnail(0, THUMB_WIDTH, oled = false) ?: return@launch
        withContext(Dispatchers.IO) { runCatching { files.saveThumbnail(uri.toString(), image.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)) } }
    }

    /** Shows the document again as it was opened. */
    fun discardChanges() {
        remember()
        bringBookmarksBack()
        unsavedBase = false
        isDirty = false
        onSaved()
        open(password)
    }

    /** Stores the reading position. */
    fun remember() {
        if (phase != Phase.Ready) return
        val at = viewport.position()
        library.update(uri.toString(), title) {
            it.copy(page = at.page, fraction = at.fraction, zoom = at.zoom, pageCount = pageCount, openedAt = System.currentTimeMillis())
        }
    }

    /** Another document takes the place of this one on the screen. */
    fun rest() {
        remember()
        finishText()
        choose(Tool.VIEW)
        endSearch()
        texts.clear()
        renderer.rest()
    }

    /** Back on the screen. How pages are laid out may have been changed in another document. */
    fun wake() {
        if (phase == Phase.Ready && arranged != null && arranged != arrangement()) relayout()
    }

    fun close() {
        remember()
        renderer.clear()
        val s = scope
        // The document may be closed before there was time for its picture in the list.
        val picture = phase == Phase.Ready && !isDirty && !isEncrypted && !isTable
        val address = uri.toString()
        s.launch(NonCancellable) {
            withContext(Engine.dispatcher) {
                if (picture && !files.thumbnail(address).exists()) runCatching {
                    session?.let { files.saveThumbnail(address, PageRenderer.draw(it, 0, it.pageSize(0), THUMB_WIDTH / it.pageSize(0).width)) }
                }
                session?.close()
                session = null
            }
            workFile.delete()
            word?.delete()
            s.cancel()
        }
    }

    // ---- Layout -------------------------------------------------------------------------------

    /** What is printed on the pages looked at so far, for [printedOf]. */
    private var printed = HashMap<Int, PRect?>()
    private var printedOf: List<PRect>? = null
    private var measuring: Job? = null

    /** @param at where to go on reading; null leaves everything on screen where it is */
    fun relayout(at: ReadingPosition? = viewport.position()) {
        measuring?.cancel()
        measuring = scope.launch {
            val sizes = pageSizes
            if (printedOf !== sizes) {
                printed = HashMap()
                printedOf = sizes
            }
            if (!settings.trimMargins) {
                arrange(sizes, at)
                return@launch
            }
            for (i in DocLayout.sampleForCrop(sizes)) measure(i)
            arrange(DocLayout.commonCrops(sizes, printed), at)
            // The rest is looked at in the background, one page at a time, so that reading goes on.
            for (i in sizes.indices) measure(i)
            val all = DocLayout.commonCrops(sizes, printed)
            if (all != crops) arrange(all, null)
        }
    }

    private suspend fun measure(page: Int) {
        val sizes = printedOf.orEmpty()
        if (page !in printed) printed[page] = engine { runCatching { contentBounds(page) }.getOrElse { sizes.getOrNull(page) } }
    }

    private fun arrangement() = listOf(settings.flow, settings.rtl, settings.continuous, settings.trimMargins)
    private var arranged: List<Any>? = null

    private fun arrange(newCrops: List<PRect>, at: ReadingPosition?) {
        crops = newCrops
        arranged = arrangement()
        val layout = DocLayout(crops, settings.flow, settings.rtl)
        val same = viewport.isReady && viewport.layout.pageCount == layout.pageCount && viewport.continuous == settings.continuous
        if (at == null && same) viewport.refine(layout) else viewport.configure(layout, settings.continuous, at ?: viewport.position())
        // While the screen for it is still being put up. A phone has several cores, and then the page is there with it.
        if (at != null && !viewport.isReady && !isTable && crops.isNotEmpty()) viewport.layout.boxOf(at.page).let { box ->
            val fit = Resources.getSystem().displayMetrics.widthPixels / (DocLayout.WIDTH + 2 * DocLayout.MARGIN) * box.factor
            renderer.update(PageRenderer.Plan(listOf(PageRenderer.Want(box.page, revision(box.page), box.crop, fit, fit, null)), previews = soon(box.page)))
        }
    }

    fun setFit(mode: FitMode) {
        settings.fit = mode
        viewport.applyFit(mode)
    }

    /** Jumps to a place and remembers where the jump came from. */
    fun goTo(page: Int, target: PRect? = null, jump: Boolean = true) {
        if (page !in 0 until pageCount) return
        if (jump) {
            looksElsewhere = true
            backStack.addLast(viewport.position())
            if (backStack.size > 50) backStack.removeFirst()
            canGoBack = true
        }
        scrollRequest = ScrollRequest(page, target)
    }

    fun goBack() {
        backStack.removeLastOrNull()?.let(viewport::restore)
        canGoBack = backStack.isNotEmpty()
    }

    // ---- Edits --------------------------------------------------------------------------------

    /** Runs a change of the document, then updates what depends on it. A change can touch a second page [too]. */
    private fun <T> edit(page: Int? = null, too: Int? = null, after: (T) -> Unit = {}, block: PdfSession.() -> T) {
        scope.launch {
            if (page == null) readKeys()
            val result = attempt { engine(block) }
            if (result == null) {
                // What was not added must not stay on the screen either.
                pending = pending.filter { it.page != page }
                if (carried != null) {
                    carried = null
                    selectedAnnot = null
                }
                return@launch
            }
            if (page == null) structureChanged() else resized(page)
            showChanged(listOfNotNull(page, too))
            after(result)
        }
    }

    private suspend fun showChanged(pages: List<Int>) {
        for (p in pages) pageRevisions[p] = (pageRevisions[p] ?: 0) + 1
        refreshState()
        renderer.refresh()
    }

    private inline fun <T> attempt(onProblem: (Message) -> Unit = { messages.trySend(it) }, block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onProblem(
            when (e) {
                is UnsupportedGlyphException -> Message(R.string.msg_no_glyph, e.characters)
                is NoRoomException -> Message(R.string.msg_no_room)
                else -> Message.of(e)
            },
        )
        null
    }

    fun say(@StringRes text: Int, vararg args: Any) {
        messages.trySend(Message(text, *args))
    }

    private suspend fun refreshState() {
        engine { Triple(canUndo, canRedo, isDirty) }?.let {
            canUndo = it.first
            canRedo = it.second
            isDirty = it.third || unsavedBase
        }
        // All pages are back in the places that they have in the file.
        if (!isDirty) movedBookmarks?.let { marks ->
            movedBookmarks = null
            setBookmarks(marks)
        }
        changes++
    }

    private fun everythingChanged() {
        epoch++
        pageRevisions.clear()
        pageInfo.clear()
        letGo()
    }

    /** Gives up what is selected or unfinished on the pages. */
    private fun letGo() {
        selection = null
        selectedAnnot = null
        carried = null
        polygon = null
        pending = emptyList()
        textEdit = null
    }

    /** A page can get longer to make room for text. */
    private suspend fun resized(page: Int) {
        measured.remove(page)
        val size = engine { pageSize(page) } ?: return
        val sizes = pageSizes
        if (page !in sizes.indices || sizes[page] == size) return
        pageSizes = sizes.toMutableList().also { it[page] = size }
        relayout()
    }

    private suspend fun structureChanged() {
        sizing?.cancel()
        val (sizes, keys) = engine { pageSizes() to pageKeys() } ?: return
        everythingChanged()
        moveBookmarks(keys)
        // Other pages may stand in the same places now, with other margins to trim.
        printedOf = null
        if (sizes != pageSizes || settings.trimMargins) {
            pageSizes = sizes
            relayout(viewport.position().let { it.copy(page = it.page.coerceAtMost(sizes.lastIndex)) })
        }
        searchAgain()
        loadingExtras?.cancel()
        loadingExtras = scope.launch { loadExtras() }
    }

    /** Lists that come after the first page. */
    private var loadingExtras: Job? = null

    fun undo() {
        // What is being written is the last change, even while the page does not show it yet.
        if (textEdit?.let { it.wanted != it.original } == true) cancelText() else step { undo() }
    }
    fun redo() = step { redo() }

    /** Takes back or repeats a change. Where it is known which pages that touches, only those are drawn again. */
    private fun step(block: PdfSession.() -> Set<Int>) {
        scope.launch {
            readKeys()
            val pages = attempt { engine(block) } ?: return@launch
            // While pages are still being measured, one that changes its size here would get the old one back.
            if (pages.isEmpty() || sizing?.isActive == true) {
                structureChanged()
            } else {
                letGo()
                for (p in pages) {
                    resized(p)
                    pageInfo.remove(p)
                    pageRevisions[p] = (pageRevisions[p] ?: 0) + 1
                }
                searchAgain()
            }
            refreshState()
            renderer.refresh()
        }
    }

    // ---- Tools --------------------------------------------------------------------------------

    /** Whether [tool] rubs out what it has made before instead of making more. */
    var erases by mutableStateOf(false)
        private set

    /** Changes between a tool and its own eraser. */
    fun turnEraser() {
        finishPolygon()
        clearSelection()
        erases = !erases
    }

    fun choose(next: Tool) {
        finishPolygon()
        tool = next
        erases = false
        selection = null
        selectedAnnot = null
    }

    val style get() = settings.style(tool)

    fun addInk(page: Int, stroke: List<PPoint>) {
        val s = style
        pend(page, Tool.INK, stroke, s)
        edit(page) { annotations.addInk(page, listOf(stroke), s) }
    }

    fun addShape(page: Int, from: PPoint, to: PPoint) {
        val t = tool
        val rect = PRect.of(from, to)
        if (hypot(rect.width, rect.height) < 4f) return
        if (t == Tool.AREA) {
            copyArea(page, rect)
            return
        }
        val s = style
        pend(page, t, listOf(from, to), s)
        edit(page) {
            when (t) {
                Tool.LINE, Tool.ARROW -> annotations.addLine(page, from, to, t == Tool.ARROW, s)
                else -> annotations.addShape(page, t.kind!!, rect, s)
            }
        }
    }

    fun addPolygonPoint(page: Int, at: PPoint) {
        val now = polygon
        if (now != null && now.first != page) finishPolygon()
        val points = polygon?.second.orEmpty()
        // A tap on the first corner closes the shape.
        if (points.size >= 3 && points.first().distanceTo(at) < 14f) finishPolygon() else polygon = page to points + at
    }

    fun finishPolygon() {
        val (page, points) = polygon ?: return
        polygon = null
        if (points.size < 3) return
        val s = settings.style(Tool.POLYGON)
        pend(page, Tool.POLYGON, points, s)
        edit(page) { annotations.addPolygon(page, points, s) }
    }

    private fun pend(page: Int, tool: Tool, points: List<PPoint>, style: AnnotStyle, quads: List<PQuad> = emptyList()) {
        // Marks made quickly one after another each arrive with their own revision.
        val next = maxOf(revision(page), pending.filter { it.page == page }.maxOfOrNull { it.revision } ?: 0) + 1
        pending = pending + PendingMark(page, next, tool, points, quads, style)
    }

    private fun markText(page: Int, quads: List<PQuad>, with: Tool) {
        val s = settings.style(with)
        pend(page, with, emptyList(), s, quads)
        edit(page) { annotations.addMarkup(page, with.kind!!, quads, s) }
    }

    /** Marks what a finger went over. Where no text is, an area can be blacked out. */
    fun markText(page: Int, touch: TextTouch) {
        val with = tool
        clearSelection()
        scope.launch {
            val quads = textOf(page)?.run { touch.find(this)?.let(::areas) }.orEmpty()
            when {
                quads.isNotEmpty() -> markText(page, quads, with)
                with == Tool.REDACT -> redactArea(page, PRect.of(touch.from, touch.to))
                else -> say(R.string.msg_no_text_here)
            }
        }
    }

    fun markWord(page: Int, at: PPoint, reach: Float) {
        val with = tool
        scope.launch {
            val quads = textOf(page)?.run { wordAt(at, reach)?.let(::areas) }.orEmpty()
            if (quads.isEmpty()) say(R.string.msg_no_text_here) else markText(page, quads, with)
        }
    }

    fun markSelection(with: Tool) {
        val s = selection ?: return
        clearSelection()
        markText(s.page, s.quads, with)
    }

    fun redactArea(page: Int, rect: PRect) = edit(page) {
        val q = PQuad(PPoint(rect.x0, rect.y0), PPoint(rect.x1, rect.y0), PPoint(rect.x0, rect.y1), PPoint(rect.x1, rect.y1))
        annotations.addMarkup(page, AnnotKind.REDACT, listOf(q), AnnotStyle())
    }

    /** One movement of the eraser over [page]. A single undo brings back all that it took. */
    inner class Erasing(private val page: Int, private val radius: Float) {
        private val whole = settings.eraseWhole
        /** Null for all that is drawn. */
        private val kind = tool.kind
        /** They stay the same while a finger moves. */
        private var letters: Lazy<List<Letter>>? = null
        private val waiting = ArrayList<PPoint>()
        private var last: PPoint? = null
        private var isBusy = false
        private var before = -1

        /** What comes while the document is still at work is done in one go afterwards. */
        fun along(points: List<PPoint>) {
            waiting += points
            if (isBusy) return
            isBusy = true
            scope.launch {
                while (waiting.isNotEmpty()) {
                    val path = listOfNotNull(last) + waiting
                    last = path.last()
                    waiting.clear()
                    val hit = attempt {
                        engine {
                            if (before < 0) before = position
                            annotations.erase(page, path, radius, whole, kind?.let(::setOf) ?: AnnotationEditor.DRAWN, letters ?: lazy { annotations.letters(page) }.also { letters = it }).also { if (it) joinSince(before) }
                        }
                    } ?: return@launch // Said once; this movement stays "busy" and does nothing more.
                    if (hit) showChanged(listOf(page))
                }
                isBusy = false
            }
        }
    }

    fun addText(contents: String) {
        val (page, at) = newText ?: return
        newText = null
        if (contents.isBlank()) return
        val note = tool == Tool.NOTE
        val s = style
        edit(page, after = { id: AnnotId -> if (!note) select(id) }) {
            if (note) annotations.addNote(page, at, contents.trim(), s) else annotations.addFreeText(page, at, contents.trimEnd(), s)
        }
        if (!note) choose(Tool.VIEW)
    }

    fun addStamp(page: Int, at: PPoint) {
        val name = settings.lastStamp
        edit(page) { annotations.addStamp(page, name, at) }
    }

    /** Puts an image, such as a signature, in the middle of the screen or into [field]. */
    fun addImage(encoded: ByteArray, widthFraction: Float, field: FormField? = null) {
        val page = field?.page ?: currentPage
        val center = field?.rect?.let { PPoint(it.centerX, it.centerY) } ?: middleOf(page) ?: return
        choose(Tool.VIEW)
        edit(page, after = ::select) {
            val before = position
            val id = annotations.addImage(page, encoded, center, widthFraction)
            if (field != null) {
                // Fit into the field without distortion.
                val r = annotations.get(id)!!.rect
                val k = minOf(field.rect.width / r.width, field.rect.height / r.height)
                val w = r.width * k
                val h = r.height * k
                annotations.setRect(id, PRect(center.x - w / 2, center.y - h / 2, center.x + w / 2, center.y + h / 2))
                joinSince(before)
            }
            id
        }
    }

    /** The middle of what is on the screen of [page]. */
    private fun middleOf(page: Int): PPoint? = (viewport.visibleBoxes().firstOrNull { it.page == page }?.let(viewport::visiblePart) ?: pageSizes.getOrNull(page))
        ?.let { PPoint(it.centerX, it.centerY) }

    /** The formula that is being written. */
    var formula by mutableStateOf<FormulaDraft<AnnotId>?>(null)

    /** Puts a new formula on a free place near the middle of the screen, or in the place of the one at [id]. */
    fun setFormula(drawing: Formula, id: AnnotId?) {
        if (id != null) {
            edit(id.page, after = { _: Unit -> select(id) }) { annotations.changeFormula(id, drawing) }
            return
        }
        val page = currentPage
        val visible = viewport.visibleBoxes().firstOrNull { it.page == page }?.let { viewport.visiblePart(it, clear = true) } ?: pageSizes.getOrNull(page) ?: return
        choose(Tool.VIEW)
        edit(page, after = { made: AnnotInfo? ->
            carried = null
            selectedAnnot = made
            // On a full page it may have found its place further down.
            if (made != null && !viewport.isVisible(page, made.rect)) goTo(page, made.rect, jump = false)
        }) { annotations.get(annotations.addFormula(page, drawing, visible, FORMULA_SIZE, 0xFF000000.toInt())) }
    }

    // ---- Existing annotations -----------------------------------------------------------------

    fun select(id: AnnotId) {
        // Whatever is still on its way to its place is another one.
        carried = null
        scope.launch { selectedAnnot = engine { annotations.get(id) } }
    }

    fun deselect() {
        selectedAnnot = null
    }

    /** Puts the selected mark into [to] on [page], which can be another one than it was on. */
    fun moveSelected(page: Int, to: PRect) {
        val a = selectedAnnot
        if (a == null) {
            carried = null
            return
        }
        carried = CarriedMark(page, to, carried?.picture, revision(page) + 1)
        // One without a number of its own cannot be found before it has got one.
        val known = a.id.objectNumber != 0 || a.id.page == page
        val chosen = a.copy(id = a.id.copy(page = page), rect = to).takeIf { known }
        selectedAnnot = chosen
        edit(page, too = a.id.page.takeIf { it != page }, after = { id: AnnotId ->
            // Unless something else has been chosen or done meanwhile.
            if (selectedAnnot === chosen) scope.launch { engine { annotations.get(id) }.let { if (selectedAnnot === chosen) selectedAnnot = it } }
        }) { annotations.moveTo(a.id, page, to) }
    }

    /** Makes a picture of the mark for the time that it is on its way. */
    fun lift(a: AnnotInfo, scale: Float, onPicture: (MarkPicture) -> Unit) {
        // Lines are drawn a little beyond the points that they connect.
        val area = a.rect.inset(-4f - 3 * (a.borderWidth ?: 0f))
        val fine = minOf(scale, sqrt(MAX_PICTURE / (area.width * area.height)))
        scope.launch {
            val oled = settings.colorMode.isDark
            engine { runCatching { PageRenderer.drawMark(this, a.id, area, fine, oled) }.getOrNull() }?.let { onPicture(MarkPicture(it.asImageBitmap(), area, a.rect)) }
        }
    }

    fun restyleSelected(style: AnnotStyle) = selectedAnnot?.let { a ->
        edit(a.id.page, after = { _: Unit -> select(a.id) }) { annotations.setStyle(a.id, style) }
    }

    fun setContents(id: AnnotId, contents: String) = edit(id.page, after = { _: Unit -> if (selectedAnnot != null) select(id) }) {
        annotations.setContents(id, contents)
    }

    fun deleteAnnot(id: AnnotId) {
        selectedAnnot = null
        edit(id.page) { annotations.delete(id) }
    }

    suspend fun notesOf(page: Int): List<Note> = engine { runCatching { annotations.notes(page) }.getOrDefault(emptyList()) }.orEmpty()

    /** Writes what was marked and written into a document of its own. */
    fun exportNotes(asWord: Boolean, to: Uri) = longTask(R.string.busy_saving) {
        val notes = notes ?: return@longTask
        val file = files.newWorkFile("notes")
        try {
            withContext(Dispatchers.IO) {
                if (asWord) notes.writeWord(file) else file.writeText(notes.text())
                files.write(file, to)
            }
            say(R.string.msg_saved)
        } finally {
            file.delete()
        }
    }

    fun applyRedactions() = edit(after = { n: Int -> say(if (n > 0) R.string.msg_redacted else R.string.msg_no_redactions) }) {
        annotations.applyRedactions()
    }

    fun flatten() = edit(after = { _: Unit -> say(R.string.msg_flattened) }) { annotations.flatten() }

    // ---- Tapping the page ---------------------------------------------------------------------

    /**
     * Handles a tap in viewing mode. [slop] is the finger's size in points. Calls [onNothing] when
     * nothing is there, and [onLink] for links that leave the document.
     */
    fun tap(page: Int, at: PPoint, slop: Float, onLink: (String) -> Unit, onNothing: () -> Unit) {
        if (selection != null) {
            clearSelection()
            return
        }
        val info = pageInfo[page]
        info?.fields?.firstOrNull { it.rect.inset(-2f).contains(at) && it.kind != FieldKind.BUTTON }?.let { f ->
            if (canFill && !f.readOnly) {
                selectedAnnot = null
                if (f.kind == FieldKind.CHECKBOX || f.kind == FieldKind.RADIO) edit(page, after = ::fieldsChanged) { forms.toggle(f) } else openField = f
                return
            }
        }
        scope.launch {
            val hit = if (canAnnotate) engine { annotations.hitTest(page, at, slop) } else null
            val link = info?.links?.filter { it.rect.inset(-slop / 2).contains(at) }?.minByOrNull { it.rect.width * it.rect.height }
            when {
                hit != null && hit.kind != AnnotKind.OTHER -> {
                    carried = null
                    selectedAnnot = hit
                }
                selectedAnnot != null -> selectedAnnot = null
                link != null -> when (val t = link.target) {
                    is LinkTarget.Internal -> goTo(t.page, t.y?.let { PRect(0f, it, 1f, it + 1f) })
                    is LinkTarget.External -> onLink(t.uri)
                }
                else -> onNothing()
            }
        }
    }

    fun fillField(field: FormField, value: String) {
        openField = null
        edit(field.page, after = ::fieldsChanged) { if (field.kind == FieldKind.TEXT) forms.setText(field, value) else forms.setChoice(field, value) }
    }

    /** A field can be seen on other pages too, which then show the new value. */
    private fun fieldsChanged(others: List<Int>) {
        for (p in others) pageRevisions[p] = (pageRevisions[p] ?: 0) + 1
        renderer.refresh()
    }

    // ---- Text selection -----------------------------------------------------------------------

    /**
     * The letters of the last pages, each with the revision it was read at, or null where that failed. The engine does one
     * thing at a time, and drawing a page full of pictures takes seconds: a finger that rests on a word must not wait for that.
     */
    private val texts = LinkedHashMap<Int, Pair<Int, PageText?>>()

    fun lacksText(page: Int) = texts[page]?.first != revision(page)

    private suspend fun textOf(page: Int): PageText? {
        if (lacksText(page)) {
            val now = revision(page)
            val text = engine { runCatching { pageText(page) }.getOrNull() }
            texts.remove(page)
            texts[page] = now to text
            while (texts.size > TEXTS) texts.remove(texts.keys.first())
            return text
        }
        return texts[page]?.second
    }

    /** A finger has come down on the page and may stay to select something. */
    fun touched(page: Int) {
        if (!lacksText(page)) return
        renderer.makeWay()
        scope.launch { textOf(page) }
    }

    private var selecting: Job? = null
    /** The word that a finger is held on, from which it can go on selecting. */
    private var heldWord: IntRange? = null

    private fun select(page: Int, find: PageText.() -> IntRange?, then: (Selection) -> Unit = {}) {
        selecting?.cancel()
        selecting = scope.launch {
            val text = textOf(page) ?: return@launch
            // A page can have so many letters that the screen would falter.
            val found = withContext(Dispatchers.Default) { text.find()?.let { Selection(page, it, text.placesOf(it), text.areas(it), text.copy(it)) } }?.takeIf { it.quads.isNotEmpty() } ?: return@launch
            selection = found
            then(found)
        }
    }

    /**
     * Selects the word nearest to a finger, if one is within [reach], and then calls [onFound]. Returns false when it is known
     * that there is none.
     */
    fun selectWord(page: Int, at: PPoint, reach: Float, onFound: () -> Unit): Boolean {
        if (!lacksText(page) && texts[page]?.second?.wordAt(at, reach) == null) return false
        selectedAnnot = null
        heldWord = null
        select(page, { wordAt(at, reach) }) {
            heldWord = it.range
            onFound()
        }
        return true
    }

    /** Says why no word can be selected on a page that is only a picture. */
    fun tellOfPicture(page: Int) {
        if (canEdit && !lacksText(page) && texts[page]?.second?.size == 0) say(R.string.msg_scan_needs_ocr)
    }

    /** Goes on selecting from the word that [selectWord] has found. */
    fun extendSelection(page: Int, to: PPoint, stray: Float) {
        val from = heldWord ?: return
        select(page, { between(from, to, stray, words = true) })
    }

    /** Moves one end of the selection to [to], while the letter [fixed] at the other end stays. */
    fun moveSelection(page: Int, fixed: Int, to: PPoint) = select(page, { upTo(fixed, to) })

    fun selectAlong(page: Int, touch: TextTouch) = select(page, { touch.find(this) })

    fun selectPage(page: Int) = select(page, { if (size > 0) 0..<size else null })

    fun clearSelection() {
        selecting?.cancel()
        selection = null
    }

    private fun copyArea(page: Int, rect: PRect) {
        scope.launch {
            areaCopy = engine { PageRenderer.draw(this, page, rect, minOf(300f / 72f, 3000f / maxOf(rect.width, rect.height))) }
        }
    }

    // ---- Printed text -------------------------------------------------------------------------

    fun editTextAt(page: Int, at: PPoint) {
        scope.launch {
            val open = textEdit
            if (open != null && !settle(open)) return@launch
            if (!openText(page, at) && open == null) say(if (engine { hasText(page) } == true) R.string.msg_no_text_here else R.string.msg_scan_needs_ocr)
        }
    }

    private suspend fun openText(page: Int, at: PPoint, whole: Boolean = true): Boolean {
        val found = attempt {
            engine {
                text.lineAt(page, at)?.let { line ->
                    val paragraph = text.paragraph(line)
                    TextEdit(at, line, paragraph, whole, text.offsetAt(line, at), text.offsetAt(paragraph, at), text.nextFormula(page))
                }
            }
        } ?: return false
        textEdit = found
        scope.launch {
            // The page follows the writing, a moment after the last letter. A change that has begun is always finished.
            snapshotFlow { found.wanted }.takeWhile { textEdit === found }.collectLatest {
                delay(found.pause)
                withContext(NonCancellable) { show(found) }
            }
        }
        return true
    }

    private val showing = Mutex()

    /**
     * Writes the text of [edit] on the page as it is wanted now, in place of what was shown before. So there is only one
     * step to take back in the end, and what is written so far is saved with the document.
     * @return false when it cannot be written; the page then has its old text
     */
    private suspend fun show(edit: TextEdit): Boolean = showing.withLock {
        val wanted = edit.wanted
        if (textEdit !== edit || edit.shown == wanted) return@withLock edit.problem == null
        val target = edit.target
        val began = SystemClock.uptimeMillis()
        var problem: Message? = null
        val area = attempt({ problem = it }) {
            engine {
                edit.step?.let(::takeBack)
                edit.step = null
                edit.shown = wanted
                if (wanted == edit.original) target.rect else {
                    val before = currentStepId()
                    text.replace(target, wanted.text, wanted.style, wanted.added)
                    edit.step = currentStepId().takeIf { it != before }
                    text.written?.let { PRect(minOf(it.x0, target.rect.x0), target.rect.y0, maxOf(it.x1, target.rect.x0), maxOf(it.y1, target.rect.y0)) } ?: target.rect
                }
            }
        }
        edit.problem = problem
        edit.area = area ?: target.rect
        edit.pause = (SystemClock.uptimeMillis() - began).coerceIn(SHORT_PAUSE, LONG_PAUSE)
        written(target.page)
        problem == null
    }

    /** The text of [page] has changed, and with it perhaps its height. */
    private suspend fun written(page: Int) {
        resized(page)
        pageInfo.remove(page)
        pageRevisions[page] = (pageRevisions[page] ?: 0) + 1
        refreshState()
        renderer.refresh()
    }

    /** Ends [edit] with what was written. When that cannot be written on the page, it stays open and says why. */
    private suspend fun settle(edit: TextEdit): Boolean {
        if (!withContext(NonCancellable) { show(edit) }) return false
        if (textEdit !== edit) return true
        textEdit = null
        if (edit.step != null) searchAgain()
        return true
    }

    /** Puts the last letters on the page before the document is written, and leaves the text open. */
    private suspend fun showWritten() {
        textEdit?.let { withContext(NonCancellable) { show(it) } }
    }

    fun finishText() {
        val edit = textEdit ?: return
        scope.launch { settle(edit) }
    }

    /** The page gets back the text that it had. */
    fun cancelText() {
        val edit = textEdit ?: return
        edit.reset()
        end(edit)
    }

    fun deleteText() {
        val edit = textEdit ?: return
        edit.clear()
        end(edit)
    }

    private fun end(edit: TextEdit) {
        edit.isEnding = true
        scope.launch { if (!settle(edit)) edit.isEnding = false }
    }

    /** Goes from the line to its paragraph or back. What was written until then stays. */
    fun chooseText(whole: Boolean) {
        val edit = textEdit ?: return
        if (edit.wanted == edit.original) return edit.choose(whole)
        scope.launch { if (settle(edit)) openText(edit.target.page, edit.at, whole) }
    }

    // ---- Search -------------------------------------------------------------------------------

    private var searching: Job? = null

    /** What was found stands somewhere else once pages or their text have changed. The page on the screen stays. */
    private fun searchAgain() {
        if (search.query.isNotBlank()) find(search.query, search.options, jump = false)
    }

    /** @param jump whether to go to the first match from the current page on */
    fun find(query: String, options: SearchOptions = search.options, jump: Boolean = true) {
        searching?.cancel()
        search = SearchState(query, options, running = query.isNotBlank())
        if (query.isBlank()) return
        val start = currentPage
        searching = scope.launch {
            // From the page on the screen to the end and then from the beginning, so that the next match is there at once.
            val before = ArrayList<SearchHit>()
            val after = ArrayList<SearchHit>()
            var shownBefore = 0
            var shownAt = 0L
            fun show(running: Boolean, more: Boolean = false) {
                val now = search
                search = now.copy(hits = before + after, current = if (now.current < 0) -1 else now.current + before.size - shownBefore, running = running, more = more)
                shownBefore = before.size
                shownAt = SystemClock.uptimeMillis()
                if (search.current >= 0 || search.hits.isEmpty()) return
                val first = if (after.isNotEmpty()) before.size else 0
                if (jump) showHit(first, jump = true) else search = search.copy(current = first)
            }
            for (page in (start until pageCount) + (0 until start)) {
                val found = try {
                    engine { search(page, query, options) }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Damaged pages are skipped.
                    emptyList()
                }
                if (found.isEmpty()) continue
                if (page >= start) after += found else before += found
                if (before.size + after.size >= MAX_HITS) return@launch show(running = false, more = true)
                // Not after every page: a long list takes time to be copied and shown.
                if (search.hits.isEmpty() || SystemClock.uptimeMillis() - shownAt > 250) show(running = true)
            }
            show(running = false)
        }
    }

    fun nextHit(step: Int) {
        val n = search.hits.size
        if (n > 0) showHit(Math.floorMod(search.current + step, n))
    }

    /** Whether the match that is counted as the current one is on the screen, and not behind a bar. */
    val isHitVisible get() = search.hits.getOrNull(search.current)?.let { viewport.isVisible(it.page, it.quads.first().bounds) } == true

    fun showHit(index: Int, jump: Boolean = false) {
        val hit = search.hits.getOrNull(index) ?: return
        search = search.copy(current = index)
        val target = hit.quads.first().bounds
        if (!viewport.isVisible(hit.page, target)) goTo(hit.page, target, jump)
    }

    // ---- Replacing ----------------------------------------------------------------------------

    private var replacing: Job? = null

    /** Puts [new] in the place of the match that is shown, and goes on to the next one. */
    fun replaceHit(new: String) {
        val s = search
        val hit = s.hits.getOrNull(s.current) ?: return
        if (s.running || replacing?.isActive == true) return
        replacing = scope.launch {
            val done = attempt { engine { text.replaceFound(hit.page, listOf(hit.quads), s.query, new) } } ?: return@launch
            if (done == 0) {
                say(R.string.msg_not_replaced)
                return@launch nextHit(1)
            }
            written(hit.page)
            val found = engine { search(hit.page, s.query, s.options) }.orEmpty()
            // Something else is looked for by now.
            if (search.query != s.query || search.options != s.options || search.running) return@launch
            search = search.replaced(hit.page, found)
            showHit(search.current)
        }
    }

    /** Puts [new] in the place of all matches in the document, in one step that can be taken back. */
    fun replaceAllHits(new: String) {
        val s = search
        if (s.hits.isEmpty() || s.running) return
        longTask(R.string.busy_replacing, cancellable = true) {
            val which = if (s.more) (0 until pageCount).toList() else s.hits.map { it.page }.distinct()
            var from: Pair<PdfSession, Int>? = null
            var done = 0
            var all = 0
            var finished = false
            try {
                which.forEachIndexed { i, page ->
                    engine {
                        if (from == null) from = this to position
                        val hits = search(page, s.query, s.options)
                        all += hits.size
                        if (hits.isNotEmpty()) done += text.replaceFound(page, hits.map { it.quads }, s.query, new)
                    }
                    busy = busy?.let { Busy(it.label, (i + 1f) / which.size, it.cancel) }
                    yield()
                }
                finished = true
            } finally {
                withContext(NonCancellable) {
                    engine { from?.takeIf { it.first === this }?.let { joinSince(it.second) } }
                    if (done > 0) {
                        structureChanged()
                        refreshState()
                    }
                }
                // Told here too: it was stopped, but something has changed.
                if (!finished && done > 0) say(R.string.msg_replaced, done)
            }
            if (done == all) say(R.string.msg_replaced, done) else say(R.string.msg_replaced_some, done, all - done)
        }
    }

    fun endSearch() {
        searching?.cancel()
        search = SearchState(options = search.options)
    }

    // ---- Bookmarks ----------------------------------------------------------------------------

    fun toggleBookmark(page: Int) {
        val now = bookmarks
        setBookmarks(if (now.any { it.page == page }) now.filter { it.page != page } else now + Bookmark(page, ""))
    }

    fun renameBookmark(mark: Bookmark, title: String) = setBookmarks(bookmarks.map { if (it == mark) it.copy(title = title) else it })
    fun removeBookmark(mark: Bookmark) = setBookmarks(bookmarks - mark)

    private fun setBookmarks(list: List<Bookmark>) {
        val sorted = list.sortedBy(Bookmark::page)
        if (movedBookmarks != null) movedBookmarks = sorted else library.update(uri.toString(), title) { it.copy(bookmarks = sorted) }
    }

    /** What tells the pages apart wherever they go; empty until [readKeys] has been called. */
    var pageKeys by mutableStateOf<List<Int>>(emptyList())
        private set
    /** Bookmarks of deleted pages, for when the user takes that back. */
    private val bookmarksOfDeleted = HashMap<Int, Bookmark>()

    /** Needed before pages move for the first time; until then it can wait, as every page has to be looked up. */
    suspend fun readKeys() {
        if (pageKeys.isNotEmpty()) return
        val keys = engine { pageKeys() }.orEmpty()
        if (pageKeys.isEmpty()) pageKeys = keys
    }

    /** Bookmarks stay with their pages when these move. */
    private fun moveBookmarks(keys: List<Int>) {
        val old = pageKeys
        pageKeys = keys
        if (keys == old || old.isEmpty()) return
        val marks = bookmarks
        val back = bookmarksOfDeleted.keys.filter { it in keys }
        val places = keys.withIndex().associate { (i, key) -> key to i }
        val moved = marks.mapNotNull { mark ->
            val key = old.getOrNull(mark.page) ?: return@mapNotNull null
            places[key]?.let { mark.copy(page = it) } ?: null.also { bookmarksOfDeleted[key] = mark }
        } + back.map { bookmarksOfDeleted.remove(it)!!.copy(page = places.getValue(it)) }
        movedBookmarks = moved.sortedBy(Bookmark::page)
    }

    /** The changes are given up, and with them where the pages went. */
    private fun bringBookmarksBack() {
        movedBookmarks = null
        bookmarksOfDeleted.clear()
    }

    // ---- Pages --------------------------------------------------------------------------------

    fun rotatePages(which: Collection<Int>, degrees: Int) = edit { pages.rotate(which, degrees) }
    fun deletePages(which: Collection<Int>) = edit { pages.delete(which) }
    fun movePage(from: Int, to: Int) = edit { pages.move(from, to) }
    fun insertBlank(at: Int) = edit { pages.insertBlank(at) }
    fun duplicatePage(page: Int) = edit { pages.duplicate(page) }

    fun insertImages(at: Int, sources: List<Uri>) = longTask(R.string.busy_adding) {
        val file = files.newWorkFile("insert.pdf")
        try {
            readKeys()
            var missing = 0
            withContext(Dispatchers.IO) {
                PicturePdf(file.outputStream()).use { pdf ->
                    workAhead(sources, 2, { runCatching { Images.forPage(files.readBytes(it), Images.Quality.MEDIUM) }.getOrNull() }) { _, p -> if (p == null) missing++ else pdf.add(p) }
                    if (missing < sources.size) pdf.finish()
                }
            }
            if (missing < sources.size) {
                engine { pages.insertDocument(at, file) }
                structureChanged()
                refreshState()
            }
            if (missing > 0) say(R.string.msg_pictures_left_out, missing)
        } finally {
            file.delete()
        }
    }

    /** Puts the pages of another PDF in front of page [at]. */
    fun insertDocument(at: Int, source: Uri, sourcePassword: String? = null, onPassword: () -> Unit) = longTask(R.string.busy_adding) {
        val file = files.newWorkFile("insert.pdf")
        try {
            readKeys()
            withContext(Dispatchers.IO) { files.copy(source, file) }
            val n = engine { pages.insertDocument(at, file, sourcePassword) }
            structureChanged()
            refreshState()
            say(R.string.msg_pages_added, n ?: 0)
        } catch (_: PasswordRequiredException) {
            onPassword()
        } finally {
            file.delete()
        }
    }

    /** Adds other PDFs at the end, one after the other. */
    fun append(sources: List<Uri>) = longTask(R.string.busy_adding) {
        readKeys()
        var added = 0
        val locked = ArrayList<String>()
        val bad = ArrayList<String>()
        val from = engine { position } ?: 0
        for (source in sources) {
            val file = files.newWorkFile("insert.pdf")
            try {
                withContext(Dispatchers.IO) { files.copy(source, file) }
                added += engine { pages.insertDocument(this.pageCount, file) } ?: 0
            } catch (_: PasswordRequiredException) {
                locked += withContext(Dispatchers.IO) { files.displayName(source) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                bad += withContext(Dispatchers.IO) { files.displayName(source) }
            } finally {
                file.delete()
            }
        }
        if (added > 0) {
            engine { joinSince(from) }
            structureChanged()
            refreshState()
        }
        if (added > 0) say(R.string.msg_pages_added, added)
        if (locked.isNotEmpty()) say(R.string.msg_merge_locked, locked.joinToString())
        if (bad.isNotEmpty()) say(R.string.msg_merge_failed, bad.joinToString())
    }

    /** Documents that were made of this one and are in the list now. [before] and [after] are bytes, when it is about them. */
    class Made(val files: List<File>, val before: Long = 0, val after: Long = 0)

    var made by mutableStateOf<Made?>(null)

    /** The document as it is now in a file of its own, which others can work on. */
    private suspend fun copyTo(file: File) {
        showWritten()
        // Saving leaves the file that was opened as it is, so that alone does not tell what the document is like now.
        if (engine { isDirty || position > 0 } == true) writeTo(file) else withContext(Engine.dispatcher) { workFile.copyTo(file, overwrite = true) }
    }

    /** Runs [work], which makes new documents and tells each. They go into the list only when all are there. */
    private fun making(@StringRes label: Int, work: suspend (whole: File, tell: (File) -> Unit) -> Made?) = longTask(label, cancellable = true) {
        val whole = files.newWorkFile("whole.pdf")
        val new = ArrayList<File>()
        var done = false
        try {
            copyTo(whole)
            made = work(whole) { new += it }?.also { m ->
                m.files.asReversed().forEach { library.update(it.toUri().toString(), it.name) }
                done = true
            }
        } finally {
            whole.delete()
            if (!done) new.forEach(File::delete)
        }
    }

    private suspend fun progress(share: Float) {
        busy = busy?.let { Busy(it.label, share, it.cancel) }
        yield()
    }

    private val name get() = title.substringBeforeLast('.')

    fun split(parts: List<IntRange>) = making(R.string.busy_splitting) { whole, tell ->
        Made(parts.mapIndexed { i, part ->
            progress(i.toFloat() / parts.size)
            val file = withContext(Dispatchers.IO) { files.newOwnFile("$name (${PageParts.name(part)}).pdf") }
            tell(file)
            withContext(Engine.dispatcher) { DocumentSaver.take(whole, password, part.toList(), file) }
            file
        })
    }

    /** Writes a smaller copy. The document itself stays as it is. */
    fun shrink(how: Shrink) = making(R.string.busy_shrinking) { whole, tell ->
        val shrinker = withContext(Engine.dispatcher) { Shrinker(whole, password, how) }
        try {
            val steps = shrinker.pageCount * PAGE_PART + shrinker.pictureCount
            for (page in 0 until shrinker.pageCount) {
                withContext(Engine.dispatcher) { shrinker.look(page) }
                progress(page * PAGE_PART / steps)
            }
            for (i in 0 until shrinker.pictureCount) {
                withContext(Engine.dispatcher) { shrinker.shrink(i) }
                progress((shrinker.pageCount * PAGE_PART + i) / steps)
            }
            val file = withContext(Dispatchers.IO) { files.newOwnFile("$name (${files.word(R.string.small)}).pdf") }
            tell(file)
            withContext(Engine.dispatcher) { shrinker.save(file) }
            val before = whole.length()
            if (file.length() < before * 0.95f) Made(listOf(file), before, file.length()) else null.also { say(R.string.msg_small_already) }
        } finally {
            withContext(NonCancellable + Engine.dispatcher) { shrinker.close() }
        }
    }

    fun extractPages(which: List<Int>, to: Uri) = longTask(R.string.busy_saving) {
        val file = files.newWorkFile("extract.pdf")
        val whole = files.newWorkFile("whole.pdf")
        try {
            // Signed and protected documents cannot go on after being written, so a copy is taken apart instead.
            if (engine { saver.keepsHistory } == true) {
                engine { saver.extract(which, file) }
            } else {
                copyTo(whole)
                withContext(Engine.dispatcher) { PdfSession.open(whole, password, fonts).use { it.saver.extract(which, file) } }
            }
            withContext(Dispatchers.IO) { files.write(file, to) }
            say(R.string.msg_saved)
        } finally {
            file.delete()
            whole.delete()
        }
    }

    // ---- Long tasks ---------------------------------------------------------------------------

    /** @param measured whether it is known how much of it is done */
    private fun longTask(@StringRes label: Int, cancellable: Boolean = false, measured: Boolean = cancellable, block: suspend () -> Unit) {
        if (busy != null) return
        busy = Busy(label, null, null)
        val job = scope.launch {
            try {
                attempt { block() }
            } finally {
                busy = null
            }
        }
        if (cancellable && job.isActive) busy = Busy(label, if (measured) 0f else null, job::cancel)
    }

    /** Makes a Word document out of this one and hands it to [then], which owns it from there on. */
    fun toWord(then: (File) -> Unit) = longTask(R.string.busy_word, cancellable = true) {
        val folder = files.newWorkFile("pictures")
        WordExport(folder, slides = isSlides).use { export ->
            for (page in 0 until pageCount) {
                engine { export.add(this, page) }
                busy = busy?.let { Busy(it.label, (page + 1f) / pageCount, it.cancel) }
                yield()
            }
            if (export.letters == 0) return@longTask say(R.string.word_no_text)
            val file = files.newWorkFile("x.docx")
            withContext(Dispatchers.IO) { file.outputStream().use { export.write(it, title) } }
            then(file)
        }
    }

    fun recognizeText(ocr: Ocr, which: List<Int>) = longTask(R.string.busy_ocr, cancellable = true) {
        val todo = which.filter { engine { hasText(it) } == false }
        if (todo.isEmpty()) return@longTask say(R.string.msg_already_text)
        var words = 0
        val layers = LinkedHashMap<Int, List<OcrWord>>()
        try {
            todo.forEachIndexed { i, page ->
                val size = pageSizes[page]
                val scale = minOf(300f / 72f, 4000f / maxOf(size.width, size.height))
                val image = engine { PageRenderer.draw(this, page, size, scale) } ?: return@forEachIndexed
                layers[page] = try {
                    ocr.read(image, scale)
                } finally {
                    image.recycle()
                }
                words += layers.getValue(page).size
                busy = busy?.let { Busy(it.label, (i + 1f) / todo.size, it.cancel) }
                yield()
            }
        } finally {
            // Whatever has been read before a cancel is kept.
            withContext(NonCancellable) {
                ocr.rest()
                if (words > 0) {
                    engine { pages.addTextLayer(layers) }
                    structureChanged()
                    refreshState()
                }
            }
        }
        say(R.string.msg_ocr_done, words)
    }

    // ---- Saving -------------------------------------------------------------------------------

    /** A PDF is never written over the Word document it was made from. */
    fun canSaveInPlace() = isPdf && word == null && files.canWrite(uri)

    /**
     * Writes the document as it is now, with unsaved changes, to a private file. When the engine cannot go on with
     * the old document after that, it goes on with the file just written, before anything else can be changed.
     * @return the state of the document that the file has
     */
    private suspend fun writeTo(file: File, quick: Boolean = false): Long {
        if (!isPdf) {
            withContext(Dispatchers.IO) { workFile.copyTo(file, overwrite = true) }
            return 0
        }
        val state = withContext(Engine.dispatcher) {
            val old = session ?: throw IOException("Closed")
            if (quick) old.saver.snapshot(file) else old.saver.save(file)
            if (!old.saver.needsReopen) return@withContext old.saver.state
            goOnWith(file, password)
            null
        }
        if (state != null) return state
        unsavedBase = isDirty
        pageKeys = engine { pageKeys() }.orEmpty()
        bookmarksOfDeleted.clear()
        everythingChanged()
        // The history of the old session is gone.
        refreshState()
        // The file has the new session as it began, whatever has been done to it since.
        return 0
    }

    /** Opens a copy of [file] in place of the open document. Call on the engine thread. */
    private fun goOnWith(file: File, password: String?) {
        val next = files.newWorkFile(title)
        val opened = try {
            file.copyTo(next, overwrite = true)
            PdfSession.open(next, password, fonts)
        } catch (e: Throwable) {
            next.delete()
            throw e
        }
        opened.annotations.author = settings.author
        session?.close()
        session = opened
        workFile.delete()
        workFile = next
    }

    /** Like [writeTo], but with another protection. The open document keeps the one it has. */
    private suspend fun writeProtected(file: File, encryption: Encryption) {
        val plain = files.newWorkFile(title)
        try {
            writeTo(plain)
            withContext(Engine.dispatcher) { PdfSession.open(plain, password, fonts).use { it.saver.save(file, encryption) } }
        } finally {
            plain.delete()
        }
    }

    fun save(to: Uri = uri, encryption: Encryption = Encryption.Keep, then: () -> Unit = {}) = longTask(R.string.busy_saving) {
        finishPolygon()
        showWritten()
        val file = files.newWorkFile(title)
        try {
            val state = if (encryption == Encryption.Keep) writeTo(file) else 0L.also { writeProtected(file, encryption) }
            withContext(Dispatchers.IO) { files.write(file, to) }
            if (encryption != Encryption.Keep) {
                // The open document still has the old protection: go on with the new file.
                val new = (encryption as? Encryption.Password)?.value
                withContext(Engine.dispatcher) { goOnWith(file, new) }
                password = new
                unsavedBase = false
                moveTo(to)
                // They were known by numbers that the pages of the new file no longer have.
                bookmarksOfDeleted.clear()
                loaded(viewport.position())
            } else {
                engine { saver.markSaved(state) }
                unsavedBase = false
                moveTo(to)
                refreshState()
            }
            say(R.string.msg_saved)
            storeThumbnail()
            onSaved()
            then()
        } finally {
            file.delete()
        }
    }

    private fun moveTo(to: Uri) {
        val marks = bookmarks
        if (to != uri) {
            // The old file stays as it was.
            bringBookmarksBack()
            word?.delete()
            word = null
            uri = to
            title = files.displayName(to)
        }
        movedBookmarks = null
        setBookmarks(marks)
        remember()
    }

    /** A copy on its way to another app or to the printer. */
    class Outgoing(val file: File, val print: Boolean)

    /** Waits for the screen. Kept here, because the screen goes when the phone is turned. */
    var outgoing by mutableStateOf<Outgoing?>(null)

    fun send(print: Boolean) = longTask(R.string.busy_saving) {
        outgoing = sharedCopy(withoutPassword = print)?.let { Outgoing(it, print) }
    }

    /** A copy with all changes that other apps can read, or null when it failed. A protected document goes on with the file written here. */
    suspend fun sharedCopy(withoutPassword: Boolean = false): File? = attempt {
        showWritten()
        val source = word
        if (source != null && !isDirty && !withoutPassword) return@attempt withContext(Dispatchers.IO) {
            files.shareFile(title).also { if (Names.extension(title).let { e -> e == "doc" || e in OLD_SLIDES }) files.copy(uri, it) else source.copyTo(it) }
        }
        // What is printed goes to no other app, so a copy without its password is gone at the next start at the latest.
        if (withoutPassword) files.newWorkFile("x.pdf").also { if (isEncrypted) writeProtected(it, Encryption.Remove) else copyTo(it) }
        else files.shareFile(if (source != null) title.substringBeforeLast('.') + ".pdf" else title).also { copyTo(it) }
    }

    /** The session and its state that the last snapshot has. */
    private var kept: Pair<PdfSession, Long>? = null

    private var keptAt = SystemClock.elapsedRealtime()
    private var seen: Long? = null

    /** Whether now is a moment to keep unsaved work safe without anybody noticing. Asked every few seconds. */
    suspend fun wantsKeeping(): Boolean {
        if (!isDirty || !isPdf || phase != Phase.Ready || busy != null || textEdit != null || workFile.length() > KEEP_UP_TO) return false
        // Where writing ends the history, only leaving the app is worth that.
        val now = engine { if (saver.keepsHistory) this to saver.state else null } ?: return false
        val rests = now.second == seen
        seen = now.second
        if (!rests || now == kept || SystemClock.elapsedRealtime() - keptAt < KEEP_EVERY) return false
        keptAt = SystemClock.elapsedRealtime()
        return true
    }

    /** Keeps unsaved work safe when the system ends the app in the background. */
    suspend fun snapshot(file: File): Boolean {
        showWritten()
        if (!isDirty || !isPdf) return false
        // Writing the same again would end the history of a protected or signed document for nothing.
        if (kept != null && file.exists() && engine { this to saver.state } == kept) return true
        val part = File(file.path + ".part")
        return runCatching {
            val state = writeTo(part, quick = true)
            part.renameTo(file).also { done -> if (done) kept = engine { this to state } }
        }.getOrDefault(false).also { part.delete() }
    }

    // ---- Reading out data ---------------------------------------------------------------------

    suspend fun info(): DocumentInfo? = attempt { engine { info() } }
    fun setInfo(title: String, author: String, subject: String, keywords: String) = edit(currentPage) { setInfo(title, author, subject, keywords) }
    /** Guesses whether an AI made this document, by its file when that is one of Office, and by what it says in all others. */
    suspend fun checkAi(): AiCheck.Result {
        val office = word?.let { f -> withContext(Dispatchers.IO) { runCatching { AiCheck.facts(f) }.getOrNull() } }
        val facts = office?.takeIf { it.text.isNotBlank() || it.about.isNotEmpty() } ?: run {
            val text = StringBuilder()
            for (page in 0 until minOf(pageCount, AI_PAGES)) text.append(plainText(page)).append('\n')
            info()?.let { AiCheck.facts(it, text.toString()) } ?: AiCheck.Facts(text.toString())
        }
        return withContext(Dispatchers.Default) { AiCheck.judge(facts) }
    }
    suspend fun plainText(page: Int): String = attempt { engine { plainText(page) } }.orEmpty()

    // ---- Reading aloud ------------------------------------------------------------------------

    var spoken by mutableStateOf<Spoken?>(null)
        private set
    /** Whoever moves the page while it is read aloud is not taken back, until what is read can be seen again. */
    var looksElsewhere = false
    private var marking: Job? = null

    /** For [Speech]: reads this document and shows on the page what it says. */
    val aloud = object : Speech.Source {
        /** The page that is read, as it was when its text was taken. */
        private var taken = -1

        override suspend fun textOf(page: Int): String {
            taken = revision(page)
            return attempt { engine { pageText(page).text } }.orEmpty()
        }

        override suspend fun beginOf(page: Int): Int {
            looksElsewhere = false
            val box = viewport.visibleBoxes().firstOrNull { it.page == page } ?: return 0
            val top = viewport.toPage(box, viewport.width / 2f, viewport.upper).y
            return if (top <= box.crop.y0) 0 else engine { pageText(page).placeBelow(top) } ?: 0
        }

        override fun show(said: Speech.Said?) {
            marking?.cancel()
            if (said == null) {
                spoken = null
                return
            }
            marking = scope.launch {
                val now = taken
                val next = engine { pageText(said.page).run { Spoken(said.page, now, areasOfText(said.sentence), said.word?.let(::areasOfText).orEmpty()) } }
                // After a change on the page the places are others.
                spoken = next?.takeIf { it.sentence.isNotEmpty() && revision(it.page) == now }
                spoken?.let(::follow)
            }
        }

        override fun fail() = say(R.string.msg_no_speech)
    }

    /** Keeps what is read in sight. */
    private fun follow(s: Spoken) {
        val area = s.sentence.map { it.bounds }.reduce(PRect::union)
        val first = (s.word.firstOrNull() ?: s.sentence.first()).bounds
        val px = viewport.scale * (viewport.visibleBoxes().firstOrNull { it.page == s.page } ?: return goToSpoken(s.page, first)).factor
        // Of a line that is wider than the screen only its beginning has to be seen.
        val start = PRect(first.x0, first.y0, minOf(first.x1, first.x0 + viewport.width / px / 3), first.y1)
        // A sentence comes into view as a whole, unless it is very long.
        val isShort = s.word.isEmpty() && area.height * px < (viewport.lower - viewport.upper) * 0.6f
        val target = if (isShort) PRect(start.x0, area.y0, start.x1, area.y1) else start
        if (viewport.isVisible(s.page, target)) looksElsewhere = false else goToSpoken(s.page, target)
    }

    private fun goToSpoken(page: Int, target: PRect) {
        if (!looksElsewhere) goTo(page, target, jump = false)
    }
    suspend fun contentOf(a: AttachmentInfo): ByteArray? = attempt { engine { attachmentBytes(a.key) } }

    fun setLayer(layer: LayerInfo, visible: Boolean) {
        scope.launch {
            engine { setLayerVisible(layer.index, visible) }
            layers = engine { layers() }.orEmpty()
            epoch++
            renderer.refresh()
        }
    }

    fun exportText(to: Uri) = longTask(R.string.busy_saving) {
        val file = files.newWorkFile("text.txt")
        try {
            file.bufferedWriter().use { out ->
                for (p in 0 until pageCount) {
                    if (p > 0) out.write("\n\u000C")
                    out.write(engine { plainText(p) }.orEmpty())
                }
            }
            withContext(Dispatchers.IO) { files.write(file, to) }
            say(R.string.msg_saved)
        } finally {
            file.delete()
        }
    }

    fun exportImage(page: Int, to: Uri) = longTask(R.string.busy_saving) {
        val size = pageSizes[page]
        val image = engine { PageRenderer.draw(this, page, size, minOf(300f / 72f, 5000f / maxOf(size.width, size.height))) } ?: return@longTask
        val file = files.newWorkFile("page.png")
        try {
            val done = withContext(Dispatchers.IO) {
                file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.also { if (it) files.write(file, to) }
            }
            if (done) say(R.string.msg_saved) else say(R.string.msg_failed, title)
        } finally {
            image.recycle()
            file.delete()
        }
    }

    /** One page fitted into a box of [width] x [height] px, for the presentation. */
    suspend fun slide(page: Int, width: Int, height: Int): Bitmap? {
        val size = pageSizes.getOrNull(page) ?: return null
        return engine { PageRenderer.draw(this, page, size, minOf(width / size.width, height / size.height)) }
    }

    private companion object {
        /** What looking at a page takes, compared with writing a picture anew. */
        const val PAGE_PART = 0.1f
        /** Unsaved work is kept safe at most this often, in milliseconds, and by itself only up to this many bytes. */
        const val KEEP_EVERY = 45_000L
        const val KEEP_UP_TO = 30L * 1024 * 1024
        /** Milliseconds from the last letter until the page shows it. */
        const val SHORT_PAUSE = 200L
        const val LONG_PAUSE = 900L
        const val THUMB_WIDTH = 360
        /** So many pages are enough to tell who has written them. */
        const val AI_PAGES = 60
        /** Pixels. */
        const val MAX_PICTURE = 3_000_000f
        /** So many pages keep their letters ready. */
        const val TEXTS = 6
        /** So many pages before and after the first one shown are looked at before it appears. */
        const val NEAR = 6
        /** One letter stands in a thick book hundreds of thousands of times. */
        const val MAX_HITS = 10_000
        /** Letters of a new formula, in points. */
        const val FORMULA_SIZE = 16f
    }
}
