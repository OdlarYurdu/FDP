package az.odlaryurdu.fdp.table

import az.odlaryurdu.fdp.table.Compute.Here
import az.odlaryurdu.fdp.table.Compute.Several
import az.odlaryurdu.fdp.table.Compute.Stop
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

/** The functions that formulas can call. */
internal class Functions(private val c: Compute, private val since1904: Boolean, private val now: LocalDateTime) {
    /** What a function is given. Each thing is computed when it is asked for, so that IF leaves alone what it does not need. */
    private inner class Given(val all: List<Formula>, val here: Here, private val done: List<Any?>? = null) {
        val size get() = done?.size ?: all.size
        private val known = arrayOfNulls<Any?>(size)
        private val isKnown = BooleanArray(size)

        fun raw(i: Int): Any? {
            if (i >= size) fail("#VALUE!")
            if (done != null) return done[i]
            if (!isKnown[i]) { known[i] = c.of(all[i], here); isKnown[i] = true }
            return known[i]
        }
        fun has(i: Int) = i < size && !(done?.get(i) === Formula.Missing || done == null && (all[i] as? Formula.Value)?.value === Formula.Missing)
        fun one(i: Int): Any? = c.single(raw(i), here).also(c::stop)
        fun n(i: Int): Double = c.number(one(i))
        fun n(i: Int, usual: Double) = if (has(i)) n(i) else usual
        fun int(i: Int): Int = floor(n(i)).let { if (abs(it) > 1e9) fail("#NUM!") else it.toInt() }
        fun int(i: Int, usual: Int) = if (has(i)) int(i) else usual
        fun t(i: Int): String = c.text(one(i))
        fun b(i: Int, usual: Boolean) = if (has(i)) c.truth(one(i)) else usual
        fun table(i: Int): Table = raw(i).let { v -> v as? Table ?: Table.Made(1, 1) { _, _ -> c.one(v).also(c::stop) } }
        fun date(i: Int): LocalDate = c.date(n(i))
    }

    private fun fail(name: String): Nothing = throw Stop(Failure(name))

    private fun each(v: Any?, what: (Any?) -> Unit) {
        when (v) {
            is Several -> v.all.forEach { each(it, what) }
            is Table.Cells -> cells(v) { _, _, x -> what(x) }
            is Table -> for (r in 0 until v.rows) for (k in 0 until v.columns) what(v.at(r, k))
            else -> what(v)
        }
    }

    /** Only those that have something in them, so that whole columns are no work. */
    private inline fun cells(v: Table.Cells, what: (Int, Int, Any?) -> Unit) {
        val a = v.area
        var i = v.sheet.indexOf(a.top).let { if (it < 0) -it - 1 else it }
        while (i < v.sheet.rows.size) {
            val row = v.sheet.rows[i++]
            if (row.number > a.bottom) break
            var k = row.columns.binarySearch(a.left).let { if (it < 0) -it - 1 else it }
            while (k < row.columns.size && row.columns[k] <= a.right) {
                val column = row.columns[k++]
                if (row.cells[k - 1].let { it.value != null || it.formula != null }) what(row.number - a.top, column - a.left, c.cell(v.sheet, row.number, column))
            }
        }
    }

    /** All numbers: those in cells as they are, and whatever is given directly as a number. */
    private fun Given.numbers(from: Int = 0, until: Int = size): DoubleArray {
        val out = Many()
        for (i in from until until) {
            val v = raw(i)
            if (v is Table || v is Several) each(v) { x -> if (x is Double) out += x else c.stop(x) } else if (has(i)) out += c.number(v)
        }
        return out.all()
    }

    private class Many {
        private var list = DoubleArray(16)
        private var n = 0
        operator fun plusAssign(v: Double) { if (n == list.size) list = list.copyOf(n * 2); list[n++] = v }
        fun all(): DoubleArray = list.copyOf(n)
    }

    /** With words as nothing and yes as one. */
    private fun Given.numbersA(): DoubleArray {
        val out = Many()
        for (i in 0 until size) each(raw(i)) { x -> c.stop(x); if (x != null) out += if (x is Double) x else if (x == true) 1.0 else 0.0 }
        return out.all()
    }

    fun call(name: String, given: List<Formula>, here: Here): Any? {
        val simple = SIMPLE[name]
        if (simple != null) {
            val g = Given(given, here)
            val values = List(g.size) { g.raw(it) }
            // Given a table where one value belongs, the function does its work for each.
            val large = values.filter { it is Table && (it.rows > 1 || it.columns > 1) }
            if (large.isEmpty()) return result(simple(g))
            var rows = 1
            var columns = 1
            for (t in large) { t as Table; rows = maxOf(rows, if (t is Table.Cells) t.usedRows.coerceAtLeast(1) else t.rows); columns = maxOf(columns, if (t is Table.Cells) t.usedColumns.coerceAtLeast(1) else t.columns) }
            if (rows.toLong() * columns > 500_000) throw Compute.Unable()
            c.spend(rows * columns)
            return Table.Made(rows, columns, large.firstNotNullOfOrNull { c.area(it as Table) }) { r, k ->
                c.guarded { result(simple(Given(given, here, values.map { v -> if (v is Table) { val y = if (v.rows == 1) 0 else r; val x = if (v.columns == 1) 0 else k; if (y < v.rows && x < v.columns) v.at(y, x) else Failure("#N/A") } else v }))) }
            }
        }
        return result((WHOLE[name] ?: throw Compute.Unable())(Given(given, here)))
    }

    private fun result(v: Any?): Any? = when (v) { is Int -> v.toDouble(); is Long -> v.toDouble(); is Double -> if (v.isFinite()) v else fail("#NUM!"); else -> v }

    // ---- For one value ------------------------------------------------------------------------

    private fun rounded(v: Double, digits: Int, how: java.math.RoundingMode): Double {
        if (abs(digits) > 300 || v == 0.0) return v
        return java.math.BigDecimal(v.toString()).setScale(digits, how).toDouble()
    }

