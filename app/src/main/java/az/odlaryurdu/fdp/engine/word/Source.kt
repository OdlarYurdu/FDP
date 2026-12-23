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
) {
    fun looking(like: Look) = if (like == look) this else SourceChar(c, x0, x1, base, size, like, underline, strike, math, picture)
    fun lined(under: Boolean, through: Boolean) = if (under == underline && through == strike) this else SourceChar(c, x0, x1, base, size, look, under, through, math, picture)

    companion object {
        const val PICTURE = 0xFFFC
    }

    val centerX get() = (x0 + x1) / 2
    val centerY get() = base - size * 0.3f
}

/** A line or area drawn on the page. [rectangle] is false for everything slanted or curved. */
class SourceVector(val box: PRect, val color: Int, val stroked: Boolean, val rectangle: Boolean)

/** A picture on the page. [load] is called at most once, while the page is being read. */
class SourceImage(val box: PRect, val load: () -> Picture?)

class SourceLink(val box: PRect, val uri: String)

/** An encoded picture; [type] is png or jpeg. It waits in [file] when there is one, to save memory. */
class Picture(bytes: ByteArray, val type: String, private val file: File? = null) {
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
    /** Draws a part of the page as a picture. */
    val render: (PRect) -> Picture? = { null },
)
