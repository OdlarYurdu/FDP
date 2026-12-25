package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.PDFAnnotation

class PasswordRequiredException : Exception("Password required")
class UnsupportedGlyphException(val characters: String) : Exception("No glyph for: $characters")
/** The page has no place left for that much text, not even in small letters. */
class NoRoomException : Exception("No room on the page")
class SaveException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class OutlineNode(val title: String, val page: Int, val y: Float?, val depth: Int, val hasChildren: Boolean)

sealed interface LinkTarget {
    data class Internal(val page: Int, val y: Float?) : LinkTarget
    data class External(val uri: String) : LinkTarget
}

data class PageLink(val rect: PRect, val target: LinkTarget)

/** @property wholeWord finds "on" only where it stands alone, not in "operation" */
data class SearchOptions(
    val wholeWord: Boolean = false,
    val matchCase: Boolean = false,
    val ignoreDiacritics: Boolean = false,
)

/** One match; it can span several lines, hence several quads. */
data class SearchHit(val page: Int, val quads: List<PQuad>, val snippet: String)

enum class AnnotKind(val type: Int) {
    TEXT(PDFAnnotation.TYPE_TEXT),
    FREE_TEXT(PDFAnnotation.TYPE_FREE_TEXT),
    LINE(PDFAnnotation.TYPE_LINE),
    SQUARE(PDFAnnotation.TYPE_SQUARE),
    CIRCLE(PDFAnnotation.TYPE_CIRCLE),
    POLYGON(PDFAnnotation.TYPE_POLYGON),
    POLYLINE(PDFAnnotation.TYPE_POLY_LINE),
    HIGHLIGHT(PDFAnnotation.TYPE_HIGHLIGHT),
    UNDERLINE(PDFAnnotation.TYPE_UNDERLINE),
    SQUIGGLY(PDFAnnotation.TYPE_SQUIGGLY),
    STRIKEOUT(PDFAnnotation.TYPE_STRIKE_OUT),
    REDACT(PDFAnnotation.TYPE_REDACT),
    STAMP(PDFAnnotation.TYPE_STAMP),
    CARET(PDFAnnotation.TYPE_CARET),
    INK(PDFAnnotation.TYPE_INK),
    FILE(PDFAnnotation.TYPE_FILE_ATTACHMENT),
    OTHER(PDFAnnotation.TYPE_UNKNOWN);

    val isTextMarkup get() = this == HIGHLIGHT || this == UNDERLINE || this == SQUIGGLY || this == STRIKEOUT

    companion object {
        fun of(type: Int) = entries.firstOrNull { it.type == type } ?: OTHER
    }
}

/** Stable reference to an annotation: object number when it has one, else its position on the page. */
data class AnnotId(val page: Int, val objectNumber: Int, val index: Int)

data class AnnotInfo(
    val id: AnnotId,
    val kind: AnnotKind,
    val rect: PRect,
    val contents: String,
    val author: String,
    val color: Int?,
    val fillColor: Int?,
    val opacity: Float,
    val borderWidth: Float?,
    val fontSize: Float?,
    val modifiedAt: Long,
    val locked: Boolean,
    /** End points for a line, vertices for polygons; empty for the rest. */
    val points: List<PPoint> = emptyList(),
    /** What was typed, when this is a formula made in this app. */
    val formula: String? = null,
) {
    val canMove get() = !locked && !kind.isTextMarkup && kind != AnnotKind.OTHER
    val canResize get() = canMove && kind != AnnotKind.TEXT && kind != AnnotKind.FILE && kind != AnnotKind.CARET
}

/**
 * A formula as lines and areas. [drawing] holds PDF operators with 1000 units to the size of the letters and y
 * going up from the line of writing; the box around it starts at [x] and [bottom]. [omml] is the same as an equation for Word.
 */
