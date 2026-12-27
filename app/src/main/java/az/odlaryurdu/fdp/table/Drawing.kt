package az.odlaryurdu.fdp.table

/** A place in the grid: some pixels after the beginning of a row or column, or a share of it. */
open class Spot(val index: Int, val offset: Float = 0f, val share: Float = 0f) {
    open fun on(axis: Axis): Double = if (index >= axis.count) axis.start(axis.count) else axis.start(index) + (offset + share * axis.size(index)).coerceIn(0f, axis.size(index))
}

/** A place that does not go along with the cells. */
class Free(private val at: Float) : Spot((at / 64).toInt().coerceIn(0, 2000)) {
    override fun on(axis: Axis) = at.toDouble()
}

/** Where something lies over the cells. It is as large as [width] and [height] say, or reaches to [right] and [bottom]. */
class Anchor(val left: Spot, val top: Spot, val right: Spot? = null, val bottom: Spot? = null, val width: Float = 0f, val height: Float = 0f) {
    /** The row and column that it surely reaches. */
    val last get() = (bottom?.index ?: (top.index + (height / 20).toInt())).coerceAtMost(top.index + MOST) to (right?.index ?: (left.index + (width / 64).toInt())).coerceAtMost(left.index + MOST)

    fun box(columns: Axis, rows: Axis): Box {
        val x = left.on(columns)
        val y = top.on(rows)
        return Box(x, y, right?.on(columns)?.minus(x) ?: width.toDouble(), bottom?.on(rows)?.minus(y) ?: height.toDouble())
    }

    private companion object {
        const val MOST = 2000
    }
}

/** In pixels of which 96 make an inch. */
data class Box(val x: Double, val y: Double, val width: Double, val height: Double) {
    val right get() = x + width
    val bottom get() = y + height
    fun has(px: Double, py: Double) = px in x..right && py in y..bottom
    fun touches(l: Double, t: Double, r: Double, b: Double) = x < r && right > l && y < b && bottom > t
}

/**
 * Something that lies over the cells.
 * @property parts one thing, or those of a group, each at its place in parts of the whole
 */
class Drawing(val anchor: Anchor, val parts: List<Part>, val name: String = "") {
    /** @property turn to the right in degrees, around the middle */
    class Part(val content: Content, val left: Float = 0f, val top: Float = 0f, val width: Float = 1f, val height: Float = 1f, val turn: Float = 0f, val flipX: Boolean = false, val flipY: Boolean = false)

    sealed interface Content

    /** Something that others know how to draw. */
    open class Inlay(val draw: (Pen, w: Float, h: Float) -> Unit) : Content

    /** Things that are turned together. */
    class Group(val parts: List<Part>) : Content

    val chart: Chart? get() = parts.singleOrNull()?.content as? Chart
    /** Whether there is more to see when it is looked at alone. */
    val opens = parts.any { it.content !is Figure }
}

/**
 * A picture whose bytes are only fetched when it is looked at.
 * @property cut what is not shown at the left, top, right and bottom, in parts of the whole
 * @property frame the shape that it fills, with the line around it
 * @property alpha 1 when nothing shines through it
 */
class Picture(val type: String, val cut: FloatArray? = null, val frame: Figure? = null, val alpha: Float = 1f, private val load: () -> ByteArray?) : Drawing.Content {
    /** Blocking. */
    fun bytes(): ByteArray? = load()
}

/** @property stops places from 0 to 1 with their colours; one alone is a plain fill
 *  @property angle to the right from going rightwards, in degrees, or null for going outwards from the middle */
class Ground(val stops: List<Pair<Float, Int>>, val angle: Float? = 0f) {
    constructor(colour: Int) : this(listOf(0f to colour))

    val colour get() = if (stops.size == 1) stops[0].second else Styles.mix(stops.first().second, stops.last().second, 0.5f)
    val isPlain get() = stops.size == 1 || stops.all { it.second == stops[0].second }
}

/** @property width in pixels
 *  @property dash lengths of lines and gaps in widths of the line */
