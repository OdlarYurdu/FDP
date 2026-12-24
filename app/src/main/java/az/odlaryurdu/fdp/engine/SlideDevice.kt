package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.Shade
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text
import com.artifex.mupdf.fitz.TextWalker

/**
 * Draws a slide without its text, which is written over the picture in the Word document. Only the words inside [keep], like
 * those of a chart, stay in the picture. The lines and colours of tables, inside [tables], are left out as well.
 */
internal class SlideDevice(private val to: DrawDevice, private val scale: Float, private val keep: List<PRect>, private val tables: List<PRect>) : QuietDevice() {

    private fun List<PRect>.have(x: Float, y: Float) = any { x / scale in it.x0..it.x1 && y / scale in it.y0..it.y1 }

    private fun stays(text: Text?, ctm: Matrix?): Boolean {
        if (text == null || ctm == null || keep.isEmpty()) return false
        var inside = 0
        var all = 0
        text.walk(object : TextWalker {
            override fun showGlyph(font: Font, trm: Matrix, glyph: Int, unicode: Int, wmode: Boolean) {
                all++
                if (keep.have(trm.e * ctm.a + trm.f * ctm.c + ctm.e, trm.e * ctm.b + trm.f * ctm.d + ctm.f)) inside++
            }
        })
        return inside * 2 > all
    }

    private fun ofTable(path: Path, ctm: Matrix): Boolean {
        if (tables.isEmpty()) return false
        val b = path.getBounds(FINE, ctm)
        return tables.any { b.x0 / scale > it.x0 - 3 && b.x1 / scale < it.x1 + 3 && b.y0 / scale > it.y0 - 3 && b.y1 / scale < it.y1 + 3 }
    }

    override fun fillText(text: Text?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (stays(text, ctm)) to.fillText(text, ctm, cs, color, alpha, cp)
    }
    override fun strokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (stays(text, ctm)) to.strokeText(text, stroke, ctm, cs, color, alpha, cp)
    }
    override fun fillPath(path: Path, evenOdd: Boolean, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (!ofTable(path, ctm)) to.fillPath(path, evenOdd, ctm, cs, color, alpha, cp)
    }
    override fun strokePath(path: Path, stroke: StrokeState, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (!ofTable(path, ctm)) to.strokePath(path, stroke, ctm, cs, color, alpha, cp)
    }
    override fun fillShade(shade: Shade?, ctm: Matrix?, alpha: Float, cp: Int) = to.fillShade(shade, ctm, alpha, cp)
    override fun fillImage(image: Image?, ctm: Matrix?, alpha: Float, cp: Int) = to.fillImage(image, ctm, alpha, cp)
    override fun fillImageMask(image: Image?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = to.fillImageMask(image, ctm, cs, color, alpha, cp)
    override fun clipPath(path: Path, evenOdd: Boolean, ctm: Matrix) = to.clipPath(path, evenOdd, ctm)
    override fun clipStrokePath(path: Path, stroke: StrokeState, ctm: Matrix) = to.clipStrokePath(path, stroke, ctm)
    /** Letters filled with a gradient: nothing is seen through letters that are not there. */
    override fun clipText(text: Text?, ctm: Matrix?) = if (stays(text, ctm)) to.clipText(text, ctm) else nothing()
    override fun clipStrokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?) = if (stays(text, ctm)) to.clipStrokeText(text, stroke, ctm) else nothing()
    private fun nothing() {
        val empty = Path()
        to.clipPath(empty, false, Matrix())
        empty.destroy()
    }
    override fun clipImageMask(image: Image?, ctm: Matrix?) = to.clipImageMask(image, ctm)
    override fun popClip() = to.popClip()
    override fun beginMask(area: Rect?, luminosity: Boolean, cs: ColorSpace?, backdrop: FloatArray?, cp: Int) = to.beginMask(area, luminosity, cs, backdrop, cp)
    override fun endMask() = to.endMask()
    override fun beginGroup(area: Rect?, cs: ColorSpace?, isolated: Boolean, knockout: Boolean, blendmode: Int, alpha: Float) = to.beginGroup(area, cs, isolated, knockout, blendmode, alpha)
    override fun endGroup() = to.endGroup()
    override fun beginTile(area: Rect?, view: Rect?, xstep: Float, ystep: Float, ctm: Matrix?, id: Int, docId: Int) = to.beginTile(area, view, xstep, ystep, ctm, id, docId)
    override fun endTile() = to.endTile()

    private companion object {
        /** With a width of 0 the bounds of a path come out too large. */
        val FINE = StrokeState(StrokeState.LINE_CAP_BUTT, StrokeState.LINE_JOIN_MITER, 0.001f, 1f)
    }
}
