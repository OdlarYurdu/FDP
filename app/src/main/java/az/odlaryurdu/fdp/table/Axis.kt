package az.odlaryurdu.fdp.table

import kotlin.math.ceil

/** Rows or columns one after the other, each with a size of its own; a hidden one has none. A million of them must stay exact. */
class Axis(val count: Int, size: (Int) -> Float) {
    /** In eighths of a pixel. */
    private val starts = IntArray(count + 1).also { s -> for (i in 0 until count) s[i + 1] = s[i] + (size(i).coerceIn(0f, 2000f) * 8).toInt() }

    fun start(i: Int): Double = starts[i.coerceIn(0, count)] / 8.0
    fun size(i: Int): Float = if (i in 0 until count) (starts[i + 1] - starts[i]) / 8f else 0f
    fun isHidden(i: Int) = i !in 0 until count || starts[i] == starts[i + 1]

    /** The one at [place], or the nearest. */
    fun at(place: Double): Int {
        val p = (place * 8).toInt()
        var low = 0
        var high = count - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (starts[mid] <= p) low = mid else high = mid - 1
        }
        return low
    }

    /** The next one that can be seen from [i] on in the direction [step], or [i] itself when there is none. */
    fun next(i: Int, step: Int): Int {
        var n = i + step
        while (n in 0 until count && isHidden(n)) n += step
        return if (n in 0 until count) n else i
    }

    companion object {
        /** Empty places beyond the last one that is used. */
        private const val MORE_ROWS = 200
        private const val MORE_COLUMNS = 60

        fun columns(sheet: Sheet, own: Map<Int, Float> = emptyMap()) =
            Axis((sheet.reach.second + 1 + MORE_COLUMNS).coerceAtMost(Names.MOST_COLUMNS)) { own[it] ?: sheet.widths[it] ?: sheet.usualWidth }

        /** Rows without a height of their own are as high as what is in them needs. */
        fun rows(sheet: Sheet, columns: Axis): Axis {
            val heights = HashMap<Int, Float>()
            val large = sheet.looks.map { it.wrap || it.size > 12f }
            for (row in sheet.rows) {
                if (row.hidden) heights[row.number] = 0f else if (row.height != null) heights[row.number] = row.height else {
                    var need = 0f
                    for ((i, cell) in row.cells.withIndex()) {
                        if (cell.value == null || sheet.looks.getOrNull(cell.look)?.turn != 0 || large.getOrNull(cell.look) != true) continue
                        val look = sheet.looks[cell.look]
                        val letter = look.size * 4 / 3 * 0.5f
                        val room = ((columns.size(row.columns[i]) - 6) / letter).coerceAtLeast(1f)
                        val lines = if (look.wrap) cell.value.toString().split('\n').sumOf { ceil(it.length / room).toInt().coerceAtLeast(1) } else 1
                        need = maxOf(need, lines.coerceAtMost(25) * look.size * 4 / 3 * 1.364f)
                    }
                    if (need > sheet.usualHeight) heights[row.number] = need
                }
            }
            return Axis((sheet.reach.first + 1 + MORE_ROWS).coerceAtMost(Names.MOST_ROWS)) { heights[it] ?: sheet.usualHeight }
        }
    }
}
