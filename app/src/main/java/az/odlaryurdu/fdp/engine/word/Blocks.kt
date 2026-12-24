package az.odlaryurdu.fdp.engine.word

enum class Align { LEFT, CENTER, RIGHT, JUSTIFY }
enum class Lift { NONE, SUPER, SUB }

data class RunLook(
    val look: Look, val size: Float, val underline: Boolean = false, val strike: Boolean = false,
    val lift: Lift = Lift.NONE, val background: Int? = null, val link: String? = null,
    /** Width of the letters in percent, where the replaced font was narrower or wider. */
    val stretch: Int = 100,
)

sealed interface Inline
data class TextRun(val text: String, val look: RunLook) : Inline
/** A jump to the next stop of the paragraph's [ParagraphBlock.tabs]. */
data object TabRun : Inline
data object PageNumber : Inline
/** An equation. [alone] when it has the line for itself. */
class MathRun(val formula: Formula, val alone: Boolean) : Inline
/** A picture in the line, or one that text flows around when [float] is set. */
class PictureRun(
    val picture: Picture, val width: Float, val height: Float, val float: Float2? = null,
    /** How far it reaches below the line, in points. */
    val drop: Float = 0f,
) : Inline
/** Offset from the left edge of the column and from the top of the paragraph in points, or from the corner of the page. */
class Float2(val x: Float, val y: Float, val behind: Boolean = false, val page: Boolean = false)

class TabStop(val at: Float, val align: Align = Align.LEFT, val dots: Boolean = false)

/** Marker of a list paragraph: a bullet when [number] is null. */
class ListMark(val number: Int?, val format: NumberFormat, val prefix: String, val suffix: String, val look: RunLook) {
    fun matches(o: ListMark) = (number == null) == (o.number == null) && format == o.format && prefix == o.prefix && suffix == o.suffix
}
enum class NumberFormat(val word: String) { BULLET("bullet"), DECIMAL("decimal"), LOWER_LETTER("lowerLetter"), UPPER_LETTER("upperLetter"), LOWER_ROMAN("lowerRoman") }

sealed interface Block

/** Goes on at the top of the next column. */
data object ColumnBreak : Block

class ParagraphBlock(
    var runs: List<Inline>,
    val align: Align = Align.LEFT,
    /** Indents from the edges of the column, in points. [first] is relative to [left]. */
    var left: Float = 0f,
    var right: Float = 0f,
    val first: Float = 0f,
    var before: Float = 0f,
    /** Distance of the baselines in points, or null for a single line. */
    val leading: Float? = null,
    val size: Float = 11f,
    var tabs: List<TabStop> = emptyList(),
    val background: Int? = null,
    val mark: ListMark? = null,
    /** The last line fills the column, so that the text may go on in the next column or on the next page. */
    val open: Boolean = false,
    val lineCount: Int = 1,
) : Block {
    var heading = 0
    var ruleBelow: Line? = null
    var pageBreak = false
    /** Stood at the top of a page of the original. */
    var startsPage = false
    /** The spaces are kept as printed instead of a little narrower, because nothing can move to the next page. */
    var exact = false
    val text get() = runs.joinToString("") { if (it is TextRun) it.text else if (it is TabRun) "\t" else "" }
}

/** A line below a paragraph. */
class Line(val color: Int, val gap: Float, val thick: Float)

class Cell(val row: Int, val column: Int, val rows: Int, val columns: Int, val blocks: List<Block>, val background: Int?, val borders: Borders, val middle: Boolean)
class Borders(val top: Int?, val bottom: Int?, val left: Int?, val right: Int?)

class TableBlock(var left: Float, val columns: List<Float>, val rows: List<Float>, val cells: List<Cell>, var before: Float = 0f, val margin: Float = 4f) : Block

/** A strip of the page: one column over the whole width, or several next to each other. */
class Band(val columns: List<ColumnBlocks>)
class ColumnBlocks(val left: Float, val right: Float, val blocks: List<Block>, val bottom: Float = Float.MAX_VALUE)
