package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PRect

/** How pages are put next to each other. */
enum class PageFlow { SINGLE, FACING, FACING_COVER }

/**
 * A page's place in the layout.
 * @property crop visible part of the page in points
 */
data class PageBox(val page: Int, val x: Float, val y: Float, val w: Float, val h: Float, val crop: PRect) {
    /** Layout units per point. */
    val factor get() = w / crop.width

    fun contains(lx: Float, ly: Float) = lx in x..x + w && ly in y..y + h
    fun toPage(lx: Float, ly: Float) = PPoint(crop.x0 + (lx - x) / factor, crop.y0 + (ly - y) / factor)
    fun toLayout(p: PPoint) = PPoint(x + (p.x - crop.x0) * factor, y + (p.y - crop.y0) * factor)
    fun toLayout(r: PRect): PRect {
        val a = toLayout(PPoint(r.x0, r.y0))
        return PRect(a.x, a.y, a.x + r.width * factor, a.y + r.height * factor)
    }
}

class LayoutRow(val index: Int, val boxes: List<PageBox>) {
    val top = boxes.minOf { it.y }
    val bottom = boxes.maxOf { it.y + it.h }
    val left = boxes.minOf { it.x }
    val right = boxes.maxOf { it.x + it.w }
}

/**
 * Pages stacked in rows, in units where every row is [WIDTH] wide. Rows of different paper sizes get
 * the same width, so one large page does not make all others tiny.
 */
class DocLayout(crops: List<PRect>, val flow: PageFlow = PageFlow.SINGLE, val rtl: Boolean = false) {
    val rows: List<LayoutRow>
    private val rowOfPage = IntArray(crops.size)
    val height: Float
    val pageCount = crops.size

    init {
        val groups: List<List<Int>> = when (flow) {
            PageFlow.SINGLE -> crops.indices.map { listOf(it) }
            PageFlow.FACING -> crops.indices.chunked(2)
            PageFlow.FACING_COVER -> listOfNotNull(crops.indices.firstOrNull()?.let(::listOf)) + crops.indices.drop(1).chunked(2)
        }
        var y = MARGIN
        rows = groups.mapIndexed { r, pages ->
            val boxes = when {
                flow == PageFlow.SINGLE -> listOf(box(pages[0], crops[pages[0]], 0f, y, WIDTH))
                pages.size == 1 -> {
                    val w = (WIDTH - INNER_GAP) / 2
                    val x = when {
                        flow == PageFlow.FACING_COVER && r == 0 -> (WIDTH - w) / 2
                        rtl -> WIDTH - w
                        else -> 0f
                    }
                    listOf(box(pages[0], crops[pages[0]], x, y, w))
                }
                else -> {
                    val ordered = if (rtl) pages.reversed() else pages
                    val factor = (WIDTH - INNER_GAP) / ordered.sumOf { crops[it].width.toDouble() }.toFloat()
                    var x = 0f
                    ordered.map { p ->
                        box(p, crops[p], x, y, crops[p].width * factor).also { x += it.w + INNER_GAP }
                    }
                }
            }
            pages.forEach { rowOfPage[it] = r }
            LayoutRow(r, boxes).also { y = it.bottom + ROW_GAP }
        }
        height = if (rows.isEmpty()) 0f else y - ROW_GAP + MARGIN
    }

    private fun box(page: Int, crop: PRect, x: Float, y: Float, w: Float) = PageBox(page, x, y, w, w * crop.height / crop.width, crop)

    fun rowOf(page: Int): LayoutRow = rows[rowOfPage[page.coerceIn(0, rowOfPage.lastIndex)]]
    fun boxOf(page: Int): PageBox = rowOf(page).boxes.let { b -> b.firstOrNull { it.page == page } ?: b.first() }

    /** Rows that touch the vertical range, both ends in layout units. */
    fun rowsBetween(top: Float, bottom: Float): List<LayoutRow> {
        if (rows.isEmpty()) return emptyList()
        val first = rows.binarySearch { if (it.bottom < top) -1 else if (it.top > top) 1 else 0 }.let { if (it < 0) -it - 1 else it }
        return rows.subList(first, rows.size).takeWhile { it.top <= bottom }
    }

    companion object {
        const val WIDTH = 1000f
        const val MARGIN = 12f
        const val ROW_GAP = 18f
        const val INNER_GAP = 8f

        /**
         * One crop for all pages of the same size and side, from the printed areas of a few samples:
         * pages keep their common scale and nothing jumps while scrolling.
         */
        fun commonCrops(sizes: List<PRect>, samples: Map<Int, PRect>): List<PRect> {
            fun key(i: Int) = Triple(sizes[i].width.toInt(), sizes[i].height.toInt(), i % 2)
            val union = samples.entries.groupBy({ key(it.key) }, { it.value }).mapValues { it.value.reduce(PRect::union) }
            return sizes.mapIndexed { i, full ->
                val c = union[key(i)] ?: return@mapIndexed full
                val r = PRect(maxOf(c.x0, 0f), maxOf(c.y0, 0f), minOf(c.x1, full.x1), minOf(c.y1, full.y1))
                if (r.width < full.width * 0.2f || r.height < full.height * 0.2f) full else r
            }
        }

        /** Pages worth looking at to find the common margins. */
        fun sampleForCrop(sizes: List<PRect>, perGroup: Int = 6): List<Int> =
            sizes.indices.groupBy { Triple(sizes[it].width.toInt(), sizes[it].height.toInt(), it % 2) }.values.flatMap { group ->
                if (group.size <= perGroup) group else List(perGroup) { group[it * (group.size - 1) / (perGroup - 1)] }
            }
    }
}
