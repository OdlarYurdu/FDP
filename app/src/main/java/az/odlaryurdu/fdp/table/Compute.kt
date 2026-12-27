package az.odlaryurdu.fdp.table

import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/** Something with rows and columns: cells of a sheet, or values that came out of a formula. */
internal sealed interface Table {
    val rows: Int
    val columns: Int
    fun at(row: Int, column: Int): Any?

    /** @property area the cells of which each value was made, if there are such */
    class Made(override val rows: Int, override val columns: Int, val area: Area? = null, private val of: (Int, Int) -> Any?) : Table {
        private val values = arrayOfNulls<Any?>(rows * columns).also { v -> for (r in 0 until rows) for (c in 0 until columns) v[r * columns + c] = of(r, c) }
        override fun at(row: Int, column: Int) = values[row * columns + column]
    }

    /** Cells, which are only looked up when they are asked for. */
    class Cells(val sheet: Sheet, val area: Area, private val value: (Sheet, Int, Int) -> Any?) : Table {
        override val rows get() = area.bottom - area.top + 1
        override val columns get() = area.right - area.left + 1
        override fun at(row: Int, column: Int) = value(sheet, area.top + row, area.left + column)
        /** How many rows and columns can have something in them. */
        val usedRows get() = minOf(rows, (sheet.rowCount - area.top).coerceAtLeast(0))
        val usedColumns get() = minOf(columns, (sheet.columnCount - area.left).coerceAtLeast(0))
    }
}

/**
 * Computes formulas. What it does not know becomes #NAME?, as in every table.
 * @param sheet finds one by its name, or the own one for null
 */
internal class Compute(private val names: Map<String, String>, private val since1904: Boolean = false, private val now: LocalDateTime = LocalDateTime.now(), private val sheet: (String?) -> Sheet?) {
    /** What stops the way of a value through a formula. */
    class Stop(val failure: Failure) : RuntimeException(null, null, false, false)
    /** A formula cannot be computed here: it takes too long, or it has something in it that is not known. */
    class Unable : RuntimeException(null, null, false, false)

    /** The cell for which a formula is computed, and how far that is from the one that it was written for. */
    /** @property isTable whether the formula works with whole tables, of which other formulas only take what is in their own row or column */
    class Here(val row: Int, val column: Int, val down: Int = 0, val right: Int = 0, val sheet: String? = null, val isTable: Boolean = false)

    private val read = HashMap<String, Formula?>()
    val locale: Locale = Locale.getDefault()
    val formats = NumberFormats(locale, since1904)
    private val functions by lazy { Functions(this, since1904, now) }
    /** Cells that are being computed, so that a circle ends. */
    private val open = HashSet<Pair<Sheet, Long>>()
    private var depth = 0
    /** How much may still be done. */
    var left = 200_000_000L

    fun spend(work: Int) { left -= work; if (left < 0) throw Unable() }

    /** The value of a formula: a Double, String, Boolean, [Failure], or null. */
    fun value(formula: String, here: Here): Any? {
        val f = read.getOrPut(formula) { try { Formula.of(formula) } catch (_: RuntimeException) { null } } ?: throw Unable()
        return try { single(of(f, here), here) } catch (e: Stop) { e.failure } catch (_: StackOverflowError) { Failure("#NUM!") }
    }

    /** One value where a table would have many: that of the same row or column, or the first. */
    fun single(v: Any?, here: Here): Any? = when (v) {
        is Table -> {
            val a = if (here.isTable) null else if (v is Table.Cells) v.area else (v as? Table.Made)?.area
            if (v.rows == 0 || v.columns == 0) null
            else if (a != null && v.columns == 1 && here.row - a.top in 0 until v.rows) v.at(here.row - a.top, 0)
            else if (a != null && v.rows == 1 && here.column - a.left in 0 until v.columns) v.at(0, here.column - a.left)
            else v.at(0, 0)
        }
        Formula.Missing -> null
        is CharSequence -> v.toString()
        else -> v
    }

    fun of(f: Formula, here: Here): Any? {
        spend(1)
        if (++depth > 400) { depth = 0; throw Stop(Failure("#NUM!")) }
        try {
            return when (f) {
                is Formula.Value -> f.value
                is Formula.Rows -> { val wide = f.rows.maxOf { it.size }; Table.Made(f.rows.size, wide) { r, c -> f.rows[r].getOrElse(c) { Failure("#N/A") } } }
                is Formula.Place -> cells(f, here)
                is Formula.Name -> named(f.name, here)
                is Formula.Sign -> if (f.sign == '@') single(of(f.a, here), here) else each(of(f.a, here)) { v -> when (f.sign) { '-' -> -number(v); '%' -> number(v) / 100; else -> v } }
                is Formula.Join -> join(f, here)
                is Formula.Call -> functions.call(f.name, f.given, here)
            }
        } finally {
            depth--
        }
    }

