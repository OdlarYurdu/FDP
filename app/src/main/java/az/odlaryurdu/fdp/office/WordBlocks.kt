package az.odlaryurdu.fdp.office

import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.FontKind
import az.odlaryurdu.fdp.table.Side
import az.odlaryurdu.fdp.table.Stroke
import java.io.IOException

/** There is something in the document that is only shown rightly by the longer way of opening it. */
class NotSimpleException(what: String) : IOException(what)

/**
 * How letters look. All lengths are in pixels of which 96 make an inch, but [size] is in points.
 * @property high the height of a line of this font in parts of the size
 * @property signs the name of a font that has signs in place of letters
 * @property raised 1 for small and high, -1 for small and low
 */
internal data class RunLook(
    val font: FontKind = FontKind.SERIF, val high: Float = 1.15f, val signs: String? = null, val size: Float = 10f, val bold: Boolean = false, val italic: Boolean = false,
    val underline: Boolean = false, val strike: Boolean = false, val caps: Boolean = false, val small: Boolean = false, val raised: Int = 0, val lift: Float = 0f,
    val colour: Int? = null, val ground: Int? = null, val gap: Float = 0f, val hidden: Boolean = false, val language: String? = null,
)

/** @property kind l, r, c or d for where the text stands to the place, or x when there is none here any more */
internal class TabStop(val at: Float, val kind: Char, val leader: Char? = null)

internal enum class LineRule { TIMES, EXACT, LEAST }

/** A line around something, some pixels away from it. */
internal class Border(val line: Stroke, val space: Float = 0f, val double: Boolean = false)

/** Null stands for what nobody has said, a border without a width for one that shall not be there. */
internal data class Borders(
    val left: Border? = null, val top: Border? = null, val right: Border? = null, val bottom: Border? = null, val across: Border? = null, val down: Border? = null,
) {
    fun under(own: Borders?) = if (own == null) this else Borders(own.left ?: left, own.top ?: top, own.right ?: right, own.bottom ?: bottom, own.across ?: across, own.down ?: down)
}

/** @property first how much further to the right the first line begins
 *  @property spread whether its lines are made as wide as there is room
 *  @property level of a heading, from 0 on */
internal data class ParaLook(
    val side: Side = Side.LEFT, val left: Float = 0f, val right: Float = 0f, val first: Float = 0f, val before: Float = 0f, val after: Float = 0f, val line: Float = 1f, val rule: LineRule = LineRule.TIMES,
    val tabs: List<TabStop> = emptyList(), val borders: Borders? = null, val ground: Int? = null, val keepNext: Boolean = false, val keepLines: Boolean = false, val breakBefore: Boolean = false, val widow: Boolean = true,
    val contextual: Boolean = false, val spread: Boolean = false, val list: Int = 0, val listLevel: Int = 0, val style: String? = null, val level: Int? = null,
)

internal sealed interface Piece {
    val look: RunLook

    class Words(val text: String, override val look: RunLook, val link: String? = null) : Piece
    class Tab(override val look: RunLook, val link: String? = null) : Piece
    /** @property kind l for a new line, p for a new page and c for a new column */
    class Break(val kind: Char, override val look: RunLook) : Piece
    /** A drawing that stands in the line like a letter.
     *  @property joins whether the word right after it stays on its line */
    class Picture(val parts: List<Drawing.Part>, val width: Float, val height: Float, override val look: RunLook, val link: String? = null, val joins: Boolean = false) : Piece
    class Floating(val thing: Afloat, override val look: RunLook) : Piece
    class Note(val note: Footnote, override val look: RunLook) : Piece
    /** The number of the page or, if [total], of all pages. */
    class Number(val total: Boolean, val format: String?, override val look: RunLook) : Piece
}

internal class Footnote(val mark: String, val blocks: List<Block>)

/** Something with a place of its own on the page. */
internal class Afloat(
    val parts: List<Drawing.Part>, val width: Float, val height: Float, val fromX: String, val sideX: String?, val x: Float, val fromY: String, val sideY: String?, val y: Float,
    val wrap: Wrap, val space: FloatArray, val behind: Boolean, val inCell: Boolean,
) {
    enum class Wrap { NONE, AROUND, ABOVE }
}

internal sealed interface Block

/** @property mark how the end of the paragraph looks, which gives an empty one its height */
internal class Para(val look: ParaLook, val pieces: List<Piece>, val mark: RunLook, val label: Label? = null, val names: List<String> = emptyList()) : Block {
    /** The number or sign of a list, followed by a tab, a space or nothing. */
    class Label(val text: String, val look: RunLook, val then: Char, val side: Side)

    /** The ends of pages or columns before everything else. */
    val ends get() = pieces.takeWhile { it is Piece.Break && it.kind != 'l' }.map { it as Piece.Break }

    /** What its lines are made of, once that is known. */
    var tokens: ArrayList<Token>? = null
}

/** Paragraphs or a table with a place of their own, with the text around them. What is not said is as large as it must be. */
internal class Framed(
    val blocks: List<Block>, val width: Float?, val height: Float?, val exact: Boolean, val fromX: String, val sideX: String?, val x: Float, val fromY: String, val sideY: String?, val y: Float, val space: FloatArray,
) : Block

/** @property widths of all columns, where they are said */
internal class Table(val widths: List<Float>, val rows: List<Row>, val left: Float, val side: Side, val isFixed: Boolean, val wanted: Float?, val share: Float?) : Block {
    class Row(val cells: List<Cell>, val skip: Int, val height: Float, val isExact: Boolean, val whole: Boolean, val isHead: Boolean)
    /** @property merged whether it goes on with the cell above
     *  @property opens whether cells below may go on with it */
    class Cell(
        val blocks: List<Block>, val span: Int, val width: Float?, val share: Float?, val merged: Boolean, val opens: Boolean, val borders: Borders, val ground: Int?, val pads: FloatArray, val level: Char,
    )
}

/** Paper and what is on each of its pages. */
internal class Paper(
    val width: Float, val height: Float, val left: Float, val top: Float, val right: Float, val bottom: Float, val headAt: Float, val footAt: Float,
    val columns: List<Pair<Float, Float>>, val line: Boolean, val starts: String, val heads: Map<String, List<Block>>, val feet: Map<String, List<Block>>, val ownFirst: Boolean,
    val number: Int?, val format: String?, val level: Char, val borders: Borders?, val bordersFromPage: Boolean,
)

internal class Part(val blocks: List<Block>, val paper: Paper)
