package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import az.odlaryurdu.fdp.engine.AnnotId
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.PdfSession
import com.artifex.mupdf.fitz.Cookie
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A rendered page or part of one.
 * @property area what it shows, in points
 * @property scale pixels per point
 * @property oled whether it is drawn for black paper
 */
class PageBitmap(val page: Int, val revision: Int, val oled: Boolean, val area: PRect, val scale: Float, val image: ImageBitmap)

/**
 * Keeps bitmaps for what is on screen. Each page near the view has one [base] image that fits the
 * screen width; when zoomed in further, the visible part gets a sharp [detail] image on top. Small
 * previews are made far ahead of the movement, so that even a fast fling never shows empty paper.
 * Work is chosen anew after every render, so nothing waits for pages that have already gone by.
 */
class PageRenderer(
    private val scope: CoroutineScope,
    private val revision: (Int) -> Int,
    private val isOled: () -> Boolean,
    private val session: () -> PdfSession?,
) {
    /** What the screen needs, most important first. Equal plans are not worth another look. */
    data class Plan(
        val visible: List<Want> = emptyList(),
        val nearby: List<Want> = emptyList(),
        /** Pages that get a preview, next ones first. */
        val previews: List<Int> = emptyList(),
        /** False while the view moves: sharp parts would be out of date at once. */
        val settled: Boolean = true,
    )

    /**
     * @property crop part of the page that is shown at all
     * @property fitScale px per point at fit width
     * @property scale px per point now
     * @property part what is on screen; null while it changes all the time
     */
    data class Want(val page: Int, val revision: Int, val crop: PRect, val fitScale: Float, val scale: Float, val part: PRect?)

    val base = mutableStateMapOf<Int, PageBitmap>()
    val detail = mutableStateMapOf<Int, PageBitmap>()

    /** What the engine is drawing right now. */
    private class Job(val page: Int, val isPreview: Boolean = false, val detail: Sharp? = null) {
        private var cookie: Cookie? = null
        @Volatile var aborted = false
            private set

        /** Stops it if it has begun. After this nothing of it gets into the memory any more. */
        @Synchronized fun abort() {
            aborted = true
            cookie?.abort()
        }

        /** Keeps what was made, unless nobody wants it any more. */
        @Synchronized fun keep(store: () -> Unit) {
            if (!aborted) store()
        }

        fun <T> run(block: (Cookie) -> T): T? {
            val c = synchronized(this) { if (aborted) null else Cookie().also { cookie = it } } ?: return null
            try {
                return block(c)
            } finally {
                synchronized(this) {
                    cookie = null
                    c.destroy()
                }
            }
        }
    }
    private class Sharp(val page: Int, val area: PRect, val scale: Float, val isDetail: Boolean = false, val store: (PageBitmap) -> Unit)
    private class ThumbRequest(val page: Int, val width: Int, val oled: Boolean, val result: CompletableDeferred<ImageBitmap?>)

    /** Also read by the engine thread, which chooses by itself what is most urgent. */
    @Volatile private var plan = Plan()
    private val thumbRequests = ArrayDeque<ThumbRequest>()
    private val thumbs = object : LruCache<Long, ImageBitmap>(THUMB_BYTES) {
        override fun sizeOf(key: Long, value: ImageBitmap) = value.width * value.height * 4
    }
    private val signal = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var running: Job? = null
    /** Goes up when the engine thread shall let others have their turn at once. */
    @Volatile private var pauses = 0

    /** Called for visible pages after they are drawn, for links, form fields and the like. */
    var afterVisible: suspend (page: Int) -> Unit = {}

    /** Whether the letters of a page still have to be read, and what reads them. Fingers want them at once. */
    var lacksText: (page: Int) -> Boolean = { false }
    var readText: suspend (page: Int) -> Unit = {}

    init {
        scope.launch {
            for (x in signal) try {
                while (step()) Unit
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // One damaged page must not leave all others empty.
            } catch (_: OutOfMemoryError) {
                detail.clear()
                thumbs.evictAll()
            }
        }
    }

    /** Counts previews, so that the page view notices new ones. */
    var previewCount by mutableIntStateOf(0)
        private set

    fun update(plan: Plan) {
        this.plan = plan
        val wanted = (plan.visible + plan.nearby).mapTo(HashSet()) { it.page }
        val middle = plan.visible.firstOrNull()?.page ?: 0
        // Pages just passed stay for a while, as far as memory allows.
        var room = BASE_BYTES - base.values.filter { it.page in wanted }.sumOf { it.bytes }
        base.values.filter { it.page !in wanted }.sortedBy { abs(it.page - middle) }.forEach {
            room -= it.bytes
            if (room < 0 || abs(it.page - middle) > KEEP) base.remove(it.page)
        }
        detail.keys.filter { k -> plan.visible.none { it.page == k } }.forEach(detail::remove)
        val job = running
        if (job != null && !job.isPreview) {
            val isVisible = plan.visible.any { it.page == job.page }
            // A sharp page takes many times longer than a preview: at speed it would hold up all that follow.
            val late = plan.visible.any { isEmpty(it.page) } || !plan.settled && plan.previews.take(SOON).any(::isEmpty)
            if (!isVisible && job.page !in wanted || late && !(isVisible && plan.settled) || job.detail?.let(::isOutdated) == true) job.abort()
        }
        signal.trySend(Unit)
    }

    /** A sharp part that no longer fits: the view moves, or has been zoomed or moved elsewhere. */
    private fun isOutdated(sharp: Sharp): Boolean {
        val w = plan.visible.firstOrNull { it.page == sharp.page } ?: return true
        val part = w.part ?: return true
        return abs(sharp.scale / w.scale - 1) >= 0.02f || !sharp.area.covers(part)
    }

    private val PageBitmap.bytes get() = image.width * image.height * 4L

    /** Whether it still shows the page as it is, in the colours of now. */
    private fun PageBitmap.isGood() = revision == revision(page) && oled == isOled()

    private fun lacksPreview(page: Int) = thumbKey(page).let { thumbs[it] == null && it !in failed }
    private fun isEmpty(page: Int) = base[page]?.takeIf { it.oled == isOled() } == null && lacksPreview(page)

    fun refresh() {
        signal.trySend(Unit)
    }

    /** Something else is needed now. What is being drawn is given up and begun again after it. */
    fun makeWay() = abort()

    private fun abort() {
        pauses++
        running?.abort()
    }

    fun clear() {
        abort()
        base.clear()
        detail.clear()
        thumbs.evictAll()
        failed.clear()
        tidy()
    }

    /** Another document is on the screen. Only what is needed to show this one again at once stays in the memory. */
    fun rest() {
        val visible = plan.visible.mapTo(HashSet()) { it.page }
        plan = Plan()
        abort()
        base.keys.filter { it !in visible }.forEach(base::remove)
        detail.clear()
        thumbs.evictAll()
        failed.clear()
        tidy()
    }

    /** The phone is short of memory. Only the pages on the screen stay; [refresh] brings back the rest. */
    fun spare() {
        val visible = plan.visible.mapTo(HashSet()) { it.page }
        base.keys.filter { it !in visible }.forEach(base::remove)
        thumbs.evictAll()
        tidy()
    }

    suspend fun thumbnail(page: Int, width: Int, oled: Boolean = isOled()): ImageBitmap? {
        thumbs[thumbKey(page, oled)]?.let { return it }
        val request = ThumbRequest(page, width, oled, CompletableDeferred())
        thumbRequests.addLast(request)
        refresh()
        try {
            return request.result.await()
        } finally {
            thumbRequests.remove(request)
        }
    }

    fun cachedThumbnail(page: Int, oled: Boolean = isOled()): ImageBitmap? = thumbs[thumbKey(page, oled)]

    private fun thumbKey(page: Int, oled: Boolean = isOled()) = revision(page).toLong() shl 33 or (if (oled) 1L shl 32 else 0) or page.toLong()

    /** Does the most useful piece of work. Returns false when there is none. */
    private suspend fun step(): Boolean {
        if (session() == null) return false
        val p = plan
        if (isUrgent()) {
            doUrgent()
            return true
        }
        // Sharp parts and pages further on can take seconds, and a finger may already rest on a word.
        if (p.settled) p.visible.take(TEXTS).firstOrNull { lacksText(it.page) }?.let {
            readText(it.page)
            return true
        }
        if (p.settled) p.visible.firstNotNullOfOrNull(::detailJob)?.let { return render(it) }
        // Links and fields of a new page can wait until the page stands still; changes on a page cannot.
        p.visible.firstOrNull { infoRevision[it.page] != revision(it.page) && (p.settled || it.page in infoRevision) }?.let {
            infoRevision[it.page] = revision(it.page)
            afterVisible(it.page)
            return true
        }
        // The latest request is the one the user is looking at.
        thumbRequests.removeLastOrNull()?.let { r ->
            try {
                if (thumbs[thumbKey(r.page, r.oled)] == null) working(Job(-1, isPreview = true)) { s, job, cookie -> previews(s, job, cookie, listOf(r.page), r.width, r.oled) }
            } finally {
                r.result.complete(thumbs[thumbKey(r.page, r.oled)])
            }
            return true
        }
        p.nearby.firstOrNull()?.let(::baseJob)?.let { return render(it) }
        p.previews.filter(::lacksPreview).take(AT_ONCE).ifEmpty { null }?.let { pages ->
            working(Job(-1, isPreview = true)) { s, job, cookie -> previews(s, job, cookie, pages) }
            return true
        }
        if (base.values.sumOf { it.bytes } < BASE_BYTES * 3 / 4) p.nearby.firstNotNullOfOrNull(::baseJob)?.let { return render(it) }
        return false
    }

    @Volatile private var begun = false
    private val infoRevision = HashMap<Int, Int>()
    /** Pages without a preview although it was tried: they must not be tried for ever. */
    private val failed: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /**
     * What needs a preview before anything else. Nothing on screen may be empty, now or a moment later: a fling can come at any
     * time, and on a slow phone it is faster than all the other work. Only the visible pages themselves go before those further on.
     */
    private fun empties(): List<Int> {
        val p = plan
        val far = if (p.settled && p.visible.any { baseJob(it) != null }) 2 else FAR
        return p.visible.map { it.page }.filter(::isEmpty).ifEmpty { p.previews.take(far).filter(::isEmpty) }.take(AT_ONCE)
    }

    /** The first page of all is drawn as it stays: a preview would only come between while the screen is still being put up. */
    private fun firstOfAll(p: Plan) = p.visible.firstOrNull()?.takeIf { !begun && p.settled && isEmpty(it.page) }?.let(::baseJob)

    private fun isUrgent() = empties().isNotEmpty() || plan.visible.any { baseJob(it) != null }

    /**
     * Draws the visible pages and the next previews. The engine thread goes on by itself with these: every return to the main
     * thread would have to wait for a frame that is being drawn, and there are the longest ones just when a document has been opened.
     */
    private suspend fun doUrgent() {
        val before = pauses
        withContext(Engine.dispatcher) {
            for (round in 1..ROUNDS) {
                val s = session() ?: break
                if (pauses != before) break
                val p = plan
                val first = firstOfAll(p)
                begun = true
                val pages = if (first == null) empties() else emptyList()
                val sharp = first ?: if (pages.isEmpty()) p.visible.firstNotNullOfOrNull(::baseJob) ?: break else null
                val job = Job(sharp?.page ?: -1, isPreview = sharp == null)
                running = job
                try {
                    // Whoever changed the plan just before that did not know of this job.
                    if (plan === p && pauses == before) job.run { if (sharp == null) previews(s, job, it, pages) else draw(s, job, it, sharp) }
                } finally {
                    running = null
                }
            }
        }
    }

    private fun previews(s: PdfSession, job: Job, cookie: Cookie, pages: List<Int>, width: Int = PREVIEW_WIDTH, oled: Boolean = isOled()) {
        val keys = pages.map { thumbKey(it, oled) }
        // While one page is read, the ones before it are drawn already.
        val made = pages.map { preview(s, job, it, width, oled, cookie) }.map { it?.join() }
        job.keep { keys.forEachIndexed { i, key -> made[i]?.let { thumbs.put(key, it.asImageBitmap()) } ?: failed.add(key) } }
        previewCount++
    }

    /** The page may be forgotten and the [cookie] is gone after the engine's turn, so the result has to be waited for. */
    private fun preview(s: PdfSession, job: Job, page: Int, width: Int, oled: Boolean, cookie: Cookie): CompletableFuture<Bitmap?>? {
        val revision = revision(page)
        val size = runCatching { s.pageSize(page) }.getOrNull() ?: return null
        // Very long pages get a coarser preview.
        val scale = min(maxOf(width, PREVIEW_WIDTH) / size.width, sqrt(MAX_PREVIEW_PIXELS / (size.width * size.height)))
        if (job.aborted) return null
        if (oled) return CompletableFuture.completedFuture(picture(s, job, page, revision, size, scale, cookie, true))
        val list = runCatching { sheet(s, job, page, revision, cookie) }.getOrNull()?.list ?: return null
        return Engine.beside {
            runCatching {
                val bitmap = blank(size, scale, null, false)
                paint(bitmap, size, scale) { list.run(it, Matrix(scale, scale), cookie) }
                if (job.aborted) null else runCatching { bitmap.copy(Bitmap.Config.HARDWARE, false) }.getOrNull() ?: bitmap
            }.getOrNull()
        }
    }

    private fun baseJob(w: Want): Sharp? {
        val scale = min(w.fitScale, sqrt(MAX_BASE_PIXELS / (w.crop.width * w.crop.height)))
        val have = base[w.page]
        if (have != null && have.isGood() && have.area == w.crop && abs(have.scale / scale - 1) < 0.02f) return null
        return Sharp(w.page, w.crop, scale) { base[w.page] = it }
    }

    private fun detailJob(w: Want): Sharp? {
        val part = w.part ?: return null
        val have = detail[w.page]
        if ((base[w.page]?.scale ?: 0f) * 1.1f >= w.scale) {
            if (have != null) detail.remove(w.page)
            return null
        }
        if (have != null && have.isGood() && abs(have.scale / w.scale - 1) < 0.02f && have.area.covers(part)) return null
        // A little more than is visible, so that small movements stay sharp.
        val margin = min(part.width, part.height) * 0.2f
        val c = w.crop
        val area = PRect(maxOf(part.x0 - margin, c.x0), maxOf(part.y0 - margin, c.y0), minOf(part.x1 + margin, c.x1), minOf(part.y1 + margin, c.y1))
        return Sharp(w.page, area, w.scale, isDetail = true) { detail[w.page] = it }
    }

    private fun PRect.covers(o: PRect) = x0 <= o.x0 + 0.5f && y0 <= o.y0 + 0.5f && x1 >= o.x1 - 0.5f && y1 >= o.y1 - 0.5f

    private suspend fun render(want: Sharp): Boolean {
        working(Job(want.page, detail = want.takeIf { it.isDetail })) { s, job, cookie -> draw(s, job, cookie, want) }
        return true
    }

    private fun draw(s: PdfSession, job: Job, cookie: Cookie, want: Sharp) {
        val rev = revision(want.page)
        val oled = isOled()
        val bitmap = picture(s, job, want.page, rev, want.area, want.scale, cookie, oled) ?: return
        job.keep { want.store(PageBitmap(want.page, rev, oled, want.area, want.scale, bitmap.asImageBitmap())) }
    }

    /** A page as it was read, for drawing it larger or another part of it. */
    private class Sheet(val revision: Int, val list: DisplayList, val inParts: Boolean)

    /** The last few pages that were drawn. Belongs to the engine thread. */
    private val sheets = LinkedHashMap<Int, Sheet>()

    private fun sheet(s: PdfSession, job: Job, page: Int, revision: Int, cookie: Cookie): Sheet? {
        sheets.remove(page)?.let { if (it.revision == revision) return it.also { sheets[page] = it } else it.list.destroy() }
        val list = s.sheet(page, cookie) { job.aborted } ?: return null
        while (sheets.size >= SHEETS) sheets.remove(sheets.keys.first())?.list?.destroy()
        return Sheet(revision, list, !s.hasLargePicture(page)).also { sheets[page] = it }
    }

    private fun forgetSheets() {
        sheets.values.forEach { it.list.destroy() }
        sheets.clear()
    }

    /** Gives up what only the engine thread may touch. */
    private fun tidy() {
        scope.launch(Engine.dispatcher) {
            scratch = null
            forgetSheets()
        }
    }

    /** Does one [job] on the engine thread, unless it is aborted before or the document is gone. */
    private suspend fun working(job: Job, block: (PdfSession, Job, Cookie) -> Unit) {
        running = job
        try {
            withContext(Engine.dispatcher) { session()?.let { s -> job.run { block(s, job, it) } } }
        } finally {
            running = null
        }
    }

    /** Hands the picture to the GPU here and not while the next frame is being drawn. */
    private fun picture(s: PdfSession, job: Job, page: Int, revision: Int, area: PRect, scale: Float, cookie: Cookie, oled: Boolean): Bitmap? {
        val drawn = if (oled) draw(s, page, area, scale, cookie, scratch, true) else {
            val sheet = sheet(s, job, page, revision, cookie) ?: return null
            blank(area, scale, scratch, false).also { drawInParts(it, sheet.list, area, scale, cookie, if (sheet.inParts) Engine.HANDS else 1) }
        }
        scratch = drawn
        if (job.aborted) return null
        return runCatching { drawn.copy(Bitmap.Config.HARDWARE, false) }.getOrNull() ?: drawn.copy(Bitmap.Config.ARGB_8888, false)
    }

    /** Memory that every page is drawn in first. Belongs to the engine thread. */
    private var scratch: Bitmap? = null

    companion object {
        private const val MAX_BASE_PIXELS = 5_000_000f
        private const val THUMB_BYTES = 56 * 1024 * 1024
        private const val BASE_BYTES = 110L * 1024 * 1024
        /** Pages passed are kept up to this distance. */
        private const val KEEP = 4
        /** So many pages are kept as they were read: no fewer than are drawn beside each other, or one would lose what it is drawn from. */
        private const val SHEETS = 4
        /** Parts with fewer rows than this are not worth another thread. */
        private const val LEAST_PART = 200
        private const val PREVIEW_WIDTH = 320
        /** So many pages ahead must have a preview before anything else is drawn during a movement, and right after the visible pages otherwise. */
        private const val FAR = 10
        private const val SOON = 4
        private const val AT_ONCE = 3
        /** So many urgent jobs in a row, before others who need the document get their turn. */
        private const val ROUNDS = 4
        /** So many pages on the screen have their letters read ahead. */
        private const val TEXTS = 3
        private const val MAX_PREVIEW_PIXELS = 1_000_000f

        /** Draws [area] of a page on white paper, or on black for [oled]. Call on the engine thread. */
        fun draw(session: PdfSession, page: Int, area: PRect, scale: Float, cookie: Cookie? = null, reuse: Bitmap? = null, oled: Boolean = false): Bitmap {
            val bitmap = blank(area, scale, reuse, oled)
            paint(bitmap, area, scale) { session.draw(page, it, scale, cookie, oled) }
            return bitmap
        }

        private fun blank(area: PRect, scale: Float, reuse: Bitmap?, oled: Boolean): Bitmap {
            val w = ceil(area.width * scale - 0.01f).toInt().coerceAtLeast(1)
            val h = ceil(area.height * scale - 0.01f).toInt().coerceAtLeast(1)
            val bitmap = reuse?.takeIf { it.allocationByteCount >= w * h * 4 }?.apply { reconfigure(w, h, Bitmap.Config.ARGB_8888) }
                ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(if (oled) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            return bitmap
        }

        /** Draws [area] of a page that was read before, in [parts] one above the other, each by another thread. */
        internal fun drawInParts(bitmap: Bitmap, list: DisplayList, area: PRect, scale: Float, cookie: Cookie?, parts: Int) {
            val n = minOf(parts, bitmap.height / LEAST_PART).coerceAtLeast(1)
            fun part(i: Int) = paint(bitmap, area, scale, bitmap.height * i / n, bitmap.height * (i + 1) / n) { list.run(it, Matrix(scale, scale), cookie) }
            val others = (1 until n).map { i -> Engine.beside { part(i) } }
            try {
                part(0)
            } finally {
                others.forEach { it.join() }
            }
        }

        /** Draws only an annotation, with nothing around it. Call on the engine thread. */
        fun drawMark(session: PdfSession, id: AnnotId, area: PRect, scale: Float, oled: Boolean): Bitmap {
            val bitmap = Bitmap.createBitmap(ceil(area.width * scale).toInt().coerceAtLeast(1), ceil(area.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            paint(bitmap, area, scale) { session.annotations.draw(id, it, scale, oled) }
            return bitmap
        }

        /** @param from the first row of the picture that is drawn, up to [to] */
        private fun paint(bitmap: Bitmap, area: PRect, scale: Float, from: Int = 0, to: Int = bitmap.height, block: (Device) -> Unit) {
            // By itself it would begin with white paper.
            val device = AndroidDrawDevice(bitmap, (area.x0 * scale).roundToInt(), (area.y0 * scale).roundToInt(), 0, from, bitmap.width, to, false)
            try {
                // A damaged page still shows whatever could be drawn.
                runCatching {
                    block(device)
                    device.close()
                }
            } finally {
                device.destroy()
            }
        }
    }
}