    private fun multiple(v: Double, step: Double, up: Boolean): Double = if (step == 0.0) 0.0 else (v / step).let { q -> val near = Math.rint(q); if (abs(q - near) < 1e-9) near else if (up) ceil(q) else floor(q) } * step
    private fun combine(n: Double, k: Double): Double { if (n < k || k < 0 || k > 1e6) fail("#NUM!"); var r = 1.0; val m = minOf(k, n - k).toInt(); for (i in 1..m) r = r * (n - m + i) / i; return Math.rint(r) }
    private fun factorial(n: Double): Double { if (n < 0 || n > 170) fail("#NUM!"); var r = 1.0; for (i in 2..n.toInt()) r *= i; return r }
    private fun seconds(v: Double) = Math.round((v - floor(v)) * 86_400) % 86_400

    private val SIMPLE: Map<String, Given.() -> Any?> = buildMap {
        fun one(vararg names: String, f: Given.() -> Any?) = names.forEach { put(it, f) }
        one("ABS") { abs(n(0)) }
        one("SIGN") { sign(n(0)) }
        one("SQRT") { n(0).let { if (it < 0) fail("#NUM!") else sqrt(it) } }
        one("EXP") { exp(n(0)) }
        one("LN") { n(0).let { if (it <= 0) fail("#NUM!") else ln(it) } }
        one("LOG10") { n(0).let { if (it <= 0) fail("#NUM!") else log10(it) } }
        one("LOG") { val v = n(0); val base = n(1, 10.0); if (v <= 0 || base <= 0) fail("#NUM!") else if (base == 1.0) fail("#DIV/0!") else if (base == 10.0) log10(v) else ln(v) / ln(base) }
        one("POWER") { n(0).pow(n(1)) }
        one("MOD") { val a = n(0); val b = n(1); if (b == 0.0) fail("#DIV/0!") else a - b * floor(a / b) }
        one("QUOTIENT") { val b = n(1); if (b == 0.0) fail("#DIV/0!") else (n(0) / b).let { if (it < 0) ceil(it) else floor(it) } }
        one("INT") { floor(n(0)) }
        one("ROUND") { rounded(n(0), int(1, 0), java.math.RoundingMode.HALF_UP) }
        one("ROUNDUP") { rounded(n(0), int(1, 0), java.math.RoundingMode.UP) }
        one("ROUNDDOWN", "TRUNC") { rounded(n(0), int(1, 0), java.math.RoundingMode.DOWN) }
        one("CEILING", "CEILING.MATH", "CEILING.PRECISE", "ISO.CEILING") { multiple(n(0), abs(n(1, 1.0)), true) }
        one("FLOOR", "FLOOR.MATH", "FLOOR.PRECISE") { multiple(n(0), abs(n(1, 1.0)), false) }
        one("MROUND") { val s = n(1); if (s == 0.0) 0.0 else Math.floor(abs(n(0) / s) + 0.5) * abs(s) * sign(n(0)) }
        one("EVEN") { n(0).let { ceil(abs(it) / 2) * 2 * sign(it) } }
        one("ODD") { n(0).let { if (it == 0.0) 1.0 else (ceil((abs(it) - 1) / 2).coerceAtLeast(0.0) * 2 + 1) * sign(it) } }
        one("SIN") { Math.sin(n(0)) }; one("COS") { Math.cos(n(0)) }; one("TAN") { Math.tan(n(0)) }
        one("ASIN") { Math.asin(n(0)) }; one("ACOS") { Math.acos(n(0)) }; one("ATAN") { Math.atan(n(0)) }; one("ATAN2") { Math.atan2(n(1), n(0)) }
        one("SINH") { Math.sinh(n(0)) }; one("COSH") { Math.cosh(n(0)) }; one("TANH") { Math.tanh(n(0)) }
        one("DEGREES") { Math.toDegrees(n(0)) }; one("RADIANS") { Math.toRadians(n(0)) }
        one("PI") { Math.PI }
        one("RAND") { Math.random() }
        one("RANDBETWEEN") { val a = ceil(n(0)); a + floor(Math.random() * (floor(n(1)) - a + 1)) }
        one("FACT") { factorial(floor(n(0))) }
        one("COMBIN") { combine(floor(n(0)), floor(n(1))) }
        one("PERMUT") { combine(floor(n(0)), floor(n(1))) * factorial(floor(n(1))) }

        one("LEN") { t(0).length }
        one("LEFT") { t(0).take(int(1, 1).coerceAtLeast(0)) }
        one("RIGHT") { t(0).takeLast(int(1, 1).coerceAtLeast(0)) }
        one("MID") { val s = t(0); val from = int(1) - 1; if (from < 0 || int(2) < 0) fail("#VALUE!") else s.drop(from).take(int(2)) }
        one("UPPER") { t(0).uppercase(c.locale) }
        one("LOWER") { t(0).lowercase(c.locale) }
        one("PROPER") { val s = t(0).lowercase(c.locale); buildString { s.forEachIndexed { i, x -> append(if (i == 0 || !s[i - 1].isLetter()) x.toString().uppercase(c.locale) else x) } } }
        one("TRIM") { t(0).trim(' ').replace(Regex(" {2,}"), " ") }
        one("CLEAN") { t(0).filter { it >= ' ' } }
        one("REPT") { val s = t(0); val n = int(1); if (n < 0 || s.length.toLong() * n > 32_767) fail("#VALUE!") else s.repeat(n) }
        one("EXACT") { t(0) == t(1) }
        one("SUBSTITUTE") {
            val s = t(0); val old = t(1); val new = t(2)
            if (old.isEmpty()) s else if (!has(3)) s.replace(old, new) else { var at = -1; repeat(int(3).coerceIn(0, 40_000)) { if (at >= 0 || it == 0) at = s.indexOf(old, if (it == 0) 0 else at + old.length) }; if (at < 0) s else s.replaceRange(at, at + old.length, new) }
        }
        one("REPLACE") { val s = t(0); val from = (int(1) - 1).coerceIn(0, s.length); s.take(from) + t(3) + s.drop(from + int(2).coerceAtLeast(0)) }
        one("FIND") { val from = int(2, 1) - 1; val s = t(1); (if (from !in 0..s.length) -1 else s.indexOf(t(0), from)).let { if (it < 0) fail("#VALUE!") else it + 1 } }
        one("SEARCH") { val from = int(2, 1) - 1; val s = t(1); if (from !in 0..s.length) fail("#VALUE!") else (wild(t(0)).find(s, from)?.range?.first ?: fail("#VALUE!")) + 1 }
        one("TEXT") { val f = t(1); val v = one(0); c.formats.show(if (v is String) c.parse(v) ?: v else if (v == null) 0.0 else v, f.ifEmpty { return@one "" }).text }
        one("VALUE", "NUMBERVALUE") { val v = one(0); if (v is Double) v else c.parse(c.text(v)) ?: fail("#VALUE!") }
        one("DATEVALUE") { floor(c.parse(t(0)) ?: fail("#VALUE!")) }
        one("TIMEVALUE") { c.parse(t(0))?.let { it - floor(it) } ?: fail("#VALUE!") }
        one("CHAR", "UNICHAR") { val n = int(0); if (n !in 1..0x10FFFF) fail("#VALUE!") else if (n < 256) String(byteArrayOf(n.toByte()), charset("windows-1252")) else String(Character.toChars(n)) }
        one("CODE", "UNICODE") { t(0).ifEmpty { fail("#VALUE!") }.codePointAt(0) }
        one("FIXED") { val all = int(1, 2); val d = all.coerceIn(0, 30); c.formats.show(rounded(n(0), all, java.math.RoundingMode.HALF_UP), (if (b(2, false)) "0" else "#,##0") + if (d > 0) "." + "0".repeat(d) else "").text }
        one("DOLLAR") { val all = int(1, 2); val d = all.coerceIn(0, 30); val f = "\"$\"#,##0" + if (d > 0) "." + "0".repeat(d) else ""; c.formats.show(rounded(n(0), all, java.math.RoundingMode.HALF_UP), "$f;($f)").text }
        one("T") { one(0) as? String ?: "" }
        one("N") { when (val v = one(0)) { is Double -> v; true -> 1.0; else -> 0.0 } }

        one("NOT") { !c.truth(one(0)) }
        one("TRUE") { true }; one("FALSE") { false }
        one("NA") { fail("#N/A") }
        one("ISBLANK") { c.one(raw(0)) == null }
        one("ISNUMBER") { c.one(raw(0)) is Double }
        one("ISTEXT") { c.one(raw(0)) is String }
        one("ISNONTEXT") { c.one(raw(0)) !is String }
        one("ISLOGICAL") { c.one(raw(0)) is Boolean }
        one("ISEVEN") { floor(abs(n(0))) % 2 == 0.0 }
        one("ISODD") { floor(abs(n(0))) % 2 == 1.0 }

        one("DATE") { val y = int(0); try { c.serial(LocalDate.of(if (y < 1900) y + 1900 else y, 1, 1).plusMonths(int(1) - 1L).plusDays(int(2) - 1L)) } catch (_: DateTimeException) { fail("#NUM!") } }
        one("TIME") { ((n(0) * 3600 + n(1) * 60 + n(2)) / 86_400).let { if (it < 0) fail("#NUM!") else it - floor(it) } }
        // The first serial number of all is a day that never was.
        one("YEAR") { if (n(0) < 1 && !since1904) 1900 else date(0).year }
        one("MONTH") { if (n(0) < 1 && !since1904) 1 else if (floor(n(0)) == 60.0 && !since1904) 2 else date(0).monthValue }
        one("DAY") { if (n(0) < 1 && !since1904) 0 else if (floor(n(0)) == 60.0 && !since1904) 29 else date(0).dayOfMonth }
        one("HOUR") { seconds(n(0)) / 3600 }; one("MINUTE") { seconds(n(0)) / 60 % 60 }; one("SECOND") { seconds(n(0)) % 60 }
        one("TODAY") { c.serial(now.toLocalDate()) }
        one("NOW") { c.serial(now.toLocalDate()) + now.toLocalTime().toSecondOfDay() / 86_400.0 }
        one("WEEKDAY") {
            val d = Math.floorMod(floor(n(0)).toLong() + (if (since1904) 5 else 6), 7L).toInt()
            when (val kind = int(1, 1)) { 1 -> d + 1; 2 -> (d + 6) % 7 + 1; 3 -> (d + 6) % 7; in 11..17 -> (d + 6 - (kind - 11)).let { Math.floorMod(it, 7) } + 1; else -> fail("#NUM!") }
        }
        one("WEEKNUM") { if (int(1, 1).let { it !in 1..2 && it !in 11..17 && it != 21 }) fail("#NUM!"); val d = date(0); val first = when (val kind = int(1, 1)) { 2 -> DayOfWeek.MONDAY; in 11..17 -> DayOfWeek.of(kind - 10); 21 -> return@one d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR); else -> DayOfWeek.SUNDAY }; val new = d.withDayOfYear(1); (d.dayOfYear - 1 + Math.floorMod(new.dayOfWeek.value - first.value, 7)) / 7 + 1 }
        one("ISOWEEKNUM") { date(0).get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) }
        one("EDATE") { c.serial(date(0).plusMonths(int(1).toLong())) }
        one("EOMONTH") { date(0).plusMonths(int(1).toLong()).let { c.serial(it.withDayOfMonth(it.lengthOfMonth())) } }
        one("DAYS") { floor(n(0)) - floor(n(1)) }
        one("DAYS360") { days360(date(0), date(1), b(2, false)) }
        one("DATEDIF") {
            val a = date(0); val b = date(1)
            if (a > b) fail("#NUM!")
            when (t(2).uppercase()) {
                "Y" -> ChronoUnit.YEARS.between(a, b); "M" -> ChronoUnit.MONTHS.between(a, b); "D" -> ChronoUnit.DAYS.between(a, b)
                "YM" -> ChronoUnit.MONTHS.between(a, b) % 12; "MD" -> ChronoUnit.DAYS.between(a.plusMonths(ChronoUnit.MONTHS.between(a, b)), b)
                "YD" -> ChronoUnit.DAYS.between(a.plusYears(ChronoUnit.YEARS.between(a, b)), b); else -> fail("#NUM!")
            }
        }
        one("YEARFRAC") {
            val x = date(0); val y = date(1); val a = minOf(x, y); val b = maxOf(x, y); val days = ChronoUnit.DAYS.between(a, b).toDouble()
            when (int(2, 0)) {
                0 -> days360(a, b, false) / 360.0; 2 -> days / 360; 3 -> days / 365; 4 -> days360(a, b, true) / 360.0
                1 -> days / if (a.plusYears(1) >= b) (if (a.year == b.year && a.isLeapYear || a.year != b.year && (a.isLeapYear && a <= LocalDate.of(a.year, 2, 29) || b.isLeapYear && b >= LocalDate.of(b.year, 2, 29))) 366.0 else 365.0) else (a.year..b.year).map { if (LocalDate.of(it, 1, 1).isLeapYear) 366 else 365 }.average()
                else -> fail("#NUM!")
            }
        }

        one("PMT") { payment(n(0), n(1), n(2), n(3, 0.0), n(4, 0.0)) }
        one("FV") { future(n(0), n(1), n(2), n(3, 0.0), n(4, 0.0)) }
        one("PV") { val r = n(0); val k = n(1); val p = n(2); val f = n(3, 0.0); if (r == 0.0) -f - p * k else (-f - p * (1 + r * n(4, 0.0)) * ((1 + r).pow(k) - 1) / r) / (1 + r).pow(k) }
        one("NPER") { val r = n(0); val p = n(1); val v = n(2); val f = n(3, 0.0); if (r == 0.0) -(v + f) / p else (p * (1 + r * n(4, 0.0)) / r).let { z -> ln((z - f) / (v + z)) / ln(1 + r) } }
        one("IPMT") { interest(this) }
        one("PPMT") { payment(n(0), n(2), n(3), n(4, 0.0), n(5, 0.0)) - interest(this) }
        one("SLN") { (n(0) - n(1)) / n(2) }
        one("RATE") {
            val k = n(0); val p = n(1); val v = n(2); val f = n(3, 0.0); val t = n(4, 0.0)
            root(n(5, 0.1)) { r -> if (abs(r) < 1e-12) v + p * k + f else v * (1 + r).pow(k) + p * (1 + r * t) * ((1 + r).pow(k) - 1) / r + f }
        }
        one("ADDRESS") {
            val kind = int(2, 1); val r = int(0); val k = int(1)
            if (r !in 1..Names.MOST_ROWS || k !in 1..Names.MOST_COLUMNS || kind !in 1..8) fail("#VALUE!")
            val row = kind % 4 in 1..2; val column = kind % 4 % 2 == 1
            val on = if (has(4)) t(4).let { s -> if (s.isEmpty() || s.all { it.isLetterOrDigit() || it == '_' || it == '.' } && !s[0].isDigit()) s else "'" + s.replace("'", "''") + "'" } + "!" else ""
            on + if (b(3, true)) (if (column) "$" else "") + Names.column(k - 1) + (if (row) "$" else "") + r else (if (row) "R$r" else "R[$r]") + if (column) "C$k" else "C[$k]"
        }
        one("HYPERLINK") { if (has(1)) one(1) else one(0) }
    }

    /** Days in a year whose months all have thirty. */
    private fun days360(a: LocalDate, b: LocalDate, european: Boolean): Int {
        fun last(d: LocalDate) = d.monthValue == 2 && d.dayOfMonth == d.lengthOfMonth()
        val x = if (a.dayOfMonth == 31 || !european && last(a)) 30 else a.dayOfMonth
        val y = if (b.dayOfMonth == 31 && (european || x == 30) || !european && last(a) && last(b)) 30 else b.dayOfMonth
        return (b.year - a.year) * 360 + (b.monthValue - a.monthValue) * 30 + y - x
    }

    private fun payment(r: Double, k: Double, v: Double, f: Double, t: Double) = if (r == 0.0) -(v + f) / k else (1 + r).pow(k).let { -r * (v * it + f) / ((1 + r * t) * (it - 1)) }
    private fun future(r: Double, k: Double, p: Double, v: Double, t: Double) = if (r == 0.0) -(v + p * k) else (1 + r).pow(k).let { -(v * it + p * (1 + r * t) * (it - 1) / r) }
    private fun interest(g: Given): Double = g.run {
        val r = n(0); val at = n(1); val t = n(5, 0.0)
        val p = payment(r, n(2), n(3), n(4, 0.0), t)
        if (at == 1.0 && t != 0.0) 0.0 else (future(r, at - 1, p, n(3), t) * r).let { if (t != 0.0) it / (1 + r) else it }
    }

    /** Where [f] comes to nothing, near [start]. */
    private fun root(start: Double, f: (Double) -> Double): Double {
        var x = start
        repeat(100) {
            val y = f(x)
            val h = maxOf(abs(x), 1e-3) * 1e-6
            val slope = (f(x + h) - y) / h
            if (slope == 0.0 || !slope.isFinite()) fail("#NUM!")
            val next = (x - y / slope).coerceAtLeast(-0.999999)
            if (abs(next - x) < 1e-11) return next
            x = next
        }
        fail("#NUM!")
    }

    // ---- For many values ----------------------------------------------------------------------

    private fun DoubleArray.orNone(name: String = "#DIV/0!") = if (isEmpty()) fail(name) else this
    private fun spread(v: DoubleArray, all: Boolean): Double {
        if (v.size < if (all) 1 else 2) fail("#DIV/0!")
        val m = v.average()
        return v.sumOf { (it - m) * (it - m) } / (if (all) v.size else v.size - 1)
    }
    private fun part(sorted: DoubleArray, q: Double, inner: Boolean): Double {
        if (sorted.isEmpty() || q < 0 || q > 1) fail("#NUM!")
        val p = if (inner) q * (sorted.size - 1) else q * (sorted.size + 1) - 1
        if (p < 0 || p > sorted.size - 1) fail("#NUM!")
        val i = floor(p).toInt()
        return sorted[i] + (p - i) * (sorted[minOf(i + 1, sorted.lastIndex)] - sorted[i])
    }
    private fun Given.sorted(i: Int) = numbers(i, i + 1).also { it.sort() }

    /** Pairs of two tables in which both have a number. */
    private fun Given.pairs(a: Int, b: Int): List<Pair<Double, Double>> {
        val x = ArrayList<Any?>(); val y = ArrayList<Any?>()
        table(a).let { t -> for (r in 0 until used(t)) for (k in 0 until t.columns) x += t.at(r, k) }
        table(b).let { t -> for (r in 0 until used(t)) for (k in 0 until t.columns) y += t.at(r, k) }
        return x.zip(y).mapNotNull { (p, q) -> if (p is Double && q is Double) p to q else null }
    }
    private fun used(t: Table) = if (t is Table.Cells) t.usedRows else t.rows
    private fun slope(p: List<Pair<Double, Double>>): Pair<Double, Double> {
        if (p.isEmpty()) fail("#N/A")
        val mx = p.map { it.first }.average(); val my = p.map { it.second }.average()
        val down = p.sumOf { (it.first - mx) * (it.first - mx) }
        if (down == 0.0) fail("#DIV/0!")
        val k = p.sumOf { (it.first - mx) * (it.second - my) } / down
        return k to my - k * mx
    }
    private fun likeness(p: List<Pair<Double, Double>>): Double {
        if (p.isEmpty()) fail("#DIV/0!")
        val mx = p.map { it.first }.average(); val my = p.map { it.second }.average()
        val down = sqrt(p.sumOf { (it.first - mx) * (it.first - mx) } * p.sumOf { (it.second - my) * (it.second - my) })
        return if (down == 0.0) fail("#DIV/0!") else p.sumOf { (it.first - mx) * (it.second - my) } / down
    }

    /** What SUBTOTAL and AGGREGATE can do, by its number. */
    private fun total(kind: Int, v: DoubleArray, all: Int): Any? = when (kind) {
        1 -> v.orNone().average(); 2 -> v.size; 3 -> all; 4 -> v.maxOrNull() ?: 0.0; 5 -> v.minOrNull() ?: 0.0; 6 -> v.fold(1.0) { a, b -> a * b }
        7 -> sqrt(spread(v, false)); 8 -> sqrt(spread(v, true)); 9 -> v.sum(); 10 -> spread(v, false); 11 -> spread(v, true); 12 -> v.sorted().toDoubleArray().let { part(it, 0.5, true) }
        else -> fail("#VALUE!")
    }

    private fun Given.total(kind: Int, from: Int, noHidden: Boolean, noFailures: Boolean): Any? {
        val out = Many()
        var all = 0
        for (i in from until size) {
            val t = raw(i)
            if (t !is Table.Cells) { each(t) { if (it is Double) { out += it; all++ } }; continue }
            cells(t) { r, k, v ->
                val row = t.sheet.row(t.area.top + r)
                // Other totals in between are left out, and so are hidden rows if that is asked for.
                val f = row?.at(t.area.left + k)?.formula
                if (noHidden && row?.hidden == true || f != null && (f.startsWith("SUBTOTAL(", true) || f.startsWith("AGGREGATE(", true))) return@cells
                if (v is Failure && !noFailures) throw Stop(v)
                if (v != null && v !is Failure) all++
                if (v is Double) out += v
            }
        }
        return total(kind, out.all(), all)
    }

    // ---- Conditions ---------------------------------------------------------------------------

    /** A test like ">5" or "a*". */
    fun test(of: Any?): (Any?) -> Boolean {
        // A test that is an empty cell looks for nothing as a number.
        val s = when (of) { is String -> of; null -> "=0"; is Double -> "=" + of; is Boolean -> if (of) "=TRUE" else "=FALSE"; else -> return { v -> v == of } }
        val sign = listOf("<>", "<=", ">=", "<", ">", "=").firstOrNull { s.startsWith(it) }
        val rest = s.drop(sign?.length ?: 0)
        val number = c.parse(rest)
        val truth = when (rest.uppercase()) { "TRUE" -> true; "FALSE" -> false; else -> null }
        if (sign == null || sign == "=" || sign == "<>") {
            val same: (Any?) -> Boolean = if (rest.isEmpty()) ({ v -> v == null || sign == null && v == "" }) else if (number != null) ({ v -> v is Double && Compute.compare(v, number) == 0 || sign != "<>" && v is String && c.parse(v) == number }) else if (truth != null) ({ v -> v == truth }) else wild(rest, true).let { w -> { v -> v is String && w.matches(v) } }
            return if (sign == "<>") ({ v -> !same(v) }) else same
        }
        val limit: Any = number ?: truth ?: rest
        return { v -> v != null && v.javaClass == limit.javaClass && Compute.compare(v, limit).let { when (sign) { "<" -> it < 0; ">" -> it > 0; "<=" -> it <= 0; else -> it >= 0 } } }
    }

    private fun wild(s: String, whole: Boolean = false): Regex {
        val out = StringBuilder(if (whole) "(?s)" else "")
        var i = 0
        while (i < s.length) {
            val x = s[i]
            if (x == '~' && i + 1 < s.length) out.append(Regex.escape(s[++i].toString())) else if (x == '*') { if (!out.endsWith(".*")) out.append(".*") } else if (x == '?') out.append('.') else out.append(Regex.escape(x.toString()))
            i++
        }
        return Regex(out.toString(), RegexOption.IGNORE_CASE)
    }

    /** Visits the places that fulfil all conditions, which are pairs of a table and a test from [from] on. */
    private fun Given.matching(from: Int, value: Table?, what: (Any?) -> Unit) {
        val tables = (from until size step 2).map { table(it) }
        val tests = (from + 1 until size step 2).map { test(c.single(raw(it), here)) }
        if (tables.size != tests.size || tables.isEmpty()) fail("#VALUE!")
        val first = tables[0]
        val same = tables + listOfNotNull(value)
        val rows = minOf(first.rows, same.maxOf { used(it) })
        val columns = minOf(first.columns, same.maxOf { if (it is Table.Cells) it.usedColumns else it.columns })
        c.spend(rows * columns.coerceAtMost(1000))
        for (r in 0 until rows) for (k in 0 until columns) {
            if (tables.indices.all { i -> val t = tables[i]; if (r >= t.rows || k >= t.columns) fail("#VALUE!"); tests[i](t.at(r, k)) }) what(if (value == null) null else if (value is Table.Cells) c.cell(value.sheet, value.area.top + r, value.area.left + k) else if (r < value.rows && k < value.columns) value.at(r, k) else null)
        }
        // Cells below the last one that has something are all empty.
        if (value == null && tests[0](null) && tables.size == 1) { val rest = first.rows.toLong() * first.columns - rows.toLong() * columns; empties = rest }
    }
    private var empties = 0L

    private fun Given.found(from: Int, value: Table?): DoubleArray { val out = Many(); matching(from, value) { v -> if (v is Double) out += v else c.stop(v) }; return out.all() }

    // ---- Looking up ---------------------------------------------------------------------------

    /** The place of [wanted] among [n] values, or -1. [how]: 0 the same, 1 the last one not above it, -1 the last one not below it. */
    private fun find(wanted: Any?, n: Int, how: Int, at: (Int) -> Any?): Int {
        if (how == 0) {
            val w = (wanted as? String)?.takeIf { s -> s.any { it in "*?~" } }?.let { wild(it, true) }
            for (i in 0 until n) { val v = at(i); if (v != null && if (w != null) v is String && w.matches(v) else v.javaClass == wanted?.javaClass && Compute.compare(v, wanted) == 0) return i }
            return -1
        }
        if (how < 0) {
            var last = -1
            for (i in 0 until n) { val v = at(i); if (v == null || v.javaClass != wanted?.javaClass) continue; if (Compute.compare(v, wanted) >= 0) last = i else break }
            return last
        }
        // Halved again and again, as every table does it: in one that is not in order the result depends on that.
        var low = 0
        var high = n - 1
        var last = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            var i = middle
            while (i <= high && at(i).let { it == null || it.javaClass != wanted?.javaClass }) i++
            if (i > high) { high = middle - 1; continue }
            val o = Compute.compare(at(i), wanted)
            if (o == 0) { while (i < high && at(i + 1).let { it?.javaClass == wanted?.javaClass && Compute.compare(it, wanted) == 0 }) i++; return i }
            if (o < 0) { last = i; low = i + 1 } else high = middle - 1
        }
        return last
    }

    private fun Given.lookUp(down: Boolean): Any? {
        val wanted = one(0) ?: 0.0
        val t = table(1)
        val k = int(2) - 1
        if (k < 0) fail("#VALUE!")
        if (k >= if (down) t.columns else t.rows) fail("#REF!")
        val n = if (down) used(t) else t.columns
        c.spend(n)
        val i = find(wanted, n, if (b(3, true)) 1 else 0) { if (down) t.at(it, 0) else t.at(0, it) }
        return if (i < 0) fail("#N/A") else if (down) t.at(i, k) else t.at(k, i)
    }

    private fun line(t: Table, i: Int) = if (t.columns == 1) t.at(i, 0) else t.at(0, i)
    private fun length(t: Table) = if (t.columns == 1) used(t) else if (t is Table.Cells) t.usedColumns else t.columns

    private val WHOLE: Map<String, Given.() -> Any?> = buildMap {
        fun one(vararg names: String, f: Given.() -> Any?) = names.forEach { put(it, f) }
        one("IF") {
            val v = raw(0)
            if (v is Table && (v.rows > 1 || v.columns > 1)) c.both(c.both(c.each(v) { c.truth(it) }, if (size > 1) raw(1) else true) { x, y -> if (x is Failure) x else if (x == true) arrayOf(y) else null }, if (size > 2) raw(2) else false) { x, y -> if (x is Array<*>) x[0] else x ?: y }
            else if (c.truth(one(0))) { if (size > 1) raw(1).let { if (it === Formula.Missing) 0.0 else it } else true } else if (size > 2) raw(2).let { if (it === Formula.Missing) 0.0 else it } else false
        }
        one("IFS") { for (i in 0 until size - 1 step 2) if (c.truth(one(i))) return@one raw(i + 1); fail("#N/A") }
        one("SWITCH") { val v = one(0); var i = 1; while (i + 1 < size) { if (Compute.compare(v, one(i)) == 0) return@one raw(i + 1); i += 2 }; if (i < size) raw(i) else fail("#N/A") }
        one("IFERROR", "IFNA") {
            val no = this
            val v = try { raw(0) } catch (e: Stop) { e.failure }
            c.each(v) { it }.let { x -> if (x is Table) c.each(x) { if (it is Failure) c.one(no.raw(1)) else it } else if (x is Failure) raw(1).let { if (it === Formula.Missing) 0.0 else it } else x }
        }
        for ((name, f) in mapOf<String, (Any?) -> Boolean>("ISERROR" to { it is Failure }, "ISERR" to { it is Failure && it.text != "#N/A" }, "ISNA" to { it is Failure && it.text == "#N/A" })) one(name) { c.each(try { raw(0) } catch (e: Stop) { e.failure }) { f(it) } }
        one("ERROR.TYPE") { val v = try { c.single(raw(0), here) } catch (e: Stop) { e.failure }; if (v is Failure) listOf("#NULL!", "#DIV/0!", "#VALUE!", "#REF!", "#NAME?", "#NUM!", "#N/A").indexOf(v.text) + 1 else fail("#N/A") }
        fun truths(g: Given): List<Boolean> { val out = ArrayList<Boolean>(); for (i in 0 until g.size) { val v = g.raw(i); each(v) { x -> c.stop(x); if (x is Boolean) out += x else if (x is Double) out += x != 0.0 else if (v !is Table && x != null) out += c.truth(x) } }; return out.ifEmpty { fail("#VALUE!") } }
        one("AND") { truths(this).all { it } }; one("OR") { truths(this).any { it } }; one("XOR") { truths(this).count { it } % 2 == 1 }

        one("SUM") { numbers().sum() }
        one("AVERAGE") { numbers().orNone().average() }
        one("MIN") { numbers().minOrNull() ?: 0.0 }; one("MAX") { numbers().maxOrNull() ?: 0.0 }
        one("COUNT") { var n = 0; for (i in 0 until size) { val v = try { raw(i) } catch (_: Stop) { null }; each(v) { x -> if (x is Double || v !is Table && x != null && x !is Failure && (x is Boolean || c.parse(x.toString()) != null)) n++ } }; n }
        one("COUNTA") { var n = 0; for (i in 0 until size) each(try { raw(i) } catch (e: Stop) { e.failure }) { if (it != null) n++ }; n }
        one("COUNTBLANK") { val t = table(0); var n = 0L; each(t) { if (it != null && it != "") n++ }; t.rows.toLong() * t.columns - n }
        one("PRODUCT") { numbers().let { v -> if (v.isEmpty()) 0.0 else v.fold(1.0) { a, b -> a * b } } }
        one("SUMSQ") { numbers().sumOf { it * it } }
        one("AVERAGEA") { numbersA().orNone().average() }; one("MINA") { numbersA().minOrNull() ?: 0.0 }; one("MAXA") { numbersA().maxOrNull() ?: 0.0 }
        one("MEDIAN") { part(numbers().also { it.sort() }, 0.5, true) }
        one("MODE", "MODE.SNGL") { val v = numbers(); val n = v.toList().groupingBy { it }.eachCount(); val most = n.values.maxOrNull() ?: 0; if (most < 2) fail("#N/A") else v.first { n[it] == most } }
        one("STDEV", "STDEV.S") { sqrt(spread(numbers(), false)) }; one("STDEVP", "STDEV.P") { sqrt(spread(numbers(), true)) }
        one("VAR", "VAR.S") { spread(numbers(), false) }; one("VARP", "VAR.P") { spread(numbers(), true) }
        one("DEVSQ") { numbers().orNone("#NUM!").let { spread(it, true) * it.size } }; one("AVEDEV") { numbers().orNone("#NUM!").let { v -> val m = v.average(); v.sumOf { abs(it - m) } / v.size } }
        one("GEOMEAN") { exp(numbers().orNone("#NUM!").onEach { if (it <= 0) fail("#NUM!") }.sumOf { ln(it) } / numbers().size) }
        one("HARMEAN") { numbers().orNone("#NUM!").let { v -> v.size / v.sumOf { if (it <= 0) fail("#NUM!") else 1 / it } } }
        one("GCD") { numbers().fold(0L) { a, b -> var x = a; var y = abs(b.toLong()); while (y != 0L) { val z = x % y; x = y; y = z }; x } }
        one("LCM") { numbers().fold(1.0) { a, b -> var x = a.toLong(); var y = abs(b.toLong()); if (y == 0L) return@one 0; while (y != 0L) { val z = x % y; x = y; y = z }; a / x * abs(floor(b)) } }
        one("LARGE") { val v = sorted(0); val k = int(1); if (k !in 1..v.size) fail("#NUM!") else v[v.size - k] }
        one("SMALL") { val v = sorted(0); val k = int(1); if (k !in 1..v.size) fail("#NUM!") else v[k - 1] }
        one("PERCENTILE", "PERCENTILE.INC") { part(sorted(0), n(1), true) }; one("PERCENTILE.EXC") { part(sorted(0), n(1), false) }
        one("QUARTILE", "QUARTILE.INC") { part(sorted(0), int(1) / 4.0, true) }; one("QUARTILE.EXC") { part(sorted(0), int(1) / 4.0, false) }
        one("PERCENTRANK", "PERCENTRANK.INC") { val v = sorted(0); val x = n(1); if (v.isEmpty() || x < v[0] || x > v.last()) fail("#N/A"); val i = v.indexOfLast { it <= x }; val at = v.indexOfFirst { it == v[i] } + if (v[i] == x) 0.0 else (x - v[i]) / (v[i + 1] - v[i]); val digits = 10.0.pow(int(2, 3).coerceIn(1, 15)); floor(at / (v.size - 1).coerceAtLeast(1) * digits + 1e-9) / digits }
        one("RANK", "RANK.EQ", "RANK.AVG") { val x = n(0); val v = numbers(1, 2); if (v.none { it == x }) fail("#N/A"); v.count { if (n(2, 0.0) == 0.0) it > x else it < x } + 1 }
        one("CORREL", "PEARSON") { likeness(pairs(0, 1)) }; one("RSQ") { likeness(pairs(0, 1)).let { it * it } }
        one("SLOPE") { slope(pairs(1, 0)).first }; one("INTERCEPT") { slope(pairs(1, 0)).second }
        one("FORECAST", "FORECAST.LINEAR") { slope(pairs(2, 1)).let { it.first * n(0) + it.second } }
        one("SUBTOTAL") { val k = int(0); total(k % 100, 1, k > 100, false) }
        one("AGGREGATE") { val k = int(1); total(int(0), 2, k in setOf(1, 3, 5, 7), k in setOf(2, 3, 6, 7)) }
        one("SUMPRODUCT") {
            val all = List(size) { table(it) }
            val rows = all.maxOf { used(it) }; val columns = all[0].columns
            if (all.any { it.rows != all[0].rows || it.columns != columns }) fail("#VALUE!")
            c.spend(rows * columns.coerceAtMost(1000))
            var sum = 0.0
            for (r in 0 until rows) for (k in 0 until if (all[0] is Table.Cells) minOf(columns, 16_384) else columns) sum += all.fold(1.0) { a, t -> val v = t.at(r, k); c.stop(v); a * (v as? Double ?: 0.0) }
            sum
        }
        one("SUMIF") { val t = table(0); val sum = if (has(2)) table(2) else t; val g = Given(all.take(2), here); g.found(0, sum).sum() }
        one("AVERAGEIF") { val t = table(0); val sum = if (has(2)) table(2) else t; Given(all.take(2), here).found(0, sum).orNone().average() }
        one("COUNTIF", "COUNTIFS") { var n = 0L; empties = 0; matching(0, null) { n++ }; n + empties }
        one("SUMIFS") { found(1, table(0)).sum() }; one("AVERAGEIFS") { found(1, table(0)).orNone().average() }
        one("MAXIFS") { found(1, table(0)).maxOrNull() ?: 0.0 }; one("MINIFS") { found(1, table(0)).minOrNull() ?: 0.0 }
        one("NPV") { val r = n(0); numbers(1).foldIndexed(0.0) { i, a, v -> a + v / (1 + r).pow(i + 1) } }
        one("IRR") { val v = numbers(0, 1); root(n(1, 0.1)) { r -> v.foldIndexed(0.0) { i, a, x -> a + x / (1 + r).pow(i) } } }

        one("CONCATENATE", "CONCAT") { buildString { for (i in 0 until size) { val v = raw(i); each(v) { append(c.text(it)); if (length > 32_767) fail("#VALUE!") } } } }
        one("TEXTJOIN") { val skip = b(1, true); val out = ArrayList<String>(); for (i in 2 until size) each(raw(i)) { val s = c.text(it); if (!skip || s.isNotEmpty()) out += s }; out.joinToString(t(0)).let { if (it.length > 32_767) fail("#VALUE!") else it } }

        one("VLOOKUP") { lookUp(true) }; one("HLOOKUP") { lookUp(false) }
        one("LOOKUP") {
            val w = one(0) ?: 0.0; val t = table(1)
            if (size > 2) { val i = find(w, length(t), 1) { line(t, it) }; if (i < 0) fail("#N/A") else line(table(2), i) }
            else if (t.columns > t.rows) { val i = find(w, t.columns, 1) { t.at(0, it) }; if (i < 0) fail("#N/A") else t.at(t.rows - 1, i) } else { val i = find(w, used(t), 1) { t.at(it, 0) }; if (i < 0) fail("#N/A") else t.at(i, t.columns - 1) }
        }
        one("MATCH") { val t = table(1); val i = find(one(0) ?: 0.0, length(t), int(2, 1).coerceIn(-1, 1)) { line(t, it) }; if (i < 0) fail("#N/A") else i + 1 }
        fun nearest(g: Given, how: Int): Int {
            val w = g.one(0) ?: 0.0; val t = g.table(1); val n = length(t)
            val same = find(w, n, 0) { line(t, it) }
            if (same >= 0 || how == 0 || how == 2) return same
            return (0 until n).filter { val v = line(t, it); v != null && v.javaClass == w.javaClass && Compute.compare(v, w).let { o -> if (how < 0) o < 0 else o > 0 } }.let { l -> val order = Comparator<Int> { a, b -> Compute.compare(line(t, a), line(t, b)) }; if (how < 0) l.maxWithOrNull(order) else l.minWithOrNull(order) } ?: -1
        }
        one("XMATCH") { nearest(this, int(2, 0)).let { if (it < 0) fail("#N/A") else it + 1 } }
        one("XLOOKUP") { val i = nearest(this, int(4, 0)); val t = table(2); if (i < 0) { if (has(3)) raw(3) else fail("#N/A") } else if (t.columns == 1 || table(1).columns == 1) (if (t.columns == 1) t.at(i, 0) else Table.Made(1, t.columns) { _, k -> t.at(i, k) }) else if (t.rows == 1) t.at(0, i) else Table.Made(t.rows, 1) { r, _ -> t.at(r, i) } }
        one("INDEX") {
            val t = raw(0).let { if (it is Several) it.all.getOrNull(int(3, 1) - 1) else it } as? Table ?: table(0)
            var r = int(1, 0); var k = int(2, 0)
            if (size == 2 && t.rows == 1) { k = r; r = 1 } else if (size == 2 && t.columns > 1 && t is Table.Cells) fail("#REF!")
            if (r < 0 || k < 0) fail("#VALUE!")
            if (r > t.rows || k > t.columns) fail("#REF!")
            if (t is Table.Cells) c.cells(t.sheet, Area(if (r == 0) t.area.top else t.area.top + r - 1, if (k == 0) t.area.left else t.area.left + k - 1, if (r == 0) t.area.bottom else t.area.top + r - 1, if (k == 0) t.area.right else t.area.left + k - 1))
            else if (r > 0 && k > 0 || t.rows == 1 && t.columns == 1) t.at((r - 1).coerceAtLeast(0), (k - 1).coerceAtLeast(0)) else Table.Made(if (r == 0) t.rows else 1, if (k == 0) t.columns else 1) { y, x -> t.at(if (r == 0) y else r - 1, if (k == 0) x else k - 1) }
        }
        one("CHOOSE") { val i = int(0); if (i !in 1 until size) fail("#VALUE!") else raw(i) }
        one("OFFSET") {
            val t = raw(0) as? Table.Cells ?: fail("#VALUE!")
            val top = t.area.top + int(1); val left = t.area.left + int(2); val rows = int(3, t.rows); val columns = int(4, t.columns)
            if (rows == 0 || columns == 0) fail("#REF!")
            val a = Area(if (rows < 0) top + rows + 1 else top, if (columns < 0) left + columns + 1 else left, if (rows < 0) top else top + rows - 1, if (columns < 0) left else left + columns - 1)
            if (a.top < 0 || a.left < 0 || a.bottom >= Names.MOST_ROWS || a.right >= Names.MOST_COLUMNS) fail("#REF!") else c.cells(t.sheet, a)
        }
        one("INDIRECT") { val f = try { Formula.of(t(0)) } catch (_: IllegalArgumentException) { fail("#REF!") }; if (f is Formula.Place || f is Formula.Name) c.of(f, Here(here.row, here.column, 0, 0, here.sheet)) else fail("#REF!") }
        one("ROW") { if (size == 0) here.row + 1 else (raw(0) as? Table.Cells ?: fail("#VALUE!")).let { t -> if (t.rows == 1) t.area.top + 1 else Table.Made(minOf(t.rows, 100_000), 1) { r, _ -> t.area.top + r + 1.0 } } }
        one("COLUMN") { if (size == 0) here.column + 1 else (raw(0) as? Table.Cells ?: fail("#VALUE!")).let { t -> if (t.columns == 1) t.area.left + 1 else Table.Made(1, t.columns) { _, k -> t.area.left + k + 1.0 } } }
        one("ROWS") { table(0).rows }; one("COLUMNS") { table(0).columns }
        one("TRANSPOSE") { val t = table(0); if (t.rows.toLong() * t.columns > 500_000) fail("#NUM!") else Table.Made(t.columns, t.rows) { r, k -> t.at(k, r) } }
        one("ISREF") { raw(0) is Table.Cells }
        one("ISFORMULA") { (raw(0) as? Table.Cells)?.let { it.sheet.cell(it.area.top, it.area.left)?.formula != null } ?: fail("#VALUE!") }
        one("NETWORKDAYS") { val a = date(0); val b = date(1); val free = free(this, 2); val step = if (a <= b) 1L else -1L; var d = a; var n = 0; if (abs(ChronoUnit.DAYS.between(a, b)) > 200_000) fail("#NUM!"); while (true) { if (d.dayOfWeek < DayOfWeek.SATURDAY && d !in free) n++; if (d == b) break; d = d.plusDays(step) }; n * step }
        one("WORKDAY") { var d = date(0); var left = int(1); val free = free(this, 2); if (abs(left) > 200_000) fail("#NUM!"); val step = if (left < 0) -1L else 1L; while (left != 0) { d = d.plusDays(step); if (d.dayOfWeek < DayOfWeek.SATURDAY && d !in free) left -= step.toInt() }; c.serial(d) }
    }

    private fun free(g: Given, i: Int): Set<LocalDate> = if (g.has(i)) g.numbers(i, i + 1).map { c.date(it) }.toSet() else emptySet()
}
