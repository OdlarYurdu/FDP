package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text
import com.artifex.mupdf.fitz.TextWalker

/**
 * Listens to a page being drawn and notes which glyph every font uses for which letter. Word and other
 * programs embed fonts without the table that tells this, so the page itself is the only source.
 */
internal class PrintedGlyphs : QuietDevice() {
    private val fonts = HashMap<String, HashMap<Int, Int>>()

    /** Glyphs by letter for the font of that name. Letters drawn in more than one way are left out. */
    fun of(font: String): Map<Int, Int> = fonts[font].orEmpty().filterValues { it != AMBIGUOUS }

    private val walker = object : TextWalker {
        private var last: Triple<HashMap<Int, Int>, Int, Int?>? = null

        override fun showGlyph(font: Font, trm: Matrix, glyph: Int, unicode: Int, wmode: Boolean) {
            if (glyph < 0) {
                // The glyph before stands for several letters, so it tells nothing about its first one.
                last?.let { (glyphs, c, before) -> if (before == null) glyphs.remove(c) else glyphs[c] = before }
                last = null
                return
            }
            last = null
            if (glyph == 0 || unicode <= 32 || unicode == 0xFFFD) return
            val glyphs = fonts.getOrPut(font.name.orEmpty()) { HashMap() }
            val known = glyphs[unicode]
            glyphs[unicode] = if (known == null || known == glyph) glyph else AMBIGUOUS
            last = Triple(glyphs, unicode, known)
        }
    }

    override fun fillText(text: Text?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) { text?.walk(walker) }
    override fun strokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) { text?.walk(walker) }

    private companion object {
        const val AMBIGUOUS = -1
    }
}
