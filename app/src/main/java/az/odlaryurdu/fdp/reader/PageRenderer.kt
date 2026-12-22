package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.PdfSession
import com.artifex.mupdf.fitz.Cookie
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A rendered page or part of one.
 * @property area what it shows, in points
 * @property scale pixels per point
 */
class PageBitmap(val page: Int, val revision: Int, val area: PRect, val scale: Float, val image: ImageBitmap)

/**
 * Keeps bitmaps for what is on screen. Each page near the view has one [base] image that fits the
 * screen width; when zoomed in further, the visible part gets a sharp [detail] image on top. Work is
 * chosen anew after every render, so a fast scroll never waits for pages that have already gone by.
 */
class PageRenderer(
    private val scope: CoroutineScope,
    private val revision: (Int) -> Int,
    private val session: () -> PdfSession?,
) {
    /** What the screen needs, most important first. */
    class Plan(
        val visible: List<Want>,
        val nearby: List<Want>,
        /** False while fingers move: sharp parts would be out of date at once. */
        val settled: Boolean,
    )

    /**
     * @property crop part of the page that is shown at all
     * @property fitScale px per point at fit width
     * @property scale px per point now
     * @property part what is on screen
     */
    class Want(val page: Int, val crop: PRect, val fitScale: Float, val scale: Float, val part: PRect?)

    val base = mutableStateMapOf<Int, PageBitmap>()
    val detail = mutableStateMapOf<Int, PageBitmap>()

    private class Job(val page: Int, val area: PRect, val scale: Float, val store: (PageBitmap) -> Unit) {
        var aborted = false
    }
    private class ThumbRequest(val page: Int, val width: Int, val result: CompletableDeferred<ImageBitmap?>)

    private var plan = Plan(emptyList(), emptyList(), true)
    private val thumbRequests = ArrayDeque<ThumbRequest>()
    private val thumbs = object : LruCache<Long, ImageBitmap>(THUMB_BYTES) {
        override fun sizeOf(key: Long, value: ImageBitmap) = value.width * value.height * 4
    }
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var running: Job? = null
    private var cookie: Cookie? = null

    /** Called for visible pages after they are drawn, for links, form fields and the like. */
    var afterVisible: suspend (page: Int) -> Unit = {}

    init {
        scope.launch {
            for (x in signal) while (step()) Unit
        }
    }

    fun update(plan: Plan) {
        this.plan = plan
        val keep = (plan.visible + plan.nearby).mapTo(HashSet()) { it.page }
        base.keys.filter { it !in keep }.forEach(base::remove)
        detail.keys.filter { k -> plan.visible.none { it.page == k } }.forEach(detail::remove)
        if (running?.page !in keep) abort()
        signal.trySend(Unit)
    }

    fun refresh() {
        signal.trySend(Unit)
    }

    private fun abort() {
        running?.aborted = true
        cookie?.abort()
    }

    fun clear() {
        abort()
        base.clear()
        detail.clear()
        thumbs.evictAll()
    }

    suspend fun thumbnail(page: Int, width: Int): ImageBitmap? {
        thumbs[thumbKey(page)]?.let { return it }
        val request = ThumbRequest(page, width, CompletableDeferred())
        thumbRequests.addLast(request)
        refresh()
        try {
            return request.result.await()
        } finally {
            thumbRequests.remove(request)
        }
    }

    fun cachedThumbnail(page: Int): ImageBitmap? = thumbs[thumbKey(page)]

    private fun thumbKey(page: Int) = revision(page).toLong() shl 32 or page.toLong()

    /** Does the most useful piece of work. Returns false when there is none. */
    private suspend fun step(): Boolean {
        if (session() == null) return false
        nextJob()?.let {
            render(it)
            return true
        }
        plan.visible.firstOrNull { infoRevision[it.page] != revision(it.page) }?.let {
            infoRevision[it.page] = revision(it.page)
            afterVisible(it.page)
            return true
        }
        plan.nearby.firstNotNullOfOrNull(::baseJob)?.let {
            render(it)
            return true
        }
        // The latest request is the one the user is looking at.
        thumbRequests.removeLastOrNull()?.let { r ->
            val size = withContext(Engine.dispatcher) { session()?.let { s -> runCatching { s.pageSize(r.page) }.getOrNull() } }
            var made: ImageBitmap? = null
            if (size != null) render(Job(r.page, size, r.width / size.width) { made = it.image })
            made?.let { thumbs.put(thumbKey(r.page), it) }
            r.result.complete(made)
            return true
        }
        return false
    }

    private val infoRevision = HashMap<Int, Int>()

    private fun nextJob(): Job? =
        plan.visible.firstNotNullOfOrNull(::baseJob) ?: if (plan.settled) plan.visible.firstNotNullOfOrNull(::detailJob) else null

    private fun baseJob(w: Want): Job? {
        val scale = min(w.fitScale, sqrt(MAX_BASE_PIXELS / (w.crop.width * w.crop.height)))
        val have = base[w.page]
        if (have != null && have.revision == revision(w.page) && have.area == w.crop && abs(have.scale / scale - 1) < 0.02f) return null
        return Job(w.page, w.crop, scale) { base[w.page] = it }
    }

    private fun detailJob(w: Want): Job? {
        val part = w.part ?: return null
        val have = detail[w.page]
        if ((base[w.page]?.scale ?: 0f) * 1.1f >= w.scale) {
            if (have != null) detail.remove(w.page)
            return null
        }
        if (have != null && have.revision == revision(w.page) && abs(have.scale / w.scale - 1) < 0.02f && have.area.covers(part)) return null
        // A little more than is visible, so that small movements stay sharp.
        val margin = min(part.width, part.height) * 0.12f
        val c = w.crop
        val area = PRect(maxOf(part.x0 - margin, c.x0), maxOf(part.y0 - margin, c.y0), minOf(part.x1 + margin, c.x1), minOf(part.y1 + margin, c.y1))
        return Job(w.page, area, w.scale) { detail[w.page] = it }
    }

    private fun PRect.covers(o: PRect) = x0 <= o.x0 + 0.5f && y0 <= o.y0 + 0.5f && x1 >= o.x1 - 0.5f && y1 >= o.y1 - 0.5f

    private suspend fun render(job: Job) {
        val rev = revision(job.page)
        val c = Cookie()
        cookie = c
        running = job
        val bitmap = withContext(Engine.dispatcher) { session()?.let { draw(it, job.page, job.area, job.scale, c) } }
        cookie = null
        running = null
        c.destroy()
        if (bitmap != null && !job.aborted) job.store(PageBitmap(job.page, rev, job.area, job.scale, bitmap.asImageBitmap()))
    }

    companion object {
        private const val MAX_BASE_PIXELS = 5_000_000f
        private const val THUMB_BYTES = 24 * 1024 * 1024

        /** Draws [area] of a page on white paper. Call on the engine thread. */
        fun draw(session: PdfSession, page: Int, area: PRect, scale: Float, cookie: Cookie? = null): Bitmap {
            val w = ceil(area.width * scale - 0.01f).toInt().coerceAtLeast(1)
            val h = ceil(area.height * scale - 0.01f).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            val device = AndroidDrawDevice(bitmap, (area.x0 * scale).roundToInt(), (area.y0 * scale).roundToInt())
            try {
                // A damaged page still shows whatever could be drawn.
                runCatching {
                    session.draw(page, device, scale, cookie)
                    device.close()
                }
            } finally {
                device.destroy()
            }
            return bitmap
        }
    }
}
