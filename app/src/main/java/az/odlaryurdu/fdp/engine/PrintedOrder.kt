package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text
import com.artifex.mupdf.fitz.TextWalker

/** Notes where every glyph of a page begins, in the order in which the page draws them. */
internal class PrintedOrder : QuietDevice() {
    val origins = ArrayList<PPoint>()

    private fun note(text: Text?, ctm: Matrix?) {
        text?.walk(object : TextWalker {
            override fun showGlyph(font: Font, trm: Matrix, glyph: Int, unicode: Int, wmode: Boolean) {
                // Without a glyph this is another letter of the one before.
                if (glyph >= 0) origins += if (ctm == null) PPoint(trm.e, trm.f) else PPoint(trm.e * ctm.a + trm.f * ctm.c + ctm.e, trm.e * ctm.b + trm.f * ctm.d + ctm.f)
            }
        })
    }

    override fun fillText(text: Text?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = note(text, ctm)
    override fun strokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = note(text, ctm)
    override fun clipText(text: Text?, ctm: Matrix?) = note(text, ctm)
    override fun clipStrokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?) = note(text, ctm)
    override fun ignoreText(text: Text?, ctm: Matrix?) = note(text, ctm)
}