    private fun named(name: String, here: Here): Any? {
        val text = names[name.lowercase()] ?: throw Unable()
        val f = read.getOrPut(text) { try { Formula.of(text) } catch (_: RuntimeException) { null } } ?: throw Unable()
        return of(f, Here(here.row, here.column, 0, 0, here.sheet, here.isTable))
    }

    private fun cells(f: Formula.Place, here: Here): Any? {
        val s = sheet(f.sheet ?: here.sheet) ?: throw Stop(Failure("#REF!"))
        val a = f.area
        fun row(r: Int, stays: Boolean) = if (stays) r else r + here.down
        fun column(c: Int, stays: Boolean) = if (stays) c else c + here.right
        val top = row(a.top, f.topStays)
        val bottom = row(a.bottom, f.bottomStays)
        val left = column(a.left, f.leftStays)
        val right = column(a.right, f.rightStays)
        if (minOf(top, bottom) < 0 || minOf(left, right) < 0) throw Stop(Failure("#REF!"))
        return Table.Cells(s, Area(minOf(top, bottom), minOf(left, right), maxOf(top, bottom), maxOf(left, right)), ::cell)
    }

    fun cells(s: Sheet, a: Area): Table = Table.Cells(s, a, ::cell)

    /** Fills in the results that the file of [s] does not have. */
    fun fill(s: Sheet) {
        left = minOf(left, 20_000_000L)
        // Sums mostly need what stands before them, some what comes after. What is still left has no value and is shown as its formula.
        for (round in 0..3) {
            var more = false
            for (row in if (round == 1) s.rows.asReversed() else s.rows) for (n in row.cells.indices) {
                val i = if (round == 1) row.cells.lastIndex - n else n
                val c = row.cells[i]
                if (!c.isOpen) continue
                val v = if (round == 3) null else try { cell(s, row.number, row.columns[i]) } catch (_: Unable) { null }
                if (v == null && round < 3) more = true else row.cells[i] = Cell(v ?: "=" + c.formula, c.look, c.formula)
            }
            if (!more) return
        }
    }

    /** What is in a cell. A formula whose result the file does not have is computed first. */
    fun cell(s: Sheet, row: Int, column: Int): Any? {
        spend(1)
        val c = s.cell(row, column) ?: return null
        if (!c.isOpen) return c.number ?: c.value.let { v -> if (v is CharSequence) v.toString() else v ?: if (c.formula != null) "" else null }
        val key = s to Sheet.key(row, column)
        // One that needs itself comes to nothing.
        if (key in open) return 0.0
        if (open.size > 150) throw Unable()
        open += key
        try {
            return value(c.formula.orEmpty(), Here(row, column, sheet = s.name, isTable = c.value === Cell.OPEN_TABLE)) ?: 0.0
        } finally {
            open.remove(key)
        }
    }

    private fun join(f: Formula.Join, here: Here): Any? {
        val a = of(f.a, here)
        val b = of(f.b, here)
        return when (f.sign) {
            // From one place to another, as in A1:INDEX(…).
            ":" -> if (a is Table.Cells && b is Table.Cells) cells(a.sheet, Area(minOf(a.area.top, b.area.top), minOf(a.area.left, b.area.left), maxOf(a.area.bottom, b.area.bottom), maxOf(a.area.right, b.area.right))) else throw Stop(Failure("#REF!"))
            " " -> if (a is Table.Cells && b is Table.Cells) {
                val both = Area(maxOf(a.area.top, b.area.top), maxOf(a.area.left, b.area.left), minOf(a.area.bottom, b.area.bottom), minOf(a.area.right, b.area.right))
                if (both.top > both.bottom || both.left > both.right) throw Stop(Failure("#NULL!")) else cells(a.sheet, both)
            } else throw Stop(Failure("#VALUE!"))
            "," -> Several(listOf(a, b).flatMap { if (it is Several) it.all else listOf(it) })
            else -> both(a, b) { x, y -> join(f.sign, x, y) }
        }
    }

    /** Several places as one thing that is given to a function. */
    class Several(val all: List<Any?>)

