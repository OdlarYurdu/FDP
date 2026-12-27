package az.odlaryurdu.fdp.engine.word

import az.odlaryurdu.fdp.engine.PRect
import java.io.File

/** The look of a letter, with the font already named the way Word knows it. */
data class Look(val font: String, val bold: Boolean, val italic: Boolean, val color: Int)

/** One printed letter. [x0] and [x1] are where it starts and where the next one follows, [base] is its baseline. */
class SourceChar(
    val c: Int, val x0: Float, val x1: Float, val base: Float, val size: Float, val look: Look,
    val underline: Boolean = false, val strike: Boolean = false,
    /** From a font for formulas. */
    val math: Boolean = false,
    /** A small formula in the line, with its place on the page; [c] is [PICTURE] then. */
    val picture: Pair<PRect, Picture>? = null,
    /** Where there is ink. Only known for the letters of formulas. */
    val ink: PRect? = null,
    /** The accent over the letter, as a combining sign, or 0. */
    val mark: Int = 0,
    /** A small formula in the line that can be edited; [c] is [PICTURE] then, too. */
    val formula: Formula? = null,
) {
    private fun copy(
        c: Int = this.c, x0: Float = this.x0, x1: Float = this.x1, base: Float = this.base, look: Look = this.look, underline: Boolean = this.underline, strike: Boolean = this.strike,
        math: Boolean = this.math, ink: PRect? = this.ink, mark: Int = this.mark,
    ) = SourceChar(c, x0, x1, base, size, look, underline, strike, math, picture, ink, mark, formula)

    fun looking(like: Look) = if (like == look) this else copy(look = like)
    fun lined(under: Boolean, through: Boolean) = if (under == underline && through == strike) this else copy(underline = under, strike = through)
    fun marked(accent: Int, over: PRect?) = copy(mark = accent, ink = if (over == null) ink else ink?.union(over))
    fun inked(where: PRect) = copy(ink = where)
    /** The same sign, now that it is known what it means and where it stands. */
    fun known(sign: Int, on: Float, where: PRect) = copy(c = sign, base = on, ink = where, math = true)

    companion object {
        const val PICTURE = 0xFFFC
    }

    val centerX get() = (x0 + x1) / 2
    val centerY get() = base - size * 0.3f
}

/** A line or area drawn on the page. [rectangle] is false for everything slanted or curved. */
class SourceVector(val box: PRect, val color: Int, val stroked: Boolean, val rectangle: Boolean, val gradient: Boolean = false,
    /** The whole frame when this is a part of one with round corners. */
    val frame: PRect? = null,
)

/** A picture on the page. [load] is called at most once, while the page is being read. */
class SourceImage(val box: PRect, val load: () -> Picture?)

class SourceLink(val box: PRect, val uri: String)

/** An encoded picture; [type] is png or jpeg. It waits in [file] when there is one, to save memory. */
class Picture(bytes: ByteArray, val type: String, private val file: File? = null, /** The same for equal pictures. */ val id: String = "") {
    private val kept = if (file == null) bytes else null
    val bytes: ByteArray get() = kept ?: file!!.readBytes()

    init {
        file?.writeBytes(bytes)
    }
}

/** Everything of one PDF page that a Word document can take over. */
class SourcePage(
    val width: Float,
    val height: Float,
    /** Horizontal lines of text in reading order. */
    val lines: List<List<SourceChar>>,
    val vectors: List<SourceVector> = emptyList(),
    val images: List<SourceImage> = emptyList(),
    val links: List<SourceLink> = emptyList(),
    /** Where text stands that is turned to the side. */
    val turned: List<PRect> = emptyList(),
    /** The text is an invisible layer over a scan. */
    val scanned: Boolean = false,
    /** Where a scan shows something that is no text, such as a photograph. */
    val photos: () -> List<PRect> = { emptyList() },
    /** Draws a part of the page as a picture. */
    val render: (PRect) -> Picture? = { null },
    /** The same without the text. */
    val picture: (PRect) -> Picture? = render,
    /** Draws only the colours a part of the page has as its background. */
    val ground: (PRect) -> Picture? = { null },
    /** Only for a slide: draws it without its text, but with the text in the first areas and without the tables in the second. */
    val backdrop: ((List<PRect>, List<PRect>) -> Picture?)? = null,
    /** The page was made of a presentation, where words in shapes are text like any other. */
    val fromSlides: Boolean = false,
)
