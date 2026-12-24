package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.PRect
import kotlin.math.abs
import kotlin.math.max

/** A straight horizontal or vertical line. [at] is its fixed coordinate. */
internal class Rule(val at: Float, val from: Float, val to: Float, val color: Int, val thick: Float = 0.5f) {
    val length get() = to - from
}

/** A ruled table found on the page, with cells that may span several rows and columns. */
internal class Grid(val xs: List<Float>, val ys: List<Float>, val cells: List<GridCell>) {
    val box = PRect(xs.first(), ys.first(), xs.last(), ys.last())
    fun cellAt(x: Float, y: Float) = if (box.contains(az.odlaryurdu.fdp.engine.PPoint(x, y))) cells.firstOrNull { x in it.box.x0..it.box.x1 && y in it.box.y0..it.box.y1 } else null
}

internal class GridCell(val row: Int, val column: Int, val rows: Int, val columns: Int, val box: PRect, val borders: Borders)

/** Finds the lines and the tables among the things drawn on a page. */
internal object Rules {
    private const val THIN = 3.2f
    private const val NEAR = 3f
    /** Double lines count as one. */
    private const val WIDE = 4.5f

    class Found(
        val horizontal: List<Rule>, val vertical: List<Rule>, val fills: List<SourceVector>,
        /** The horizontal ones as they were drawn, not yet put together. */
        val single: List<Rule> = horizontal,
    )

    fun sort(page: SourcePage): Found {
        val h = ArrayList<Rule>()
        val v = ArrayList<Rule>()
        val fills = ArrayList<SourceVector>()
        for (s in page.vectors) {
            val b = s.box
            if (b.x1 < 0 || b.y1 < 0 || b.x0 > page.width || b.y0 > page.height) continue
            when {
                b.height <= THIN && b.width > b.height * 2 || b.height <= 6f && b.width > b.height * 20 -> h += Rule(b.centerY, b.x0, b.x1, s.color, b.height)
                b.width <= THIN && b.height > b.width * 2 -> v += Rule(b.centerX, b.y0, b.y1, s.color)
                !s.rectangle || b.width <= THIN || b.height <= THIN -> Unit
                s.stroked -> {
                    h += Rule(b.y0, b.x0, b.x1, s.color)
                    h += Rule(b.y1, b.x0, b.x1, s.color)
                    v += Rule(b.x0, b.y0, b.y1, s.color)
                    v += Rule(b.x1, b.y0, b.y1, s.color)
                }
                else -> fills += s
            }
        }
        // White lines are gaps, not lines.
        return Found(join(h.filter { !isWhite(it.color) }), join(v.filter { !isWhite(it.color) }), fills, h.filter { !isWhite(it.color) })
    }

    fun isWhite(color: Int) = (color shr 16 and 0xFF) > 250 && (color shr 8 and 0xFF) > 250 && (color and 0xFF) > 250

    /** Pieces of one line, such as the border of every cell drawn on its own, become one. */
    private fun join(rules: List<Rule>): List<Rule> {
        val result = ArrayList<Rule>()
        for (same in clusters(rules.sortedBy { it.at }) { it.at }) {
            var from = 0f
            var to = -1f
            var color = 0
            val thick = same.maxOf { it.thick }
            val at = same.map { it.at }.average().toFloat()
            for (r in same.sortedBy { it.from }) {
                if (to >= from && r.from <= to + NEAR) to = maxOf(to, r.to) else {
                    if (to >= from) result += Rule(at, from, to, color, thick)
                    from = r.from
                    to = r.to
                    color = r.color
                }
            }
            if (to >= from) result += Rule(at, from, to, color, thick)
        }
        return result
    }

    private fun <T> clusters(sorted: List<T>, tolerance: Float = 1.6f, at: (T) -> Float): List<List<T>> {
        val result = ArrayList<ArrayList<T>>()
        for (t in sorted) {
            val last = result.lastOrNull()
            if (last != null && at(t) - at(last.last()) <= tolerance && at(t) - at(last.first()) <= tolerance * 2) last += t else result += arrayListOf(t)
        }
        return result
    }

