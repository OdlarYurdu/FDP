package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.AnnotStyle

/** What a finger on the page does. */
enum class Tool(val kind: AnnotKind? = null, val defaultStyle: AnnotStyle = AnnotStyle()) {
    VIEW,
    HIGHLIGHT(AnnotKind.HIGHLIGHT, AnnotStyle(0xFFFFD54F.toInt())),
    UNDERLINE(AnnotKind.UNDERLINE, AnnotStyle(0xFF1E88E5.toInt())),
    SQUIGGLY(AnnotKind.SQUIGGLY, AnnotStyle(0xFFE53935.toInt())),
    STRIKEOUT(AnnotKind.STRIKEOUT, AnnotStyle(0xFFE53935.toInt())),
    INK(AnnotKind.INK, AnnotStyle(0xFF1E88E5.toInt(), width = 2f)),
    ERASER,
    TEXT(AnnotKind.FREE_TEXT, AnnotStyle(0xFF212121.toInt(), fontSize = 14f)),
    NOTE(AnnotKind.TEXT, AnnotStyle(0xFFFFB300.toInt())),
    LINE(AnnotKind.LINE, AnnotStyle(0xFFE53935.toInt())),
    ARROW(AnnotKind.LINE, AnnotStyle(0xFFE53935.toInt())),
    RECTANGLE(AnnotKind.SQUARE, AnnotStyle(0xFFE53935.toInt())),
    ELLIPSE(AnnotKind.CIRCLE, AnnotStyle(0xFFE53935.toInt())),
    POLYGON(AnnotKind.POLYGON, AnnotStyle(0xFF43A047.toInt())),
    STAMP(AnnotKind.STAMP),
    REDACT(AnnotKind.REDACT, AnnotStyle(0xFF000000.toInt())),

    /** Changes text that is printed on the page. */
    EDIT_TEXT,

    /** Copies a rectangle of the page as an image. */
    AREA;

    /** Whether its eraser can also take a part of what it has made. */
    val canBeCut get() = this == ERASER || this == INK || kind?.isTextMarkup == true
    val marksText get() = kind?.isTextMarkup == true || this == REDACT
    val dragsShape get() = this == LINE || this == ARROW || this == RECTANGLE || this == ELLIPSE || this == AREA
    val hasColor get() = kind != null && this != STAMP && this != REDACT
    val hasWidth get() = this == INK || this == LINE || this == ARROW || this == RECTANGLE || this == ELLIPSE || this == POLYGON
    val hasFill get() = this == RECTANGLE || this == ELLIPSE || this == POLYGON
}

/** Names from the PDF standard, understood by every reader. Same set as in Okular. */
val STAMP_NAMES = listOf(
    "Approved", "NotApproved", "Draft", "Final", "Confidential", "TopSecret", "ForComment", "ForPublicRelease",
    "NotForPublicRelease", "AsIs", "Departmental", "Experimental", "Expired", "Sold",
)
