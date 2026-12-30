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
import androidx.compose.ui.graphics.asAndroidBitmap
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.AiCheck
import az.odlaryurdu.fdp.data.Bookmark
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.DocumentFiles
import az.odlaryurdu.fdp.data.Library
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.AttachmentInfo
import az.odlaryurdu.fdp.engine.DocumentInfo
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.FieldKind
import az.odlaryurdu.fdp.engine.FormField
import az.odlaryurdu.fdp.engine.LayerInfo
import az.odlaryurdu.fdp.engine.LinkTarget
import az.odlaryurdu.fdp.engine.NoRoomException
import az.odlaryurdu.fdp.engine.OutlineNode
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.PageLink
import az.odlaryurdu.fdp.engine.word.NotesDocument
import az.odlaryurdu.fdp.engine.PasswordRequiredException
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.SignatureInfo
import az.odlaryurdu.fdp.engine.UnsupportedGlyphException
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** Interactive things on a page, read after it has been drawn. */
class PageInfo(val links: List<PageLink>, val fields: List<FormField>)

/**
 * One open document: what the screens show of it and how it is changed. It is empty until [open] is called.
 *
 * What can be done with it is in parts of their own, such as [finder]. They work through this class, which alone knows
 * the file, runs what is asked of the engine and brings the screen up to date after a change.
 */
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
    internal val library: Library,
    val files: DocumentFiles,
    internal val fonts: BundledFonts,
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

    internal val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    /** Touched on the engine thread only. */
    private var session: PdfSession? = null
    internal var password: String? = null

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

    // ---- Parts --------------------------------------------------------------------------------

    val letters = PageLetters(this)
    val writing = PageWriting(this)
    val marks = Marks(this)
    val finder = Finder(this)
    val aloud = ReadAloud(this)
    val pages = Pages(this)
    val copies = Copies(this)
    val bookmarks = Bookmarks(this, library, movedBookmarks)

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

    var openField by mutableStateOf<FormField?>(null)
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

    /** Name of the running long task and its progress from 0 to 1, or null. */
    var busy by mutableStateOf<Busy?>(null)
        private set

    class Busy(@param:StringRes val label: Int, val progress: Float?, val cancel: (() -> Unit)?)

    val currentPage by derivedStateOf { viewport.currentPage }

    init {
        renderer.afterVisible = { page ->
            engine { PageInfo(runCatching { links(page) }.getOrDefault(emptyList()), if (isPdf) runCatching { forms.fields(page) }.getOrDefault(emptyList()) else emptyList()) }
                ?.let { pageInfo[page] = it }
            marks.drawn(page)
        }
        renderer.lacksText = letters::lacksText
        renderer.readText = { letters.textOf(it) }
    }

    // ---- Opening and closing ------------------------------------------------------------------

    /** Runs [block] on the engine thread. Returns null when the document is gone. */
    internal suspend fun <T> engine(block: PdfSession.() -> T): T? = withContext(Engine.dispatcher) { session?.block() }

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
            bookmarks.bringBack()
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
        bookmarks.bringBack()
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
        writing.finishText()
        marks.choose(Tool.VIEW)
        finder.endSearch()
        letters.forget()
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
            aloud.looksElsewhere = true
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
    internal fun <T> edit(page: Int? = null, too: Int? = null, after: (T) -> Unit = {}, block: PdfSession.() -> T) {
        scope.launch {
            if (page == null) readKeys()
            val result = attempt { engine(block) }
            if (result == null) {
                marks.notAdded(page)
                return@launch
            }
            if (page == null) structureChanged() else resized(page)
            showChanged(listOfNotNull(page, too))
            after(result)
        }
    }

    internal suspend fun showChanged(pages: List<Int>) {
        for (p in pages) pageRevisions[p] = (pageRevisions[p] ?: 0) + 1
        refreshState()
        renderer.refresh()
    }

    internal inline fun <T> attempt(onProblem: (Message) -> Unit = { messages.trySend(it) }, block: () -> T): T? = try {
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

    internal suspend fun refreshState() {
        engine { Triple(canUndo, canRedo, isDirty) }?.let {
            canUndo = it.first
            canRedo = it.second
            isDirty = it.third || unsavedBase
        }
        // All pages are back in the places that they have in the file.
        if (!isDirty) bookmarks.settle()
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
        letters.selection = null
        marks.letGo()
        writing.textEdit = null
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

    internal suspend fun structureChanged() {
        sizing?.cancel()
        val (sizes, keys) = engine { pageSizes() to pageKeys() } ?: return
        everythingChanged()
        bookmarks.follow(pageKeys, keys)
        pageKeys = keys
        // Other pages may stand in the same places now, with other margins to trim.
        printedOf = null
        if (sizes != pageSizes || settings.trimMargins) {
            pageSizes = sizes
            relayout(viewport.position().let { it.copy(page = it.page.coerceAtMost(sizes.lastIndex)) })
        }
        finder.searchAgain()
        loadingExtras?.cancel()
        loadingExtras = scope.launch { loadExtras() }
    }

    /** Lists that come after the first page. */
    private var loadingExtras: Job? = null

    /** The text of [page] has changed, and with it perhaps its height. */
    internal suspend fun written(page: Int) {
        resized(page)
        pageInfo.remove(page)
        pageRevisions[page] = (pageRevisions[page] ?: 0) + 1
        refreshState()
        renderer.refresh()
    }

    fun undo() {
        // What is being written is the last change, even while the page does not show it yet.
        if (writing.textEdit?.let { it.wanted != it.original } == true) writing.cancelText() else step { undo() }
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
                finder.searchAgain()
            }
            refreshState()
            renderer.refresh()
        }
    }

    // ---- Tapping the page ---------------------------------------------------------------------

    /**
     * Handles a tap in viewing mode. [slop] is the finger's size in points. Calls [onNothing] when
     * nothing is there, and [onLink] for links that leave the document.
     */
    fun tap(page: Int, at: PPoint, slop: Float, onLink: (String) -> Unit, onNothing: () -> Unit) {
        if (letters.selection != null) {
            letters.clearSelection()
            return
        }
        val info = pageInfo[page]
        info?.fields?.firstOrNull { it.rect.inset(-2f).contains(at) && it.kind != FieldKind.BUTTON }?.let { f ->
            if (canFill && !f.readOnly) {
                marks.selectedAnnot = null
                if (f.kind == FieldKind.CHECKBOX || f.kind == FieldKind.RADIO) edit(page, after = ::fieldsChanged) { forms.toggle(f) } else openField = f
                return
            }
        }
        scope.launch {
            val hit = if (canAnnotate) engine { annotations.hitTest(page, at, slop) } else null
            val link = info?.links?.filter { it.rect.inset(-slop / 2).contains(at) }?.minByOrNull { it.rect.width * it.rect.height }
            when {
                hit != null && hit.kind != AnnotKind.OTHER -> {
                    marks.carried = null
                    marks.selectedAnnot = hit
                }
                marks.selectedAnnot != null -> marks.selectedAnnot = null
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

    // ---- Pages --------------------------------------------------------------------------------

    /** What tells the pages apart wherever they go; empty until [readKeys] has been called. */
    var pageKeys by mutableStateOf<List<Int>>(emptyList())
        private set
    /** Needed before pages move for the first time; until then it can wait, as every page has to be looked up. */
    suspend fun readKeys() {
        if (pageKeys.isNotEmpty()) return
        val keys = engine { pageKeys() }.orEmpty()
        if (pageKeys.isEmpty()) pageKeys = keys
    }

    /** The document as it is now in a file of its own, which others can work on. */
    internal suspend fun copyTo(file: File) {
        writing.showWritten()
        // Saving leaves the file that was opened as it is, so that alone does not tell what the document is like now.
        if (engine { isDirty || position > 0 } == true) writeTo(file) else withContext(Engine.dispatcher) { workFile.copyTo(file, overwrite = true) }
    }

    // ---- Long tasks ---------------------------------------------------------------------------

    /** Tells how much of the task that is running is done, from 0 to 1, and lets others get their turn. */
    internal suspend fun progress(share: Float) {
        busy = busy?.let { Busy(it.label, share, it.cancel) }
        yield()
    }

    /** @param measured whether it is known how much of it is done */
    internal fun longTask(@StringRes label: Int, cancellable: Boolean = false, measured: Boolean = cancellable, block: suspend () -> Unit) {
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
        bookmarks.forgetDeleted()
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
        marks.finishPolygon()
        writing.showWritten()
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
                bookmarks.forgetDeleted()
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
        val marks = bookmarks.list
        if (to != uri) {
            // The old file stays as it was.
            bookmarks.bringBack()
            word?.delete()
            word = null
            uri = to
            title = files.displayName(to)
        }
        bookmarks.settle(marks)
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
        writing.showWritten()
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
        if (!isDirty || !isPdf || phase != Phase.Ready || busy != null || writing.textEdit != null || workFile.length() > KEEP_UP_TO) return false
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
        writing.showWritten()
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

    suspend fun contentOf(a: AttachmentInfo): ByteArray? = attempt { engine { attachmentBytes(a.key) } }

    fun setLayer(layer: LayerInfo, visible: Boolean) {
        scope.launch {
            engine { setLayerVisible(layer.index, visible) }
            layers = engine { layers() }.orEmpty()
            epoch++
            renderer.refresh()
        }
    }

    /** One page fitted into a box of [width] x [height] px, for the presentation. */
    suspend fun slide(page: Int, width: Int, height: Int): Bitmap? {
        val size = pageSizes.getOrNull(page) ?: return null
        return engine { PageRenderer.draw(this, page, size, minOf(width / size.width, height / size.height)) }
    }

    private companion object {
        /** Unsaved work is kept safe at most this often, in milliseconds, and by itself only up to this many bytes. */
        const val KEEP_EVERY = 45_000L
        const val KEEP_UP_TO = 30L * 1024 * 1024
        const val THUMB_WIDTH = 360
        /** So many pages are enough to tell who has written them. */
        const val AI_PAGES = 60
        /** So many pages before and after the first one shown are looked at before it appears. */
        const val NEAR = 6
    }
}