    private fun join(sign: String, a: Any?, b: Any?): Any? = when (sign) {
        "+" -> number(a) + number(b)
        "-" -> number(a) - number(b)
        "*" -> number(a) * number(b)
        "/" -> { val x = number(a); val y = number(b); if (y == 0.0) Failure("#DIV/0!") else x / y }
        "^" -> { val x = number(a); val y = number(b); if (x == 0.0 && y == 0.0) Failure("#NUM!") else if (x == 0.0 && y < 0) Failure("#DIV/0!") else x.pow(y) }
        "&" -> text(a) + text(b)
        else -> {
            stop(a); stop(b)
            val c = compare(a, b)
            when (sign) { "=" -> c == 0; "<>" -> c != 0; "<" -> c < 0; ">" -> c > 0; "<=" -> c <= 0; else -> c >= 0 }
        }
    }.let { if (it is Double && !it.isFinite()) Failure("#NUM!") else it }

    /** Does the same with each value of a table, or with the one that there is. */
    fun each(v: Any?, what: (Any?) -> Any?): Any? = if (v is Table && (v.rows > 1 || v.columns > 1)) {
        val (rows, columns) = used(v)
        Table.Made(rows, columns, area(v)) { r, c -> guarded { what(v.at(r, c)) } }
    } else guarded { what(one(v)) }

    fun both(a: Any?, b: Any?, what: (Any?, Any?) -> Any?): Any? {
        val x = a as? Table
        val y = b as? Table
        if ((x == null || x.rows == 1 && x.columns == 1) && (y == null || y.rows == 1 && y.columns == 1)) return guarded { what(one(a), one(b)) }
        val p = x?.let(::used) ?: (1 to 1)
        val q = y?.let(::used) ?: (1 to 1)
        val rows = maxOf(p.first, q.first)
        val columns = maxOf(p.second, q.second)
        fun from(t: Table?, size: Pair<Int, Int>, single: Any?, r: Int, c: Int): Any? {
            if (t == null) return single
            val row = if (size.first == 1) 0 else r
            val column = if (size.second == 1) 0 else c
            return if (row < t.rows && column < t.columns) t.at(row, column) else Failure("#N/A")
        }
        return Table.Made(rows, columns, (if (x != null && (x.rows > 1 || x.columns > 1)) x else y)?.let(::area)) { r, c -> guarded { what(from(x, p, a, r, c), from(y, q, b, r, c)) } }
    }

    fun area(t: Table): Area? = if (t is Table.Cells) t.area else (t as? Table.Made)?.area

    /** Whole columns end where the last cell with something in it is. */
    private fun used(t: Table): Pair<Int, Int> {
        val rows = if (t is Table.Cells && t.rows > 60_000) t.usedRows.coerceAtLeast(1) else t.rows
        val columns = if (t is Table.Cells && t.columns > 16_000) t.usedColumns.coerceAtLeast(1) else t.columns
        if (rows.toLong() * columns > 2_000_000) throw Unable()
        spend(rows * columns)
        return rows to columns
    }

    inline fun guarded(what: () -> Any?): Any? = try { what() } catch (e: Stop) { e.failure }

    fun one(v: Any?): Any? = when (v) { is Table -> if (v.rows > 0 && v.columns > 0) v.at(0, 0) else null; Formula.Missing -> null; is Several -> throw Stop(Failure("#VALUE!")); else -> v }
    fun stop(v: Any?) { if (v is Failure) throw Stop(v) }

    fun number(v: Any?): Double = when (v) {
        null, Formula.Missing -> 0.0
        is Double -> v
        is Boolean -> if (v) 1.0 else 0.0
        is Failure -> throw Stop(v)
        is Table -> number(one(v))
        else -> parse(v.toString()) ?: throw Stop(Failure("#VALUE!"))
    }

    /** A number, a share or a date that is written as words. */
    fun parse(s: String): Double? {
        val t = s.replace('\u00a0', ' ').trim()
        if (NUMBER.matches(t)) return t.toDoubleOrNull()?.takeIf { it.isFinite() }
        if (t.endsWith("%")) return parse(t.dropLast(1))?.div(100)
        if (GROUPED.matches(t)) return t.replace(",", "").toDoubleOrNull()
        if (t.startsWith("$") || t.startsWith("-$")) return parse(t.replaceFirst("$", ""))
        if (t.length > 40 || t.none { it.isDigit() }) return null
        TIME.matchEntire(t)?.let { return time(it) }
        // A day, and maybe a time behind it.
        val space = t.lastIndexOf(' ', t.indexOf(':').let { if (it < 0) return day(t) else it })
        return (day(t.take(space.coerceAtLeast(0)).trim()) ?: return null) + (TIME.matchEntire(t.drop(space + 1))?.let(::time) ?: return null)
    }

