package az.odlaryurdu.fdp.table

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.floor
import kotlin.math.sqrt

/** Finds out which cells of [sheet] fulfil the conditions of its author, and how they look then. */
internal class Conditions(private val sheet: Sheet, private val compute: Compute, private val now: LocalDateTime = LocalDateTime.now()) {
    /** All rules together: the first one that says something about a side of the look wins. */
    fun dresses(rules: List<Rule>): List<Dress> {
        val made = rules.take(MOST).sortedBy { it.rank }.mapNotNull { r -> if (r.areas.isEmpty()) null else runCatching { effect(r) }.getOrNull()?.let { r to it } }
        return if (made.isEmpty()) emptyList() else listOf(Together(made))
    }

    /** What a rule makes of a look, or null when the cell does not fulfil it. */
    private fun interface Effect {
        fun on(look: Look, cell: Cell?, row: Int, column: Int): Look?
    }

    private inner class Together(private val rules: List<Pair<Rule, Effect>>) : Dress {
        override val areas = rules.flatMap { it.first.areas }.distinct()
        override fun on(look: Look, cell: Cell?, row: Int, column: Int): Look {
            val met = ArrayList<(Look) -> Look>()
            for ((rule, effect) in rules) {
                if (rule.areas.none { it.has(row, column) }) continue
                val l = effect.on(look, cell, row, column) ?: continue
                met += if (rule.change != null) rule.change::on else { was -> was.copy(fill = if (rule.type == "colorScale") l.fill else was.fill, bar = maxOf(l.bar, was.bar), barFrom = if (l.bar > 0) l.barFrom else was.barFrom, barColour = if (l.bar > 0) l.barColour else was.barColour, barFades = l.barFades || was.barFades, mark = l.mark ?: was.mark, barAlone = l.barAlone || was.barAlone) }
                if (rule.stops) break
            }
            // The first one has the last word.
            return met.asReversed().fold(look) { l, change -> change(l) }
        }
    }

    private fun value(cell: Cell?): Any? = cell?.number ?: cell?.value?.let { if (it is CharSequence) it.toString() else it }

    private fun here(rule: Rule, row: Int, column: Int) = rule.areas[0].let { Compute.Here(row, column, row - it.top, column - it.left, sheet.name, true) }

    /** A formula for each cell, whose answers are kept because cells are drawn again and again. */
    private inner class Each(private val rule: Rule, private val formula: String) {
        private val known = HashMap<Long, Any?>()

        // The first one is computed at once: it brings other sheets that are needed, for which there is no time while drawing.
        init { rule.areas[0].let { at(it.top, it.left) } }

        @Synchronized
        fun at(row: Int, column: Int): Any? = known.getOrPut(Sheet.key(row, column)) {
            compute.left = MOST_WORK
            synchronized(compute) { try { compute.value(formula, here(rule, row, column)) } catch (_: Compute.Unable) { null } }
        }
    }

    private fun change(met: (Any?, Int, Int) -> Boolean) = Effect { look, cell, row, column -> if (met(value(cell), row, column)) look else null }

