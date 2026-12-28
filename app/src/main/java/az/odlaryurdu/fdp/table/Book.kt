package az.odlaryurdu.fdp.table

/** A workbook, whose sheets are read when they are looked at. Colours are ARGB; null means the usual one. */
interface Book {
    val tabs: List<Tab>
    /** The sheet that was in front when the file was saved. */
    val active: Int

    /** Blocking. */
    fun load(tab: Int): Sheet

    /** The first rows of a sheet that takes long to read, without what lies on it. Null for any other. Blocking. */
    fun glance(tab: Int): Sheet? = null

    class Tab(val name: String, val colour: Int?)
}

enum class Side { USUAL, LEFT, CENTRE, RIGHT }
enum class Level { TOP, MIDDLE, BOTTOM }
enum class FontKind { SANS, SERIF, MONO, ARIAL, CAMBRIA, MATH }

/** @property width 1 for a thin line, 2 and 3 for thicker ones */
data class Edge(val width: Int, val colour: Int?, val dashed: Boolean = false, val double: Boolean = false)

/** A sign beside a value. The first one of a [set] is for the least values. */
data class Mark(val set: String, val step: Int, val alone: Boolean)

/** How a cell looks. */
data class Look(
    val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false,
    val size: Float = 11f, val font: FontKind = FontKind.SANS, val colour: Int? = null, val fill: Int? = null,
    val side: Side = Side.USUAL, val level: Level = Level.BOTTOM, val wrap: Boolean = false, val indent: Int = 0,
    val left: Edge? = null, val top: Edge? = null, val right: Edge? = null, val bottom: Edge? = null,
    val format: String = "General",
    /** How much of the cell a bar fills, from 0 to 1, and its colour. */
    val bar: Float = 0f, val barColour: Int = 0, val barFrom: Float = 0f, val barFades: Boolean = false,
    /** Only the bar is shown, without the value. */
    val barAlone: Boolean = false,
    /** How far the words are turned to the left, in degrees from -90 to 90, or [STACKED]. */
    val turn: Int = 0,
    /** Letters as small as they must be to fit. */
    val shrink: Boolean = false,
    /** In the middle of this cell and the empty ones after it that are alike. */
    val across: Boolean = false,
    /** Lines from corner to corner. */
    val rising: Edge? = null, val falling: Edge? = null,
    val mark: Mark? = null,
) {
    /** The letters that come with the app and are as wide as those that are asked for. */
    val face get() = when (font) { FontKind.SANS -> "Carlito"; FontKind.SERIF -> "LiberationSerif"; FontKind.MONO -> "LiberationMono"; FontKind.ARIAL -> "LiberationSans"; FontKind.CAMBRIA -> "Caladea"; FontKind.MATH -> "STIXTwoMath" } +
        if (font == FontKind.MATH) "-Regular" else if (bold && italic) "-BoldItalic" else if (bold) "-Bold" else if (italic) "-Italic" else "-Regular"

    companion object {
        /** One letter below the other. */
        const val STACKED = 255
    }
}

/** Words of which some look unlike the others. Each run goes on to the next one, and what is before the first looks like the cell. */
class Rich(private val text: String, val runs: List<Run>) : CharSequence by text {
    /** @property rise 1 for letters above the line, -1 for those below */
    class Run(val start: Int, val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean, val size: Float, val font: FontKind, val colour: Int?, val rise: Int = 0) {
        fun on(l: Look) = l.copy(bold = bold, italic = italic, underline = underline, strike = strike, size = size, font = font, colour = colour)
    }

    override fun toString() = text
    override fun equals(other: Any?) = other is Rich && other.text == text
    override fun hashCode() = text.hashCode()
}

/** What a formula has come to when it cannot be computed, like #DIV/0! */
@JvmInline
value class Failure(val text: String)

/** @property value a String, [Rich], Double, Boolean or [Failure], or null for a cell that only has a look */
class Cell(val value: Any?, val look: Int, val formula: String? = null) {
    val number: Double? get() = value as? Double ?: (value as? TextBook.Written)?.number
    internal val isOpen get() = value === OPEN || value === OPEN_TABLE

    companion object {
        /** Stands for the result of a formula that the file does not have. */
        internal val OPEN = Any()
        /** The same for a formula that works with whole tables. */
        internal val OPEN_TABLE = Any()
    }
}

/**
 * @property height in pixels of which 96 make an inch, or null for the usual height
 * @property look of those places that have no cell, 0 for that of their columns
 */
class Row(val number: Int, val columns: IntArray, val cells: Array<Cell>, val height: Float?, val hidden: Boolean, val look: Int = 0) {
    fun at(column: Int): Cell? = columns.binarySearch(column).let { if (it < 0) null else cells[it] }
}

/** Cells from [top] and [left] to [bottom] and [right], all included and counted from 0. */
data class Area(val top: Int, val left: Int, val bottom: Int, val right: Int) {
    operator fun contains(at: Pair<Int, Int>) = has(at.first, at.second)
    fun has(row: Int, column: Int) = row in top..bottom && column in left..right
    fun touches(o: Area) = o.top <= bottom && o.bottom >= top && o.left <= right && o.right >= left
    val isOne get() = top == bottom && left == right
    override fun toString() = Names.cell(top, left) + if (isOne) "" else ":" + Names.cell(bottom, right)
}

