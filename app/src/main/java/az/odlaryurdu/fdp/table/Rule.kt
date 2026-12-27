package az.odlaryurdu.fdp.table

/**
 * A condition with what it changes, as the file says it.
 * @property type by the names of xlsx files, like cellIs or colorScale
 * @property rank the least one counts most
 * @property how an operator like greaterThan, or a time like lastWeek
 */
internal class Rule(
    val areas: List<Area>, val type: String, val rank: Int, val stops: Boolean = false,
    val change: Styles.Change? = null, val how: String? = null, val formulas: List<String> = emptyList(), val text: String? = null,
    val limits: List<Limit> = emptyList(), val colours: List<Int> = emptyList(),
    /** For the highest or lowest ones: how many, whether that is in percent, and whether the lowest are meant. */
    val count: Int = 10, val percent: Boolean = false, val lowest: Boolean = false,
    /** For those above or below the average: whether equal ones count, and how many deviations away they must be. */
    val equal: Boolean = false, val deviations: Int = 0,
    /** For signs and bars: whether the value itself is not shown. */
    val signs: String = "3TrafficLights1", val own: List<Pair<String, Int>>? = null, val alone: Boolean = false, val reversed: Boolean = false,
    val bar: Bar? = null,
) {
    /** @property type num, percent, percentile, formula, min, max, autoMin or autoMax */
    class Limit(val type: String, val value: String? = null, val orEqual: Boolean = true)

    /** What newer files say about bars in cells: how long they are in percent of the cell, and the colour of those below zero. */
    class Bar(val shortest: Int = 10, val longest: Int = 90, val fades: Boolean = true, val negative: Int? = null, val axis: String = "none", val rightToLeft: Boolean = false)
}