class Stroke(val colour: Int, val width: Float = 1f, val dash: FloatArray? = null, val startArrow: Boolean = false, val endArrow: Boolean = false) {
    companion object {
        /** By the names of DrawingML. */
        fun dash(name: String?): FloatArray? = when (name) {
            "dash" -> floatArrayOf(4f, 3f)
            "dot", "sysDot" -> floatArrayOf(1f, 1.5f)
            "sysDash" -> floatArrayOf(3f, 1.5f)
            "lgDash" -> floatArrayOf(8f, 3f)
            "dashDot", "sysDashDot" -> floatArrayOf(4f, 2f, 1f, 2f)
            "lgDashDot" -> floatArrayOf(8f, 3f, 1f, 3f)
            "lgDashDotDot", "sysDashDotDot" -> floatArrayOf(8f, 3f, 1f, 3f, 1f, 3f)
            else -> null
        }
    }
}

/** Letters of a drawing. The size is in points.
 *  @property gap pixels that are added after each letter */
data class Letters(val size: Float = 10f, val bold: Boolean = false, val italic: Boolean = false, val colour: Int? = null, val font: FontKind = FontKind.SANS, val underline: Boolean = false, val gap: Float = 0f)

/** Lines of words, each made of pieces of one look. */
class Lines(val lines: List<Line>) {
    class Line(val pieces: List<Pair<String, Letters>>, val side: Side = Side.USUAL)

    val text get() = lines.joinToString("\n") { l -> l.pieces.joinToString("") { it.first } }
    val isEmpty get() = lines.all { l -> l.pieces.all { it.first.isBlank() } }

    companion object {
        fun of(text: String, letters: Letters) = Lines(text.split('\n').map { Line(listOf(it to letters)) })
    }
}

/** What something throws on the ground behind it, that far to the right and down, and [blur] pixels wide at its edge. */
class Shadow(val colour: Int, val x: Float, val y: Float, val blur: Float)

/**
 * A box, an arrow or a line, with or without words.
 * @property shape its name in DrawingML, unless it has a [form] or an [outline] of its own
 */
class Figure internal constructor(val shape: String, val fill: Ground?, val line: Stroke?, val words: Lines? = null, val level: Level = Level.TOP, val pads: FloatArray = floatArrayOf(9.6f, 4.8f, 9.6f, 4.8f), val outline: List<Outline> = emptyList(), val adjust: Map<String, Float> = emptyMap(), val wrap: Boolean = true, internal val form: Geometry? = null, val shadow: Shadow? = null) : Drawing.Content {
    companion object {
        /** A box to tick or, if it is [round], a button to choose with, before its words. */
        fun choice(round: Boolean, checked: Boolean, words: Lines?): Figure {
            val sign = if (round) (if (checked) "◉" else "○") else if (checked) "☑" else "☐"
            val l = words?.lines?.firstOrNull()?.pieces?.firstOrNull()?.second ?: Letters(10f, colour = Styles.BLACK)
            val lines = words?.lines.orEmpty().ifEmpty { listOf(Lines.Line(emptyList())) }
            return Figure("rect", null, null, Lines(listOf(Lines.Line(listOf("$sign " to l) + lines[0].pieces, Side.LEFT)) + lines.drop(1)), Level.MIDDLE, FloatArray(4) { 2f })
        }

        fun button(words: Lines?) = Figure("rect", Ground(0xFFE1E1E1.toInt()), Stroke(Inks.GREY), words?.let { w -> Lines(w.lines.map { Lines.Line(it.pieces, Side.CENTRE) }) }, Level.MIDDLE, FloatArray(4) { 2f })
    }
}

/** A line of points in parts of [width] and [height]: moves, lines, curves and ends. */
class Outline(val width: Float, val height: Float, val steps: List<Step>, val filled: Boolean = true, val drawn: Boolean = true) {
    /** @property kind M to go somewhere, L for a line, C for a curve with two points that pull it, Z back to the beginning */
    class Step(val kind: Char, val at: FloatArray)
}

/** A chart as small as a cell. */
class Spark(val kind: Kind, val values: List<Double?>, val colour: Int, val negative: Int?, val first: Int?, val last: Int?, val high: Int?, val low: Int?, val marker: Int?, val axis: Int?, val least: Double?, val most: Double?, val weight: Float) {
    enum class Kind { LINE, COLUMN, WIN }
}