    private fun effect(r: Rule): Effect? {
        if (r.change == null && r.type !in GRADED) return null
        return when (r.type) {
            "cellIs" -> {
                val limits = r.formulas.map { Each(r, it) }
                if (limits.isEmpty()) return null
                change { v, row, column -> compare(r.how, v, limits[0].at(row, column)) { limits.getOrNull(1)?.at(row, column) } }
            }
            "expression" -> Each(r, r.formulas.firstOrNull() ?: return null).let { f -> change { _, row, column -> f.at(row, column).let { it == true || it is Double && it != 0.0 } } }
            "containsText", "notContainsText", "beginsWith", "endsWith" -> {
                val text = r.text ?: return effectOf(r)
                change { v, _, _ ->
                    val s = if (v is Double) compute.text(v) else v as? String ?: ""
                    when (r.type) { "containsText" -> s.contains(text, true); "notContainsText" -> !s.contains(text, true); "beginsWith" -> s.startsWith(text, true); else -> s.endsWith(text, true) }
                }
            }
            "containsBlanks", "notContainsBlanks" -> change { v, _, _ -> (v == null || v is String && v.isBlank()) == (r.type == "containsBlanks") }
            "containsErrors", "notContainsErrors" -> change { v, _, _ -> (v is Failure) == (r.type == "containsErrors") }
            "duplicateValues", "uniqueValues" -> {
                val counts = values(r.areas).map(::same).groupingBy { it }.eachCount()
                change { v, _, _ -> v != null && (counts[same(v)] ?: 0).let { if (r.type == "uniqueValues") it == 1 else it > 1 } }
            }
            "timePeriod" -> { val (from, until) = period(r.how ?: return null) ?: return null; change { v, _, _ -> v is Double && v >= from && v < until } }
            "top10" -> {
                val all = numbers(r.areas)
                if (all.isEmpty()) return null
                val n = (if (r.percent) floor(all.size * r.count / 100.0).toInt() else r.count).coerceIn(1, all.size)
                val limit = if (r.lowest) all[n - 1] else all[all.size - n]
                change { v, _, _ -> v is Double && if (r.lowest) v <= limit else v >= limit }
            }
            "aboveAverage" -> {
                val all = numbers(r.areas)
                if (all.isEmpty()) return null
                val mean = all.average()
                val spread = sqrt(all.sumOf { (it - mean) * (it - mean) } / (all.size - 1).coerceAtLeast(1))
                val limit = mean + (if (r.lowest) -1 else 1) * r.deviations * spread
                change { v, _, _ -> v is Double && if (r.lowest) v < limit || r.equal && v == limit else v > limit || r.equal && v == limit }
            }
            "colorScale" -> {
                val all = numbers(r.areas)
                if (all.isEmpty() || r.colours.size < 2 || r.limits.size != r.colours.size) return null
                val stops = r.limits.zip(r.colours) { l, c -> (place(r, l, all) ?: return null) to c }
                Effect { look, cell, _, _ ->
                    val v = value(cell) as? Double ?: return@Effect null
                    val above = stops.indexOfFirst { it.first >= v }
                    look.copy(fill = when (above) {
                        -1 -> stops.last().second
                        0 -> stops.first().second
                        else -> { val (a, from) = stops[above - 1]; val (b, to) = stops[above]; if (b <= a) to else Styles.mix(to, from, ((v - a) / (b - a)).toFloat()) }
                    })
                }
            }
            "dataBar" -> bar(r)
            "iconSet" -> {
                val all = numbers(r.areas)
                if (all.isEmpty() || r.limits.size < 2) return null
                val steps = r.limits.map { place(r, it, all) ?: return null }
                Effect { look, cell, _, _ ->
                    val v = value(cell) as? Double ?: return@Effect null
                    var i = steps.indices.last { it == 0 || if (r.limits[it].orEqual) v >= steps[it] else v > steps[it] }
                    if (r.reversed) i = steps.lastIndex - i
                    val (set, sign) = r.own?.getOrNull(i) ?: (r.signs to i)
                    look.copy(mark = Mark(set, sign, r.alone))
                }
            }
            else -> null
        }
    }

    private fun effectOf(r: Rule): Effect? = r.formulas.firstOrNull()?.let { f -> Each(r, f).let { e -> change { _, row, column -> e.at(row, column) == true } } }

    /** Bars that begin at zero if there are values on both sides of it. */
    private fun bar(r: Rule): Effect? {
        val all = numbers(r.areas)
        if (all.isEmpty() || r.colours.isEmpty() || r.limits.size != 2) return null
        val b = r.bar
        var low = place(r, r.limits[0], all) ?: return null
        var high = place(r, r.limits[1], all) ?: return null
        val new = b != null && b.axis != "none"
        if (r.limits[0].type == "autoMin") low = minOf(low, 0.0)
        if (r.limits[1].type == "autoMax") high = maxOf(high, 0.0)
        val zero = if (new && low < 0 && high > 0) (if (b?.axis == "middle") 0.5f else (-low / (high - low)).toFloat()) else if (new && high <= 0) 1f else 0f
        val shortest = (b?.shortest ?: 10) / 100f
        val longest = (b?.longest ?: 90) / 100f
        return Effect { look, cell, _, _ ->
            val v = value(cell) as? Double ?: return@Effect null
            val at = if (high <= low) 1f else ((v.coerceIn(low, high) - low) / (high - low)).toFloat()
            val from: Float
            val size: Float
            if (!new) { from = 0f; size = shortest + at * (longest - shortest) } else if (zero == 0f) { from = 0f; size = at * longest } else {
                val end = if (v >= 0) zero + (v.coerceIn(low, high) / maxOf(high, 1e-300)).toFloat() * (1 - zero) else zero - (v.coerceIn(low, high) / minOf(low, -1e-300)).toFloat() * zero
                from = minOf(zero, end); size = maxOf(zero, end) - from
            }
            look.copy(bar = size.coerceIn(0f, 1f), barFrom = if (b?.rightToLeft == true) 1 - from - size else from, barColour = if (v < 0 && new) b?.negative ?: r.colours[0] else r.colours[0], barFades = b?.fades ?: true, barAlone = r.alone)
        }
    }

