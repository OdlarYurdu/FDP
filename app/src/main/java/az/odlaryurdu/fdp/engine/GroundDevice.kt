package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.Shade
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text

/** Draws only the large areas of colour of a page, not what is printed on them. */
internal class GroundDevice(private val to: DrawDevice, private val least: Float) : QuietDevice() {
    override fun fillPath(path: Path, evenOdd: Boolean, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        val b = path.getBounds(FINE, ctm)
        if ((b.x1 - b.x0) * (b.y1 - b.y0) >= least) to.fillPath(path, evenOdd, ctm, cs, color, alpha, cp)
    }
    override fun fillShade(shade: Shade?, ctm: Matrix?, alpha: Float, cp: Int) = to.fillShade(shade, ctm, alpha, cp)
    override fun clipPath(path: Path, evenOdd: Boolean, ctm: Matrix) = to.clipPath(path, evenOdd, ctm)
    override fun clipStrokePath(path: Path, stroke: StrokeState, ctm: Matrix) = to.clipStrokePath(path, stroke, ctm)
    override fun clipText(text: Text?, ctm: Matrix?) = to.clipText(text, ctm)
    override fun clipStrokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?) = to.clipStrokeText(text, stroke, ctm)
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
