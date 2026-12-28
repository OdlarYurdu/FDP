package az.odlaryurdu.fdp.table

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What is chosen in a sheet: from one place to another, in cells, whole rows, whole columns, or everything. */
data class Choice(val row: Int, val column: Int, val toRow: Int = row, val toColumn: Int = column, val kind: Kind = Kind.CELLS) {
    enum class Kind { CELLS, ROWS, COLUMNS, ALL }
}

/** What adding up the chosen cells comes to. */
/** @property format how these numbers are written in the sheet, or [NumberFormats.GENERAL] when they are not all of one kind */
class Totals(val filled: Int, val numbers: Int, val sum: Double, val least: Double, val most: Double, val format: String)

/**
 * Where one is in a sheet. Places in the sheet are in pixels of which 96 make an inch, those on the screen in its own.
 * @property isWhole false while only the first rows have been read
 */
@Stable
class SheetView(val sheet: Sheet, val formats: NumberFormats, val density: Float, val isWhole: Boolean = true) {
    private val ownWidths = HashMap<Int, Float>()
    var columns by mutableStateOf(Axis.columns(sheet))
        private set
    val rows = Axis.rows(sheet, columns)
    /** How far one has gone, behind what stands still. */
    var x by mutableDoubleStateOf(0.0)
        private set
    var y by mutableDoubleStateOf(0.0)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    private var width by mutableFloatStateOf(0f)
    private var height by mutableFloatStateOf(0f)
    var choice by mutableStateOf<Choice?>(null)
    /** A cell to be brought into sight. */
    var wanted by mutableStateOf<Pair<Int, Int>?>(null)

    val scale get() = density * zoom
    val headHeight = 26 * density
    val headWidth = (rows.count.toString().length * 7.5f + 14) * density
    /** What stands still would leave no room for the rest on a small screen. */
    val frozenColumns get() = if (columns.start(sheet.frozenColumns) * scale > (width - headWidth) * 0.6) 0 else sheet.frozenColumns
    val frozenRows get() = if (rows.start(sheet.frozenRows) * scale > (height - headHeight) * 0.6) 0 else sheet.frozenRows
    val frozenWidth get() = (columns.start(frozenColumns) * scale).toFloat()
    val frozenHeight get() = (rows.start(frozenRows) * scale).toFloat()

    /** A finger is choosing. Nothing may move away under it. */
    var isChoosing = false

    fun resize(w: Float, h: Float) {
        val before = height
        width = w
        height = h
        scrollBy(0f, 0f)
        // What is said about a cell takes room below, and must not cover the cell itself.
        val cell = area?.takeIf { choice?.kind == Choice.Kind.CELLS && !isChoosing && it.bottom >= frozenRows } ?: return
        val bottom = screenY(cell.bottom) + rows.size(cell.bottom) * scale
        if (h < before && bottom > h && screenY(cell.bottom) < before) scrollBy(0f, bottom - h + 6 * density)
    }

    val isReady get() = width > 0

    private val maxX get() = (columns.start(sheet.reach.second + 2) - columns.start(frozenColumns) - (width - headWidth - frozenWidth) / scale).coerceAtLeast(0.0)
    private val maxY get() = (rows.start(sheet.reach.first + 3) - rows.start(frozenRows) - (height - headHeight - frozenHeight) / scale).coerceAtLeast(0.0)

    /** How far down one is, from 0 to 1. */
    val progress get() = maxY.let { if (it == 0.0) 0f else (y / it).toFloat() }
    /** How many screens long the sheet is. */
    val screens get() = (maxY * scale / (height - headHeight).coerceAtLeast(1f)).toFloat()

    /** Takes the place of [old], which had only the first rows. */
    fun follow(old: SheetView) {
        width = old.width
        height = old.height
        zoom = old.zoom
        choice = old.choice
        wanted = old.wanted
        for ((column, w) in old.ownWidths) widen(column, w)
        x = old.x.coerceIn(0.0, maxX)
        y = old.y.coerceIn(0.0, maxY)
    }

    fun goTo(progress: Float) { y = maxY * progress.coerceIn(0f, 1f) }