class Formula(val latex: String, val x: Float, val bottom: Float, val width: Float, val height: Float, val drawing: String, val omml: String = "") {
    init {
        require(width > 0 && height > 0 && width < 1e6f && height < 1e6f) { "Empty formula" }
        // It comes from a web page: nothing but shapes gets into a document.
        require(drawing.isNotBlank() && drawing.splitToSequence(' ', '\n').all { it in SHAPES || NUMBER.matches(it) }) { "Not a drawing" }
    }

    private companion object {
        val SHAPES = setOf("m", "l", "c", "h", "f", "S", "w", "q", "Q", "W", "n")
        val NUMBER = Regex("-?\\d{1,7}(\\.\\d{1,4})?")
    }
}

/** Colours are ARGB ints; opacity is separate because PDF stores it separately. */
/** What was marked or written on a page. [marked] is the text of the page below the mark. */
class Note(val annot: AnnotInfo, val marked: String) {
    val comment get() = annot.contents.trim()
}

data class AnnotStyle(
    val color: Int = 0xFFE53935.toInt(),
    val fillColor: Int? = null,
    val opacity: Float = 1f,
    val width: Float = 2f,
    val fontSize: Float = 14f,
)

/** What can be changed about it, as it is now. What it lacks is as usual. */
val AnnotInfo.style get() = AnnotStyle(color ?: AnnotStyle().color, fillColor, opacity, borderWidth ?: 1f, fontSize ?: 14f)

enum class FieldKind { TEXT, CHECKBOX, RADIO, COMBO, LIST, SIGNATURE, BUTTON }

data class FormField(
    val page: Int,
    val index: Int,
    val kind: FieldKind,
    val rect: PRect,
    val label: String,
    val value: String,
    val options: List<String>,
    val multiline: Boolean,
    val password: Boolean,
    val maxLength: Int,
    val readOnly: Boolean,
    val signed: Boolean,
)

enum class SignatureState { UNSIGNED, UNCHANGED, CHANGED_AFTER_SIGNING }
data class SignatureInfo(val page: Int, val rect: PRect, val name: String, val state: SignatureState)

data class LayerInfo(val index: Int, val name: String, val visible: Boolean)
data class AttachmentInfo(val key: Int, val name: String, val size: Int)

data class DocumentInfo(
    val title: String,
    val author: String,
    val subject: String,
    val keywords: String,
    val creator: String,
    val producer: String,
    val created: String,
    val modified: String,
    val format: String,
    val encryption: String,
    val pageCount: Int,
    val widthPt: Float,
    val heightPt: Float,
)

/** [MATH] is never chosen by hand: it steps in for signs that the other fonts do not have. */
enum class FontFamily { SANS, SERIF, MONO, MATH }

data class TextStyle(
    val fontName: String,
    val family: FontFamily,
    val bold: Boolean,
    val italic: Boolean,
    val size: Float,
    /** RGB, no alpha. */
    val color: Int,
    /** Whether it is one of the fonts of Office, which are narrower than others. */
    val office: Boolean = false,
)

/** User choices in the text editor. Null keeps what the text already has. */
data class StyleOverride(
    val family: FontFamily? = null,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val size: Float? = null,
    val color: Int? = null,
) {
    val isEmpty get() = family == null && bold == null && italic == null && size == null && color == null
}

data class EditableText(
    val page: Int,
    /** Position of the block and of the line inside it; -1 means the whole paragraph. */
    val block: Int,
    val line: Int,
    val text: String,
    val rect: PRect,
    val style: TextStyle,
    val canEditParagraph: Boolean,
    /** The formulas in [text] in LaTeX, by the letters that stand for them. */
    val formulas: Map<Int, String> = emptyMap(),
)

data class OcrWord(val text: String, val rect: PRect)

/** Supplies the bundled replacement fonts as files MuPDF can read. */
fun interface FontProvider {
    /** @param office whether it should be as wide as the fonts of Office, Calibri and Cambria */
    fun fontPath(family: FontFamily, bold: Boolean, italic: Boolean, office: Boolean): String
}
