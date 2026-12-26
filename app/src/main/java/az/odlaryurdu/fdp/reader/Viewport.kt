package az.odlaryurdu.fdp.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect
import kotlin.math.max
import kotlin.math.min

enum class FitMode { WIDTH, PAGE, FREE }

/** Reading position that survives another screen size, layout or zoom. */
data class ReadingPosition(
    val page: Int,
    /** How far down the page the top of the screen is, 0..1. */
    val fraction: Float = 0f,
    /** Relative to fit width; 0 means "as the fit mode says". */
    val zoom: Float = 0f,
)

/** Which part of the layout is on screen: screen px = layout units * [scale] + ([ox], [oy]). */
@Stable
class Viewport {
    var layout by mutableStateOf(DocLayout(emptyList()))
        private set
    var continuous by mutableStateOf(true)
        private set
    var width by mutableIntStateOf(0)
        private set
    var height by mutableIntStateOf(0)
        private set
    var topInset = 0f
        private set
    var bottomInset = 0f
        private set

    /** What a panel for writing covers from the lower edge. The page can be moved up from under it, but keeps its size. */
    var cover by mutableFloatStateOf(0f)
        private set
    /** The same for the search at the upper edge, which is higher than the bar in its place. */
    var coverTop by mutableFloatStateOf(0f)
        private set
    /** Between these two heights on the screen nothing covers the page. */
    val upper get() = max(topInset, coverTop)
    val lower get() = height - max(bottomInset, cover)

    var scale by mutableFloatStateOf(1f)
        private set
    var ox by mutableFloatStateOf(0f)
        private set
    var oy by mutableFloatStateOf(0f)
        private set
    var fit by mutableStateOf(FitMode.WIDTH)
        private set

    /** Row on screen when pages are turned one by one. */
    var row by mutableIntStateOf(0)
        private set
    /** Sideways displacement in px while a page is being turned. */
    var swipe by mutableFloatStateOf(0f)
    /** Which corner of the page the finger pulls while turning: -1 the upper one, 1 the lower one. */
    var pull by mutableFloatStateOf(1f)

    val isReady get() = width > 0 && height > 0 && layout.rows.isNotEmpty()
    val fitWidthScale get() = width / (DocLayout.WIDTH + 2 * DocLayout.MARGIN)
    private val minScale get() = min(fitWidthScale, fitPageScale()) * 0.4f
    private val maxScale get() = fitWidthScale * 14f
    /** Zoom relative to fit width. */
    val zoom get() = if (width == 0) 1f else scale / fitWidthScale

    private fun fitPageScale(r: Int = currentRow()): Float {
        val row = layout.rows.getOrNull(r) ?: return fitWidthScale
        val h = height - topInset - bottomInset
        return min(fitWidthScale, h / (row.bottom - row.top + 2 * DocLayout.MARGIN))
    }

    private fun currentRow() = if (continuous) layout.rows.getOrNull(layout.rowOf(currentPage).index)?.index ?: 0 else row

    // ---- Configuration ------------------------------------------------------------------------

    fun resize(w: Int, h: Int, topBar: Float, bottomBar: Float) {
        // In a tiny floating window the bars could cover everything; some of the page always counts as free.
        val top = topBar.coerceIn(0f, h * 0.4f)
        val bottom = bottomBar.coerceIn(0f, h * 0.4f)
        if (w == width && h == height && top == topInset && bottom == bottomInset) return
        val at = position()
        // Only the bars came or went: a sheet that is being turned stays in hand.
        val held = if (w == width && !continuous) swipe else 0f
        width = w
        height = h
        topInset = top
        bottomInset = bottom
        if (!isReady) return
        restore(at)
        swipe = held
    }

    fun configure(layout: DocLayout, continuous: Boolean, at: ReadingPosition = position()) {
        this.layout = layout
        this.continuous = continuous
        restore(at)
    }

    /**
     * Takes another layout of the same pages, whose sizes are known better now. What is on screen stays where it is, and
     * whatever moves goes on moving.
     */
    fun refine(next: DocLayout) {
        val old = layout.boxOf(currentPage)
        val at = toPage(old, width / 2f, topInset)
        layout = next
        val box = next.boxOf(old.page)
        row = next.rowOf(old.page).index
        if (fit != FitMode.FREE) scale = fitScale(row)
        val p = box.toLayout(at)
        ox = width / 2f - p.x * scale
        oy = topInset - p.y * scale
        clamp()
    }

    fun applyFit(mode: FitMode) {
        val at = position()
        fit = mode
        restore(at)
    }

    private fun fitScale(r: Int) = if (fit == FitMode.PAGE) fitPageScale(r) else fitWidthScale
    fun scaleFor(mode: FitMode) = if (mode == FitMode.PAGE) fitPageScale() else fitWidthScale

