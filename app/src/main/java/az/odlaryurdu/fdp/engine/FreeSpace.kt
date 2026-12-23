package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Matrix
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/** Where on a page nothing is yet: no print, no form field and no annotation other than [except]. */
internal class FreeSpace(session: PdfSession, page: Int, except: AnnotId? = null) {
    private val bounds = session.page(page).bounds.toPRect()
    private val scale = minOf(1f, 1000f / maxOf(bounds.width, bounds.height))
    private val w = ceil(bounds.width * scale).toInt().coerceAtLeast(1)
    private val h = ceil(bounds.height * scale).toInt().coerceAtLeast(1)
    /** How many cells with something in them lie above and to the left of each corner. */
    private val sums = IntArray((w + 1) * (h + 1))
    /** Left and right end of what is printed. */
    private val column: PRect

    init {
        val taken = BooleanArray(w * h)
        val pix = session.page(page).toPixmap(Matrix(scale, scale), ColorSpace.DeviceGray, false, false)
        try {
            val ink = Ink(pix.samples, pix.width, pix.height, pix.stride)
            for (y in 0 until h) for (x in 0 until w) taken[y * w + x] = ink.at(x, y)
        } finally {
            pix.destroy()
        }
        val used = (0 until w).filter { x -> (0 until h).any { y -> taken[y * w + x] } }
        column = if (used.isEmpty()) bounds else PRect(bounds.x0 + used.first() / scale, bounds.y0, bounds.x0 + (used.last() + 1) / scale, bounds.y1)
        val others = session.annotations.list(page).filter { it.id != except }.map { it.rect } + session.pdfPage(page).widgets.orEmpty().map { it.bounds.toPRect() }
        for (r in others) {
            for (y in rows(r)) for (x in columns(r)) taken[y * w + x] = true
        }
        for (y in 0 until h) for (x in 0 until w) {
            sums[(y + 1) * (w + 1) + x + 1] = sums[y * (w + 1) + x + 1] + sums[(y + 1) * (w + 1) + x] - sums[y * (w + 1) + x] + if (taken[y * w + x]) 1 else 0
        }
    }

    private fun columns(r: PRect) = floor((r.x0 - bounds.x0) * scale).toInt().coerceIn(0, w) until ceil((r.x1 - bounds.x0) * scale).toInt().coerceIn(0, w)
    private fun rows(r: PRect) = floor((r.y0 - bounds.y0) * scale).toInt().coerceIn(0, h) until ceil((r.y1 - bounds.y0) * scale).toInt().coerceIn(0, h)

    /** How much of [r] is taken. */
    fun taken(r: PRect): Int {
        val xs = columns(r)
        val ys = rows(r)
        if (xs.isEmpty() || ys.isEmpty()) return 0
        fun sum(x: Int, y: Int) = sums[y * (w + 1) + x]
        return sum(xs.last + 1, ys.last + 1) - sum(xs.first, ys.last + 1) - sum(xs.last + 1, ys.first) + sum(xs.first, ys.first)
    }

    /**
     * The place for something as large as [r] that is nearest to it. It is looked for in [visible] first,
     * then on the whole page. On a page that is full it is the place in [visible] that covers the least.
     */
    fun nearest(r: PRect, visible: PRect): PRect {
        val seen = visible.within(bounds)
        val start = r.coerceInside(seen).coerceInside(bounds)
        for (area in listOf(seen, bounds)) {
            // The margins are used when the text leaves no room.
            free(start, area.within(column), WIDE)?.let { return it }
            free(start, area, NARROW)?.let { return it }
        }
        return places(start, seen).minByOrNull { taken(it) * 1000f + start.distanceTo(it) } ?: start
    }

    /** The place without anything in it that is nearest to [r] in [area], or null. */
    fun free(r: PRect, area: PRect, gap: Float = NARROW): PRect? = places(r, area).filter { taken(it.inset(-gap)) == 0 }.minByOrNull { r.distanceTo(it) }

    private fun places(r: PRect, area: PRect): Sequence<PRect> = sequence {
        fun steps(from: Float, to: Float, own: Float) = if (to < from) emptyList() else generateSequence(from) { it + STEP }.takeWhile { it <= to }.toList() + listOf(own).filter { it in from..to }
        val xs = steps(area.x0, area.x1 - r.width, r.x0)
        for (y in steps(area.y0, area.y1 - r.height, r.y0)) for (x in xs) yield(r.offset(x - r.x0, y - r.y0))
    }

    private fun PRect.distanceTo(o: PRect) = hypot(o.x0 - x0, o.y0 - y0)

    private companion object {
        /** Free space kept around, in points. */
        const val WIDE = 6f
        const val NARROW = 2f
        const val STEP = 2f
    }
}