    /** Moves by pixels of the screen. Returns whether that was possible in each direction. */
    fun scrollBy(dx: Float, dy: Float): Pair<Boolean, Boolean> {
        val (oldX, oldY) = x to y
        x = (x + dx / scale).coerceIn(0.0, maxX)
        y = (y + dy / scale).coerceIn(0.0, maxY)
        return (x != oldX) to (y != oldY)
    }

    /** Changes the size, while what is at a place of the screen stays there. */
    fun zoomBy(factor: Float, atX: Float, atY: Float) {
        val left = (atX - headWidth - frozenWidth).coerceAtLeast(0f)
        val top = (atY - headHeight - frozenHeight).coerceAtLeast(0f)
        val placeX = x + left / scale
        val placeY = y + top / scale
        zoom = (zoom * factor).coerceIn(LEAST_ZOOM, MOST_ZOOM)
        x = (placeX - left / scale).coerceIn(0.0, maxX)
        y = (placeY - top / scale).coerceIn(0.0, maxY)
    }

    // ---- Places on the screen -----------------------------------------------------------------

    /** Where the sheet begins on the screen, for columns that stand still or move. */
    fun originX(still: Boolean): Double = if (still) headWidth.toDouble() else headWidth + frozenWidth - (columns.start(frozenColumns) + x) * scale
    fun originY(still: Boolean): Double = if (still) headHeight.toDouble() else headHeight + frozenHeight - (rows.start(frozenRows) + y) * scale

    fun screenX(column: Int) = (originX(column < frozenColumns) + columns.start(column) * scale).toFloat()
    fun screenY(row: Int) = (originY(row < frozenRows) + rows.start(row) * scale).toFloat()

    fun columnAt(px: Float) = columns.at((px - originX(px < headWidth + frozenWidth)) / scale)
    fun rowAt(px: Float) = rows.at((px - originY(px < headHeight + frozenHeight)) / scale)

    /** Where to go so that a cell is in sight, as the way on the screen. */
    fun wayTo(row: Int, column: Int): Pair<Float, Float> {
        val area = sheet.mergedAt(row, column) ?: Area(row, column, row, column)
        fun way(start: Float, end: Float, from: Float, to: Float) = when {
            start < from -> start - from - 12 * density
            end > to -> minOf(end - to + 12 * density, start - from)
            else -> 0f
        }
        val dx = if (area.left < frozenColumns) 0f else way(screenX(area.left), screenX(area.right) + columns.size(area.right) * scale, headWidth + frozenWidth, width)
        val dy = if (area.top < frozenRows) 0f else way(screenY(area.top), screenY(area.bottom) + rows.size(area.bottom) * scale, headHeight + frozenHeight, height)
        return dx to dy
    }

    /** The uppermost chart or picture at a place of the screen. Figures only cover cells and are nothing to be opened. */
    fun drawingAt(px: Float, py: Float): Drawing? {
        val sx = (px - originX(px < headWidth + frozenWidth)) / scale
        val sy = (py - originY(py < headHeight + frozenHeight)) / scale
        return sheet.drawings.lastOrNull { it.opens && it.anchor.box(columns, rows).has(sx, sy) }
    }

    /** Those charts and pictures that can be seen now. */
    fun drawingsInSight(): List<Drawing> {
        val left = (headWidth + frozenWidth - originX(false)) / scale
        val top = (headHeight + frozenHeight - originY(false)) / scale
        return sheet.drawings.filter { it.opens && it.anchor.box(columns, rows).touches(left, top, left + width / scale, top + height / scale) }
    }

    // ---- Choosing -----------------------------------------------------------------------------

    /** All cells that are chosen, with the whole of those that are joined. */
    val area: Area? get() = choice?.let(::areaOf)

    private fun areaOf(c: Choice): Area {
        val lastRow = (sheet.rowCount - 1).coerceAtLeast(0)
        val lastColumn = (sheet.columnCount - 1).coerceAtLeast(0)
        var a = when (c.kind) {
            Choice.Kind.CELLS -> Area(minOf(c.row, c.toRow), minOf(c.column, c.toColumn), maxOf(c.row, c.toRow), maxOf(c.column, c.toColumn))
            Choice.Kind.ROWS -> return Area(minOf(c.row, c.toRow), 0, maxOf(c.row, c.toRow), lastColumn)
            Choice.Kind.COLUMNS -> return Area(0, minOf(c.column, c.toColumn), lastRow, maxOf(c.column, c.toColumn))
            Choice.Kind.ALL -> return Area(0, 0, lastRow, lastColumn)
        }
        // One that is joined may bring in another one.
        repeat(10) {
            val before = a
            for (m in sheet.merged) if (m.touches(a)) a = Area(minOf(a.top, m.top), minOf(a.left, m.left), maxOf(a.bottom, m.bottom), maxOf(a.right, m.right))
            if (a == before) return a
        }
        return a
    }