    // ---- Position -----------------------------------------------------------------------------

    /** Page that takes up most of the screen. */
    val currentPage: Int
        get() {
            if (!isReady) return pending.page
            val boxes = if (continuous) visibleBoxes() else layout.rows[row.coerceIn(layout.rows.indices)].boxes
            val rowsByArea = boxes.maxByOrNull { b ->
                val top = max(0f, b.y * scale + oy)
                val bottom = min(height.toFloat(), (b.y + b.h) * scale + oy)
                // Among pages side by side the first one counts.
                (bottom - top) - b.page * 1e-3f
            }
            return rowsByArea?.page ?: 0
        }
    /** How much of the document lies above the screen, 0..1. */
    val progress: Float
        get() {
            if (!isReady) return 0f
            if (!continuous) return row / (layout.rows.size - 1f).coerceAtLeast(1f)
            val way = layout.height * scale - (height - topInset - bottomInset)
            return if (way <= 0f) 0f else ((topInset - oy) / way).coerceIn(0f, 1f)
        }
    /** Wanted position while there is no document or no screen size yet. */
    private var pending = ReadingPosition(0)

    fun position(): ReadingPosition {
        if (!isReady) return pending
        // Pulled down from under the search, the first page can begin further below.
        val top = max(0f, (topInset - oy) / scale)
        // The top of the screen may be in the gap above a row.
        val row = if (continuous) layout.rowsBetween(top, top + DocLayout.ROW_GAP + 1f).firstOrNull() ?: layout.rows.last() else layout.rows[row]
        val box = row.boxes.minBy { it.page }
        return ReadingPosition(box.page, ((top - box.y) / box.h).coerceIn(-0.05f, 1f), if (fit == FitMode.FREE) zoom else 0f)
    }

    fun restore(at: ReadingPosition) {
        pending = at
        if (!isReady) return
        val box = layout.boxOf(at.page)
        row = layout.rowOf(at.page).index
        swipe = 0f
        if (at.zoom > 0f && fit == FitMode.FREE) scale = (at.zoom * fitWidthScale).coerceIn(minScale, maxScale) else {
            if (fit == FitMode.FREE) fit = FitMode.WIDTH
            scale = fitScale(row)
        }
        ox = width / 2f - (box.x + box.w / 2) * scale
        // At the very start of a page its upper edge is shown too.
        oy = topInset - (box.y + if (at.fraction == 0f) -DocLayout.MARGIN else box.h * at.fraction) * scale
        clamp()
    }

    /** Offsets that put [target] (page space) in view, leaving the zoom as it is. */
    fun offsetFor(page: Int, target: PRect?): Pair<Float, Float> {
        val box = layout.boxOf(page)
        if (target == null) return ox to upper - (box.y - DocLayout.MARGIN / 2) * scale
        val r = box.toLayout(target)
        val y = upper + (lower - upper) * 0.3f - r.y0 * scale
        val left = r.x0 * scale + ox
        val right = r.x1 * scale + ox
        val x = if (left < 0 || right > width) width / 2f - (r.x0 + r.x1) / 2 * scale else ox
        return x to y
    }

    private val covers = HashMap<Any, Float>()

    /** [px] of the lower edge are under [panel], for as long as that is there. Of several the highest one counts. */
    fun coverBy(px: Float, panel: Any = this) {
        if (px > 0f) covers[panel] = px else covers.remove(panel)
        val most = covers.values.maxOrNull() ?: 0f
        if (most == cover) return
        cover = most
        clamp()
    }

    fun coverTopBy(px: Float) {
        if (px == coverTop) return
        coverTop = px
        clamp()
    }

    /** Offsets that bring [target], and all of [around] it if there is room, out from under the bars and the panel by the shortest way. */
    fun offsetToReveal(page: Int, target: PRect, around: PRect = target): Pair<Float, Float> {
        fun shift(from: Float, to: Float, low: Float, high: Float) = if (to > high || from < low) (if (from < low || to - from > high - low) low - from else high - to) else 0f
        val gap = DocLayout.MARGIN * scale
        val low = upper + gap
        val high = lower - gap
        val box = layout.boxOf(page)
        val r = box.toLayout(around).takeIf { it.height * scale <= high - low } ?: box.toLayout(target)
        return ox + shift(r.x0 * scale + ox, r.x1 * scale + ox, 0f, width.toFloat()) to oy + shift(r.y0 * scale + oy, r.y1 * scale + oy, low, high)
    }

    fun isVisible(page: Int, target: PRect): Boolean {
        val box = visibleBoxes().firstOrNull { it.page == page } ?: return false
        val r = box.toLayout(target)
        return r.y0 * scale + oy >= upper && r.y1 * scale + oy <= lower && r.x0 * scale + ox >= 0 && r.x1 * scale + ox <= width
    }