    private fun time(m: MatchResult): Double {
        val (h, min, sec, half) = m.destructured
        val hour = h.toInt().let { if (half.isEmpty()) it else it % 12 + if (half.startsWith("p", true)) 12 else 0 }
        return (hour * 3600 + min.toInt() * 60 + (sec.toIntOrNull() ?: 0)) / 86_400.0
    }

    /** A date in one of the ways that people write it. */
    private fun day(s: String): Double? {
        val parts = s.split('-', '/', '.', ' ', ',').filter { it.isNotEmpty() }
        if (parts.size !in 2..3) return null
        val word = parts.indexOfFirst { it[0].isLetter() }
        val month = if (word < 0) 0 else java.time.Month.entries.firstOrNull { m -> parts[word].length >= 3 && listOf(Locale.ENGLISH, locale).any { m.getDisplayName(java.time.format.TextStyle.FULL, it).startsWith(parts[word], ignoreCase = true) } }?.value ?: return null
        val n = parts.filterIndexed { i, _ -> i != word }.map { it.toIntOrNull() ?: return null }
        val usual = NumberFormats.builtIn(14, locale).orEmpty()
        val (y, m, d) = when {
            word >= 0 -> if (n.size == 1) (if (n[0] > 31) listOf(n[0], month, 1) else listOf(now.year, month, n[0])) else if (n[0] > 31) listOf(n[0], month, n[1]) else listOf(n[1], month, n[0])
            n.size == 2 -> if (usual.indexOf('m') < usual.indexOf('d')) listOf(now.year, n[0], n[1]) else listOf(now.year, n[1], n[0])
            parts[0].length == 4 -> n
            usual.indexOf('m') < usual.indexOf('d') -> listOf(n[2], n[0], n[1])
            else -> listOf(n[2], n[1], n[0])
        }
        // Two digits mean the last century from 30 on.
        val year = if (y in 0..29) y + 2000 else if (y in 30..99) y + 1900 else y
        return if (year !in 1900..9999) null else runCatching { serial(LocalDate.of(year, m, d)) }.getOrNull()
    }

    fun text(v: Any?): String = when (v) {
        null, Formula.Missing -> ""
        is Double -> if (v == floor(v) && abs(v) < 1e15) v.toLong().toString() else formats.show(v, NumberFormats.GENERAL).text
        is Boolean -> if (v) "TRUE" else "FALSE"
        is Failure -> throw Stop(v)
        is Table -> text(one(v))
        else -> v.toString()
    }

    fun truth(v: Any?): Boolean = when (v) {
        null, Formula.Missing -> false
        is Boolean -> v
        is Double -> v != 0.0
        is Failure -> throw Stop(v)
        is Table -> truth(one(v))
        else -> when (v.toString().uppercase()) { "TRUE" -> true; "FALSE" -> false; else -> throw Stop(Failure("#VALUE!")) }
    }

    /** Days are counted from the beginning of 1900, with a 29th of February in that year that never was. */
    fun serial(d: LocalDate): Double = if (since1904) d.toEpochDay() + 24_107.0 else (d.toEpochDay() + 25_569.0).let { if (it < 61) it - 1 else it }
    fun date(serial: Double): LocalDate {
        if (serial < 0 || serial > 2_958_466) throw Stop(Failure("#NUM!"))
        val n = floor(serial).toLong()
        return LocalDate.ofEpochDay(if (since1904) n - 24_107 else (if (n < 60) n + 1 else n) - 25_569)
    }

    companion object {
        private val NUMBER = Regex("""[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?""")
        private val GROUPED = Regex("""-?\d{1,3}(,\d{3})+(\.\d+)?""")
        private val TIME = Regex("""(\d{1,2}):(\d{2})(?::(\d{2}))? ?([AaPp][Mm])?""")

        /** Numbers come before words, and those before yes and no. Words are alike in small and capital letters. */
        fun compare(a: Any?, b: Any?): Int {
            val x = a ?: when (b) { is Double -> 0.0; is Boolean -> false; null -> return 0; else -> "" }
            val y = b ?: when (x) { is Double -> 0.0; is Boolean -> false; else -> "" }
            fun kind(v: Any) = when (v) { is Double -> 0; is Boolean -> 2; else -> 1 }
            if (kind(x) != kind(y)) return kind(x) - kind(y)
            return when (x) {
                // The last digits of what was computed do not count.
                is Double -> (y as Double).let { if (x == it || abs(x - it) <= abs(x) * 4e-16) 0 else x.compareTo(it) }
                is Boolean -> x.compareTo(y as Boolean)
                else -> x.toString().compareTo(y.toString(), ignoreCase = true)
            }
        }
    }
}