    fun choose(row: Int, column: Int) {
        val m = sheet.mergedAt(row, column)
        choice = Choice(m?.top ?: row, m?.left ?: column)
    }

    /** The cell beside the chosen one, for those who cannot touch it. */
    fun step(down: Int, right: Int) {
        val a = area ?: return choose(0, 0)
        val row = if (down > 0) rows.next(a.bottom, 1) else if (down < 0) rows.next(a.top, -1) else a.top
        val column = if (right > 0) columns.next(a.right, 1) else if (right < 0) columns.next(a.left, -1) else a.left
        choose(row, column)
        wanted = row to column
    }

    fun text(cell: Cell?, row: Int, column: Int): String = if (cell?.value == null) "" else formats.show(cell.value, sheet.look(cell, row, column).format).text

    /** All that the file says about the value of a cell, however it is shown there. */
    fun fullText(cell: Cell?, row: Int, column: Int): String {
        val value = cell?.value ?: return ""
        if (value !is Double) return formats.show(value, NumberFormats.GENERAL).text
        val shown = text(cell, row, column)
        return if (formats.isDate(sheet.look(cell, row, column).format)) shown else formats.full(value).let { if (it == shown) it else "$shown  ·  $it" }
    }

    private inline fun each(a: Area, what: (row: Int, column: Int, cell: Cell) -> Unit) {
        var i = sheet.indexOf(a.top).let { if (it < 0) -it - 1 else it }
        while (i < sheet.rows.size && sheet.rows[i].number <= a.bottom) {
            val row = sheet.rows[i++]
            if (!row.hidden) for ((k, cell) in row.cells.withIndex()) if (row.columns[k] in a.left..a.right && cell.value != null) what(row.number, row.columns[k], cell)
        }
    }

    /** Takes long when much is chosen. */
    fun totals(a: Area): Totals {
        var filled = 0
        var numbers = 0
        // With what is lost at every step, or many small sums would end in 0000001.
        var sum = 0.0
        var lost = 0.0
        var least = Double.MAX_VALUE
        var most = -Double.MAX_VALUE
        var format: String? = null
        each(a) { r, c, cell ->
            filled++
            cell.number?.let { v ->
                numbers++
                val part = v - lost
                val next = sum + part
                lost = next - sum - part
                sum = next
                least = minOf(least, v)
                most = maxOf(most, v)
                val own = sheet.look(cell, r, c).format
                if (format == null) format = own else if (format != own) format = NumberFormats.GENERAL
            }
        }
        return Totals(filled, numbers, sum, least, most, format ?: NumberFormats.GENERAL)
    }

    /** What is chosen as text, with tabs between the cells, as every table takes it. Null when it is too much. */
    fun copy(a: Area, most: Int = 300_000): String? {
        val out = StringBuilder()
        for (r in a.top..a.bottom) {
            if (rows.isHidden(r)) continue
            if (r > a.top) out.append('\n')
            val row = sheet.row(r)
            for (c in a.left..a.right) {
                if (c > a.left) out.append('\t')
                val text = text(row?.at(c), r, c)
                out.append(if (a.isOne || text.none { it == '\n' || it == '\t' || it == '"' }) text else "\"" + text.replace("\"", "\"\"") + "\"")
            }
            if (out.length > most) return null
        }
        return out.toString()
    }

    fun widen(column: Int, width: Float) {
        ownWidths[column] = width.coerceIn(12f, 800f)
        columns = Axis.columns(sheet, ownWidths)
    }

    /** Makes everything as large as the screen is wide, within limits. */
    fun fitScreen() {
        val all = columns.start(sheet.reach.second + 1).coerceAtLeast(1.0)
        zoomBy(((width - headWidth) / (all * density) / zoom).toFloat(), 0f, 0f)
        x = 0.0
    }

    companion object {
        const val LEAST_ZOOM = 0.5f
        const val MOST_ZOOM = 4f
    }
}