/** Changes looks of cells in an area, like the stripes of a table or a colour that depends on the value. */
interface Dress {
    val areas: List<Area>
    fun on(look: Look, cell: Cell?, row: Int, column: Int): Look
}

class Sheet(
    val name: String,
    /** In order. Rows without anything in them are missing. */
    val rows: List<Row>,
    val looks: List<Look>,
    /** Widths in pixels of those columns that have their own, 0 for hidden ones. */
    val widths: Map<Int, Float> = emptyMap(),
    val usualWidth: Float = 64f,
    val usualHeight: Float = 20f,
    val merged: List<Area> = emptyList(),
    val frozenRows: Int = 0,
    val frozenColumns: Int = 0,
    val grid: Boolean = true,
    val dresses: List<Dress> = emptyList(),
    val notes: Map<Long, String> = emptyMap(),
    val links: Map<Long, String> = emptyMap(),
    /** What lies over the cells, the lowest first. */
    val drawings: List<Drawing> = emptyList(),
    /** Small charts inside cells. */
    val sparks: Map<Long, Spark> = emptyMap(),
    /** How many things that lie over the cells cannot be shown. */
    val lost: Int = 0,
    /** Rows that were too many to be read. */
    val cut: Boolean = false,
    val since1904: Boolean = false,
    /** The looks of columns in places that have no cell. */
    val columnLooks: Map<Int, Int> = emptyMap(),
    /** Whether there are no cells but one chart that takes all the room. */
    val isChart: Boolean = false,
) {
    val rowCount = maxOf(rows.lastOrNull()?.number?.plus(1) ?: 0, merged.maxOfOrNull { it.bottom + 1 } ?: 0)
    val columnCount = maxOf(rows.maxOfOrNull { r -> r.columns.lastOrNull()?.plus(1) ?: 0 } ?: 0, merged.maxOfOrNull { it.right + 1 } ?: 0)

    /** Where [number] is in [rows], or as with a binary search where it would be. */
    fun indexOf(number: Int): Int {
        var low = 0
        var high = rows.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val n = rows[mid].number
            if (n < number) low = mid + 1 else if (n > number) high = mid - 1 else return mid
        }
        return -low - 1
    }

    /** The last row and column that anything reaches, also a picture. */
    val reach: Pair<Int, Int> by lazy { maxOf(rowCount - 1, drawings.maxOfOrNull { it.anchor.last.first } ?: -1) to maxOf(columnCount - 1, drawings.maxOfOrNull { it.anchor.last.second } ?: -1) }

    fun row(number: Int): Row? = indexOf(number).let { if (it < 0) null else rows[it] }
    fun cell(row: Int, column: Int): Cell? = row(row)?.at(column)
    fun mergedAt(row: Int, column: Int): Area? = merged.firstOrNull { it.has(row, column) }

    fun look(cell: Cell?, row: Int, column: Int): Look {
        var look = looks.getOrNull(cell?.look ?: row(row)?.look?.takeIf { it != 0 } ?: columnLooks[column] ?: 0) ?: Look()
        for (d in dresses) if (d.areas.any { it.has(row, column) }) look = d.on(look, cell, row, column)
        return look
    }

    companion object {
        fun key(row: Int, column: Int) = row.toLong() shl 20 or column.toLong()
    }
}

/** Names of cells as in every table: columns by letters, rows by numbers. */
object Names {
    const val MOST_ROWS = 1 shl 20
    const val MOST_COLUMNS = 1 shl 14

    fun column(n: Int): String {
        var i = n + 1
        var name = ""
        while (i > 0) {
            name = ('A' + (i - 1) % 26) + name
            i = (i - 1) / 26
        }
        return name
    }

    fun cell(row: Int, column: Int) = column(column) + (row + 1)

    /** Row and column of a name like B5 or $B$5, or null. */
    fun parse(name: CharSequence): Pair<Int, Int>? {
        var i = 0
        var column = 0
        var row = 0L
        if (i < name.length && name[i] == '$') i++
        val letters = i
        while (i < name.length && name[i].let { it in 'A'..'Z' || it in 'a'..'z' }) column = column * 26 + (name[i++].code and 0x1F).also { if (i - letters > 3) return null }
        if (i == letters) return null
        if (i < name.length && name[i] == '$') i++
        val digits = i
        while (i < name.length && name[i] in '0'..'9') row = row * 10 + (name[i++] - '0').also { if (i - digits > 7) return null }
        if (i == digits || i != name.length || row !in 1..MOST_ROWS || column !in 1..MOST_COLUMNS) return null
        return row.toInt() - 1 to column - 1
    }

    fun area(name: String): Area? {
        val a = parse(name.substringBefore(':')) ?: return null
        val b = if (':' in name) parse(name.substringAfter(':')) ?: return null else a
        return Area(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
    }
}