    /** Tables made of touching lines. [isDrawing] tells which areas are drawings that only look similar. */
    fun grids(found: Found, page: SourcePage, isDrawing: (PRect) -> Boolean): List<Grid> {
        val hs = found.horizontal.filter { it.length >= 6f }
        val vs = found.vertical.filter { it.length >= 6f }
        if (hs.size < 2 || vs.isEmpty()) return emptyList()
        val parent = IntArray(hs.size + vs.size) { it }
        fun root(i: Int): Int { var r = i; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
        for ((i, h) in hs.withIndex()) for ((j, v) in vs.withIndex()) {
            if (v.at in h.from - NEAR..h.to + NEAR && h.at in v.from - NEAR..v.to + NEAR) parent[root(i)] = root(hs.size + j)
        }
        return parent.indices.groupBy(::root).values.mapNotNull { group ->
            val h = group.filter { it < hs.size }.map { hs[it] }
            val v = group.filter { it >= hs.size }.map { vs[it - hs.size] }
            if (h.size < 2 || v.isEmpty()) null else grid(h, v, page, isDrawing)
        }.let { all -> all.filter { g -> all.none { it !== g && it.box.inset(-1f).let { b -> b.x0 <= g.box.x0 && b.y0 <= g.box.y0 && b.x1 >= g.box.x1 && b.y1 >= g.box.y1 } && it.cells.size > 1 } } }
    }

    /** Why the lines of [g] are those of a chart and not of a table, or null. */
    fun chart(g: Grid, found: Found, page: SourcePage): String? {
        val b = g.box
        val letters = page.lines.flatten().filter { it.c > 32 && it.centerX in b.x0..b.x1 && it.centerY in b.y0..b.y1 }
        // Nothing is printed over the lines of a table.
        val cut = letters.count { c -> val w = (c.x1 - c.x0) * 0.2f; found.vertical.any { it.at > c.x0 + w && it.at < c.x1 - w && it.from < c.base - c.size * 0.5f && it.to > c.base } }
        if (cut >= 3) return "cut $cut"
        // Lines that end in the middle of nowhere.
        val v = found.vertical.filter { it.length > 6f && it.at in b.x0..b.x1 && it.from >= b.y0 - NEAR && it.to <= b.y1 + NEAR }
        fun held(x: Float, y: Float) = y < b.y0 + NEAR || y > b.y1 - NEAR || found.horizontal.any { abs(it.at - y) <= WIDE && x in it.from - NEAR..it.to + NEAR }
        val free = v.sumOf { r -> listOf(r.from, r.to).count { !held(r.at, it) } }
        if (free >= 3) return "free $free"
        // Bars stand on one line and end at any height.
        val fills = found.fills.filter { !isWhite(it.color) && it.box.x0 >= b.x0 - NEAR && it.box.x1 <= b.x1 + NEAR && it.box.y0 >= b.y0 - NEAR && it.box.y1 <= b.y1 + NEAR && it.box.width < b.width * 0.95f }
        fun loose(at: Float, stops: List<Float>) = stops.none { abs(it - at) <= NEAR }
        val upright = fills.filter { f -> !loose(f.box.y1, g.ys) && loose(f.box.y0, g.ys) }.groupBy { (it.box.y1 / 3).toInt() }.values.maxOfOrNull { s -> s.map { (it.box.y0 / 2).toInt() }.distinct().size } ?: 0
        val lying = fills.filter { f -> !loose(f.box.x0, g.xs) && loose(f.box.x1, g.xs) }.groupBy { (it.box.x0 / 3).toInt() }.values.maxOfOrNull { s -> s.map { (it.box.x1 / 2).toInt() }.distinct().size } ?: 0
        val filled = g.cells.count { c -> letters.any { it.centerX in c.box.x0..c.box.x1 && it.centerY in c.box.y0..c.box.y1 } }
        val bars = max(upright, lying)
        return if (bars >= 3 || (bars == 2 || cut + free > 0) && g.cells.size > 20 && filled < g.cells.size * 0.34f) "bars $upright $lying" else null
    }

    /** Charts whose lines have no axis: areas of colour stand across lines of the same length. */
    fun openCharts(found: Found, page: SourcePage): List<PRect> = found.horizontal.filter { it.length > 60f }.groupBy { (it.to / 6).toInt() }.values.filter { it.size >= 5 }.mapNotNull { h ->
        val box = PRect(h.minOf { it.from }, h.minOf { it.at }, h.maxOf { it.to }, h.maxOf { it.at })
        val across = page.vectors.count { f -> !isWhite(f.color) && f.box.width > THIN && f.box.height > THIN && f.box.width < box.width * 0.5f && f.box.centerX in box.x0..box.x1 && h.any { it.at > f.box.y0 + 2 && it.at < f.box.y1 - 2 } }
        box.inset(-1f).takeIf { across >= 3 }
    }

    private fun stops(values: List<Float>): List<Float> = clusters(values.sorted(), WIDE) { it }.map { it.average().toFloat() }

    private fun grid(h: List<Rule>, v: List<Rule>, page: SourcePage, isDrawing: (PRect) -> Boolean): Grid? {
        // Where the outer lines are missing, the ends of the crossing ones show the edge.
        val xs = stops(v.map { it.at } + h.minOf { it.from } + h.maxOf { it.to })
        val ys = stops(h.map { it.at } + v.minOf { it.from } + v.maxOf { it.to })
        val columns = xs.size - 1
        val rows = ys.size - 1
        if (columns < 1 || rows < 1 || columns > 60 || rows > 400) return null
        val box = PRect(xs.first(), ys.first(), xs.last(), ys.last())
        if (box.width < 20f || box.height < 8f || isDrawing(box)) return null
        fun lineAt(rules: List<Rule>, at: Float, from: Float, to: Float): Rule? =
            rules.filter { abs(it.at - at) <= WIDE + 0.5f }.firstOrNull { minOf(it.to, to) - maxOf(it.from, from) >= (to - from) * 0.6f }
        // Cells without a line between them are one cell.
        val owner = IntArray(rows * columns) { it }
        fun root(i: Int): Int { var r = i; while (owner[r] != r) r = owner[r]; return r }
        fun join(a: Int, b: Int) { val x = root(a); val y = root(b); if (x != y) owner[maxOf(x, y)] = minOf(x, y) }
        for (r in 0 until rows) for (c in 0 until columns) {
            if (c + 1 < columns && lineAt(v, xs[c + 1], ys[r], ys[r + 1]) == null) join(r * columns + c, r * columns + c + 1)
            if (r + 1 < rows && lineAt(h, ys[r + 1], xs[c], xs[c + 1]) == null) join(r * columns + c, (r + 1) * columns + c)
        }
        // Joined cells have to form rectangles.
        while (true) {
            var changed = false
            for ((_, group) in owner.indices.groupBy(::root)) {
                val r0 = group.minOf { it / columns }
                val r1 = group.maxOf { it / columns }
                val c0 = group.minOf { it % columns }
                val c1 = group.maxOf { it % columns }
                if ((r1 - r0 + 1) * (c1 - c0 + 1) == group.size) continue
                for (r in r0..r1) for (c in c0..c1) join(group[0], r * columns + c)
                changed = true
                break
            }
            if (!changed) break
        }
        val cells = owner.indices.groupBy(::root).values.map { group ->
            val r0 = group.minOf { it / columns }
            val r1 = group.maxOf { it / columns } + 1
            val c0 = group.minOf { it % columns }
            val c1 = group.maxOf { it % columns } + 1
            GridCell(
                r0, c0, r1 - r0, c1 - c0, PRect(xs[c0], ys[r0], xs[c1], ys[r1]),
                Borders(
                    lineAt(h, ys[r0], xs[c0], xs[c1])?.color, lineAt(h, ys[r1], xs[c0], xs[c1])?.color,
                    lineAt(v, xs[c0], ys[r0], ys[r1])?.color, lineAt(v, xs[c1], ys[r0], ys[r1])?.color,
                ),
            )
        }
        // A frame around the whole page is decoration.
        if (cells.size == 1 && box.width * box.height > page.width * page.height * 0.5f) return null
        return Grid(xs, ys, cells)
    }
}