    class Transform(val scale: Float, val ox: Float, val oy: Float)

    /** How row [index] looks when it is turned to. */
    fun transformFor(index: Int): Transform {
        val r = layout.rows[index]
        val s = if (fit != FitMode.FREE) fitScale(index) else scale
        return clamped(s, width / 2f - (r.left + r.right) / 2 * s, rest(s, r.top - DocLayout.MARGIN, r.bottom + DocLayout.MARGIN), index)
    }

    /** Where what goes from [top] to [bottom] lies by itself: in the middle if there is space for all of it, else at its beginning. */
    private fun rest(scale: Float, top: Float, bottom: Float) =
        topInset + max(0f, (height - topInset - bottomInset - (bottom - top) * scale) / 2) - top * scale

    fun showRow(index: Int) {
        row = index.coerceIn(layout.rows.indices)
        swipe = 0f
        val t = transformFor(row)
        scale = t.scale
        ox = t.ox
        oy = t.oy
    }

    // ---- Movement -----------------------------------------------------------------------------

    /** Moves by px and returns what could not be used because an edge was reached. */
    fun panBy(dx: Float, dy: Float): PPoint {
        val x = ox + dx
        val y = oy + dy
        ox = x
        oy = y
        clamp()
        return PPoint(x - ox, y - oy)
    }

    fun moveTo(x: Float, y: Float) {
        ox = x
        oy = y
        clamp()
    }

    fun zoomBy(factor: Float, fx: Float, fy: Float) = zoomTo(scale * factor, fx, fy)

    fun zoomTo(target: Float, fx: Float, fy: Float) {
        val next = target.coerceIn(minScale, maxScale)
        if (next == scale) return
        val k = next / scale
        fit = FitMode.FREE
        scale = next
        ox = fx - (fx - ox) * k
        oy = fy - (fy - oy) * k
        clamp()
    }

    fun clamp() {
        if (!isReady) return
        val t = clamped(scale, ox, oy, row.coerceIn(layout.rows.indices))
        ox = t.ox
        oy = t.oy
    }

    private fun clamped(scale: Float, ox: Float, oy: Float, row: Int): Transform {
        val top: Float
        val bottom: Float
        if (continuous) {
            top = 0f
            bottom = layout.height
        } else {
            val r = layout.rows[row]
            top = r.top - DocLayout.MARGIN
            bottom = r.bottom + DocLayout.MARGIN
        }
        val left = -DocLayout.MARGIN
        val right = DocLayout.WIDTH + DocLayout.MARGIN
        val x = if ((right - left) * scale <= width + 0.5f) width / 2f - (left + right) / 2 * scale
        else ox.coerceIn(width - right * scale, -left * scale)
        val rests = rest(scale, top, bottom)
        // The lowest line can be moved up to the panel, wherever the page ends, and the highest one down from under the search.
        return Transform(scale, x, oy.coerceIn(min(rests, lower - bottom * scale), max(rests, coverTop - top * scale)))
    }

    // ---- Lookup -------------------------------------------------------------------------------

    fun visibleBoxes(): List<PageBox> {
        if (!isReady) return emptyList()
        if (!continuous) return layout.rows.getOrNull(row)?.boxes.orEmpty()
        return layout.rowsBetween(-oy / scale, (height - oy) / scale).flatMap { it.boxes }
    }

    fun pageAt(x: Float, y: Float): Pair<PageBox, PPoint>? {
        val lx = (x - ox) / scale
        val ly = (y - oy) / scale
        val box = visibleBoxes().firstOrNull { it.contains(lx, ly) } ?: return null
        return box to box.toPage(lx, ly)
    }

    fun toScreen(box: PageBox, p: PPoint): PPoint = box.toLayout(p).let { PPoint(it.x * scale + ox, it.y * scale + oy) }
    fun toScreen(box: PageBox, r: PRect): PRect =
        box.toLayout(r).let { PRect(it.x0 * scale + ox, it.y0 * scale + oy, it.x1 * scale + ox, it.y1 * scale + oy) }

    fun toPage(box: PageBox, x: Float, y: Float) = box.toPage((x - ox) / scale, (y - oy) / scale)

    /** Part of the page that is on screen, in points; null when none is. [clear] leaves out what the bars cover. */
    fun visiblePart(box: PageBox, clear: Boolean = false): PRect? {
        val a = toPage(box, 0f, if (clear) upper else 0f)
        val b = toPage(box, width.toFloat(), if (clear) lower else height.toFloat())
        return PRect(max(a.x, box.crop.x0), max(a.y, box.crop.y0), min(b.x, box.crop.x1), min(b.y, box.crop.y1)).takeUnless { it.isEmpty }
    }
}