    private fun compare(how: String?, v: Any?, a: Any?, b: () -> Any?): Boolean {
        if (v is Failure || a is Failure) return how == "notEqual" && v != a || how == "equal" && v == a
        // An empty cell is only equal to something empty.
        if (v == null && how != "equal" && how != "notEqual" && a !is Double) return false
        val x = Compute.compare(v, a)
        return when (how) {
            "equal" -> x == 0 && (v != null || a == null || a == "" || a == 0.0)
            "notEqual" -> x != 0
            "greaterThan" -> x > 0; "greaterThanOrEqual" -> x >= 0; "lessThan" -> x < 0; "lessThanOrEqual" -> x <= 0
            "between", "notBetween" -> { val o = b(); val (low, high) = if (Compute.compare(a, o) <= 0) a to o else o to a; (Compute.compare(v, low) >= 0 && Compute.compare(v, high) <= 0) == (how == "between") }
            else -> false
        }
    }

    private fun same(v: Any) = if (v is String) v.lowercase() else v

    private fun values(areas: List<Area>): List<Any> = sheet.rows.flatMap { r ->
        if (areas.none { r.number in it.top..it.bottom }) emptyList() else r.cells.filterIndexed { i, c -> c.value != null && areas.any { it.has(r.number, r.columns[i]) } }.mapNotNull(::value)
    }

    private fun numbers(areas: List<Area>) = values(areas).filterIsInstance<Double>().sorted()

    /** The number that a limit stands for. Those of a formula count from the first cell. */
    private fun place(r: Rule, l: Rule.Limit, all: List<Double>): Double? {
        val own by lazy { l.value?.let { t -> t.toDoubleOrNull() ?: r.areas[0].let { compute.value(t, here(r, it.top, it.left)) as? Double } } }
        return when (l.type) {
            "min", "autoMin" -> all.first()
            "max", "autoMax" -> all.last()
            "percent" -> own?.let { all.first() + (all.last() - all.first()) * it / 100 }
            "percentile" -> own?.let { (it.coerceIn(0.0, 100.0) / 100 * (all.size - 1)).let { p -> val i = floor(p).toInt(); all[i] + (p - i) * (all[minOf(i + 1, all.lastIndex)] - all[i]) } }
            else -> own
        }
    }

    /** The days from the first to before the last that a name like lastWeek means. */
    private fun period(name: String): Pair<Double, Double>? {
        val today = now.toLocalDate()
        val sunday = today.minusDays(today.dayOfWeek.value % 7L)
        val month = today.withDayOfMonth(1)
        fun days(from: LocalDate, until: LocalDate) = compute.serial(from) to compute.serial(until)
        return when (name) {
            "today" -> days(today, today.plusDays(1)); "yesterday" -> days(today.minusDays(1), today); "tomorrow" -> days(today.plusDays(1), today.plusDays(2))
            "last7Days" -> days(today.minusDays(6), today.plusDays(1))
            "thisWeek" -> days(sunday, sunday.plusWeeks(1)); "lastWeek" -> days(sunday.minusWeeks(1), sunday); "nextWeek" -> days(sunday.plusWeeks(1), sunday.plusWeeks(2))
            "thisMonth" -> days(month, month.plus(1, ChronoUnit.MONTHS)); "lastMonth" -> days(month.minusMonths(1), month); "nextMonth" -> days(month.plusMonths(1), month.plusMonths(2))
            else -> null
        }
    }

    private companion object {
        const val MOST = 1000
        const val MOST_WORK = 5_000_000L
        val GRADED = setOf("colorScale", "dataBar", "iconSet")
    }
}
