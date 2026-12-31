package az.odlaryurdu.fdp.table

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.createBitmap
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.SearchOptions
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.SearchState
import az.odlaryurdu.fdp.ui.CanvasPen
import az.odlaryurdu.fdp.ui.GridColours
import az.odlaryurdu.fdp.ui.GridFonts
import az.odlaryurdu.fdp.ui.GridPainter
import az.odlaryurdu.fdp.ui.Searching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

/** An open workbook. It outlives the screen that shows it. */
@Stable
class TableModel(val book: Book, val scope: CoroutineScope, val fonts: GridFonts, private val density: Float) : Searching {
    sealed interface Page {
        data object Loading : Page
        class Failed(@param:StringRes val reason: Int) : Page
        class Ready(val view: SheetView) : Page
    }

    val painter = GridPainter(fonts, scope)
    private val pages = mutableStateMapOf<Int, Page>()
    private val loading = HashMap<Int, Deferred<SheetView?>>()
    var tab by mutableIntStateOf(book.active)
        private set
    val page: Page get() = pages[tab] ?: Page.Loading
    val view: SheetView? get() = (page as? Page.Ready)?.view

    /** The chart or picture that has the screen for itself. */
    var opened by mutableStateOf<Drawing?>(null)

    init { load(tab) }

    fun show(tab: Int) {
        if (tab !in book.tabs.indices) return
        this.tab = tab
        load(tab)
    }

    /** One sheet is read once, whoever asks for it. */
    private fun load(tab: Int): Deferred<SheetView?> = loading.getOrPut(tab) {
        scope.async {
            try {
                suspend fun view(isWhole: Boolean, read: () -> Sheet?) = withContext(Dispatchers.IO) {
                    read()?.let { sheet ->
                        fonts.prepare(sheet.looks)
                        SheetView(sheet, NumberFormats(Locale.getDefault(), sheet.since1904), density, isWhole)
                    }
                }
                val early = view(isWhole = false) { book.glance(tab) }?.also { pages[tab] = Page.Ready(it) }
                view(isWhole = true) { book.load(tab) }!!.also { v ->
                    early?.let(v::follow)
                    pages[tab] = Page.Ready(v)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e !is Exception && e !is OutOfMemoryError) throw e
                pages[tab] = Page.Failed(Message.of(e, R.string.msg_damaged).text)
                null
            }
        }
    }

    suspend fun first(): SheetView? = load(book.active).await()

    /** The upper left corner of the sheet, for the list of documents. */
    fun picture(of: SheetView, width: Int): Bitmap {
        val picture = createBitmap(width, width * 297 / 210)
        val chart = of.sheet.drawings.firstOrNull()?.takeIf { of.sheet.isChart }
        if (chart != null) {
            val scale = width / 460f
            Canvas(picture).run { drawColor(-1); scale(scale, scale); chart.draw(CanvasPen(this, fonts, scale), 460f, 300f, of.formats) }
            return picture
        }
        val small = SheetView(of.sheet, of.formats, width / 460f)
        small.resize(picture.width.toFloat(), picture.height.toFloat())
        GridPainter(fonts).draw(Canvas(picture), picture.width.toFloat(), picture.height.toFloat(), small, GridColours.LIGHT)
        return picture
    }

    // ---- Searching ----------------------------------------------------------------------------

    class Hit(val tab: Int, val row: Int, val column: Int)

    override var state by mutableStateOf(SearchState())
        private set
    var hits by mutableStateOf<List<Hit>>(emptyList())
        private set
    override val count get() = hits.size
    override val canReplace get() = false
    private var searching: Job? = null

    /** Through all sheets, beginning with the one on the screen. */
    override fun find(query: String, options: SearchOptions) {
        searching?.cancel()
        hits = emptyList()
        state = SearchState(query, options, running = query.isNotBlank())
        if (query.isBlank()) return
        searching = scope.launch {
            val found = ArrayList<Hit>()
            val order = book.tabs.indices.let { all -> all.drop(tab) + all.take(tab) }
            for (t in order) {
                val view = load(t).await() ?: continue
                found += withContext(Dispatchers.Default) { search(view, t, query, options, MOST_HITS - found.size) { ensureActive() } }
                hits = found.toList()
                if (state.current < 0 && found.isNotEmpty()) {
                    // The first one from the chosen cell on.
                    val from = view.choice
                    val at = if (t != tab || from == null) 0 else found.indexOfFirst { it.row > from.row || it.row == from.row && it.column >= from.column }.coerceAtLeast(0)
                    state = state.copy(current = at)
                    go(0)
                }
                if (found.size >= MOST_HITS) break
            }
            state = state.copy(running = false, more = found.size >= MOST_HITS)
        }
    }

    override fun go(step: Int) {
        if (hits.isEmpty()) return
        val at = (state.current + step).mod(hits.size)
        state = state.copy(current = at)
        val hit = hits[at]
        show(hit.tab)
        view?.run {
            choose(hit.row, hit.column)
            wanted = hit.row to hit.column
        }
    }

    val hit: Hit? get() = hits.getOrNull(state.current)

    fun endSearch() {
        searching?.cancel()
        hits = emptyList()
        state = SearchState(options = state.options)
    }

    override fun replace(new: String) = Unit
    override fun replaceAll(new: String) = Unit

    companion object {
        private const val MOST_HITS = 5000

        /** @param check called now and then */
        fun search(view: SheetView, tab: Int, query: String, options: SearchOptions, most: Int, check: () -> Unit = {}): List<Hit> {
            val wanted = plain(query, options)
            val found = ArrayList<Hit>()
            for ((i, row) in view.sheet.rows.withIndex()) {
                if (i % 256 == 0) check()
                if (row.hidden) continue
                for ((k, cell) in row.cells.withIndex()) {
                    if (cell.value == null) continue
                    val text = plain(view.text(cell, row.number, row.columns[k]), options)
                    var at = text.indexOf(wanted)
                    if (options.wholeWord) while (at >= 0 && (text.getOrNull(at - 1)?.isLetterOrDigit() == true || text.getOrNull(at + wanted.length)?.isLetterOrDigit() == true)) at = text.indexOf(wanted, at + 1)
                    if (at >= 0) found += Hit(tab, row.number, row.columns[k])
                    if (found.size >= most) return found
                }
            }
            return found
        }

        private val MARKS = Regex("\\p{Mn}+")

        fun plain(text: String, options: SearchOptions): String {
            var t = text
            // A capital İ gets two signs when it is made small.
            if (!options.matchCase) t = t.replace('İ', 'i').lowercase(Locale.ROOT)
            if (options.ignoreDiacritics && t.any { it.code > 127 }) t = Normalizer.normalize(t, Normalizer.Form.NFD).replace(MARKS, "").replace('ı', 'i').replace('ə', 'e').replace('Ə', 'E')
            return t
        }
    }
}
