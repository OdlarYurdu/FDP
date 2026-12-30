package az.odlaryurdu.fdp.reader

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.engine.SearchHit
import az.odlaryurdu.fdp.engine.SearchOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/** Looks for text in the document and puts other text in its place. */
@Stable
class Finder(private val doc: ReaderModel) {
    var search by mutableStateOf(SearchState())
        private set

    private var searching: Job? = null

    /** What was found stands somewhere else once pages or their text have changed. The page on the screen stays. */
    fun searchAgain() {
        if (search.query.isNotBlank()) find(search.query, search.options, jump = false)
    }

    /** @param jump whether to go to the first match from the current page on */
    fun find(query: String, options: SearchOptions = search.options, jump: Boolean = true) {
        searching?.cancel()
        search = SearchState(query, options, running = query.isNotBlank())
        if (query.isBlank()) return
        val start = doc.currentPage
        searching = doc.scope.launch {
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
            for (page in (start until doc.pageCount) + (0 until start)) {
                val found = try {
                    doc.engine { search(page, query, options) }.orEmpty()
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
    val isHitVisible get() = search.hits.getOrNull(search.current)?.let { doc.viewport.isVisible(it.page, it.quads.first().bounds) } == true

    fun showHit(index: Int, jump: Boolean = false) {
        val hit = search.hits.getOrNull(index) ?: return
        search = search.copy(current = index)
        val target = hit.quads.first().bounds
        if (!doc.viewport.isVisible(hit.page, target)) doc.goTo(hit.page, target, jump)
    }

    // ---- Replacing ----------------------------------------------------------------------------

    private var replacing: Job? = null

    /** Puts [new] in the place of the match that is shown, and goes on to the next one. */
    fun replaceHit(new: String) {
        val s = search
        val hit = s.hits.getOrNull(s.current) ?: return
        if (s.running || replacing?.isActive == true) return
        replacing = doc.scope.launch {
            val done = doc.attempt { doc.engine { text.replaceFound(hit.page, listOf(hit.quads), s.query, new) } } ?: return@launch
            if (done == 0) {
                doc.say(R.string.msg_not_replaced)
                return@launch nextHit(1)
            }
            doc.written(hit.page)
            val found = doc.engine { search(hit.page, s.query, s.options) }.orEmpty()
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
        doc.longTask(R.string.busy_replacing, cancellable = true) {
            val which = if (s.more) (0 until doc.pageCount).toList() else s.hits.map { it.page }.distinct()
            var from: Pair<PdfSession, Int>? = null
            var done = 0
            var all = 0
            var finished = false
            try {
                which.forEachIndexed { i, page ->
                    doc.engine {
                        if (from == null) from = this to position
                        val hits = search(page, s.query, s.options)
                        all += hits.size
                        if (hits.isNotEmpty()) done += text.replaceFound(page, hits.map { it.quads }, s.query, new)
                    }
                    doc.progress((i + 1f) / which.size)
                }
                finished = true
            } finally {
                withContext(NonCancellable) {
                    doc.engine { from?.takeIf { it.first === this }?.let { joinSince(it.second) } }
                    if (done > 0) {
                        doc.structureChanged()
                        doc.refreshState()
                    }
                }
                // Told here too: it was stopped, but something has changed.
                if (!finished && done > 0) doc.say(R.string.msg_replaced, done)
            }
            if (done == all) doc.say(R.string.msg_replaced, done) else doc.say(R.string.msg_replaced_some, done, all - done)
        }
    }

    fun endSearch() {
        searching?.cancel()
        search = SearchState(options = search.options)
    }

    private companion object {
        /** One letter stands in a thick book hundreds of thousands of times. */
        const val MAX_HITS = 10_000
    }
}
