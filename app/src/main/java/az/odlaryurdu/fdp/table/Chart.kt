package az.odlaryurdu.fdp.table

/** A chart with all that its file says about it. Colours that the file leaves open are already filled in. */
class Chart(
    val groups: List<Group>,
    val axes: List<Ruler> = emptyList(),
    val title: Title? = null,
    val legend: Legend? = null,
    val ground: Ground? = null, val edge: Stroke? = null,
    val plotGround: Ground? = null, val plotEdge: Stroke? = null,
    /** Where the inner part is, if somebody has moved it: left, top, width and height in parts of the whole. */
    val plotPlace: FloatArray? = null, val plotInner: Boolean = false,
    val letters: Letters = Letters(),
    val gaps: Gaps = Gaps.GAP,
    val round: Boolean = false,
    /** The name of a kind that cannot be drawn. */
    val unknown: String? = null,
    val table: Table? = null,
) : Drawing.Content {
    enum class Kind { COLUMN, BAR, LINE, AREA, PIE, RING, SCATTER, BUBBLE, RADAR, SURFACE, TREE }
    enum class Stacking { NONE, STACKED, PERCENT }

    /** What is done where a value is missing. */
    enum class Gaps { GAP, ZERO, SPAN }

    class Title(val words: Lines, val place: FloatArray? = null, val overlay: Boolean = false, val turn: Int? = null, val ground: Ground? = null, val edge: Stroke? = null)

    /** @property side one of r, l, t, b and c for the upper right corner */
    class Legend(val side: Char, val letters: Letters, val hidden: Set<Int> = emptySet(), val overlay: Boolean = false, val place: FloatArray? = null, val ground: Ground? = null, val edge: Stroke? = null)

    /** The values in rows below a chart. */
    class Table(val keys: Boolean, val letters: Letters, val line: Stroke?, val across: Boolean = true, val down: Boolean = true, val around: Boolean = true)

    /** Series that are drawn in one way. */
    class Group(
        val kind: Kind, val series: List<Series>, val stacking: Stacking = Stacking.NONE, val x: Int = 0, val y: Int = 0,
        /** Between the columns of two places, in percent of the width of one; and how far those of one place cover each other. */
        val gap: Int = 150, val overlap: Int = 0,
        /** One series with a colour for each point. */
        val varied: Boolean = false,
        val hole: Int = 50, val turn: Int = 0,
        val filled: Boolean = false, val scale: Int = 100, val byWidth: Boolean = false,
        val drops: Stroke? = null, val spans: Stroke? = null, val steps: Steps? = null, val solid: Boolean = false,
    )

    /** Boxes from the first to the last series, like for prices at the beginning and end of a day. */
    class Steps(val up: Part, val down: Part, val gap: Int)

    /** How one part looks. */
    class Part(val fill: Ground?, val line: Stroke?)

    class Marker(val sign: String, val size: Float, val fill: Ground?, val line: Stroke?)

    class Series(
        val number: Int, val name: String,
        /** Names of the places, or numbers for them. Several lists for names within names, the innermost first. */
        val places: List<List<Any?>>, val placeFormat: String,
        val values: List<Double?>, val format: String,
        val look: Part, val points: Map<Int, Part> = emptyMap(),
        val marker: Marker? = null, val markers: Map<Int, Marker?> = emptyMap(),
        val sizes: List<Double?> = emptyList(), val smooth: Boolean = false,
        val tags: Tags? = null, val trends: List<Trend> = emptyList(), val errors: List<Errors> = emptyList(),
        val apart: Map<Int, Int> = emptyMap(), val apartAll: Int = 0,
        val negative: Ground? = null,
    ) {
        /** Whether the places are numbers. */
        val isNumbered = places.firstOrNull()?.any { it is Double } == true
        /** One without a name gets the one that Excel gives it. */
        val shownName get() = name.ifEmpty { "Series${number + 1}" }
    }

    /** What stands beside the points. */
    class Tags(val all: Tag?, val own: Map<Int, Tag?> = emptyMap()) {
        fun at(i: Int) = if (i in own) own[i] else all
    }

    class Tag(
        val value: Boolean, val place: Boolean = false, val series: Boolean = false, val percent: Boolean = false, val size: Boolean = false, val key: Boolean = false,
        val where: String? = null, val between: String = ", ", val format: String? = null, val letters: Letters = Letters(), val words: Lines? = null, val ground: Ground? = null, val edge: Stroke? = null,
        val turn: Int = 0,
        /** How far somebody has moved it, in parts of the whole. */
        val moved: FloatArray? = null,
        /** [moved] is its left upper corner itself, and not how far it is from its usual place. */
        val placed: Boolean = false,
    )

    class Trend(val kind: String, val order: Int, val period: Int, val forward: Double, val backward: Double, val start: Double?, val line: Stroke, val equation: Boolean, val fit: Boolean, val name: String?, val letters: Letters)

    /** How far each value may be wrong. */
    class Errors(val upright: Boolean, val plus: List<Double?>, val minus: List<Double?>, val caps: Boolean, val line: Stroke)

    /** An axis. */
    class Ruler(
        val id: Int, val kind: Kind, val side: Char, val hidden: Boolean = false, val crosses: Int = 0,
        val least: Double? = null, val most: Double? = null, val step: Double? = null, val smallStep: Double? = null, val log: Double? = null, val reversed: Boolean = false,
        val grid: Stroke? = null, val smallGrid: Stroke? = null, val line: Stroke? = null, val ground: Ground? = null,
        val letters: Letters = Letters(), val format: String? = null, val turn: Int? = null,
        /** out, in, cross or none */
        val ticks: String = "out", val smallTicks: String = "none",
        /** nextTo, low, high or none */
        val words: String = "nextTo",
        /** Where on the axis that it crosses this one stands: min, max, a number in [meetsAt], or null for zero. */
        val meets: String? = null, val meetsAt: Double? = null,
        /** Whether columns stand between the marks. */
        val between: Boolean = true, val everyWord: Int? = null, val everyMark: Int? = null,
        val title: Title? = null, val unit: Double? = null, val unitName: String? = null,
        /** days, months or years between two places, if they are dates. */
        val days: String? = null,
    ) {
        enum class Kind { PLACES, VALUES, DATES }
    }

    /** The words that say what this is about, for lists and for those who cannot see it. */
    val label: String get() = title?.words?.text?.takeIf { it.isNotBlank() } ?: groups.flatMap { it.series }.map { it.name }.filter { it.isNotBlank() }.distinct().take(4).joinToString(", ")
}
