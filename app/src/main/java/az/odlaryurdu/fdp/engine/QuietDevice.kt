package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DefaultColorSpaces
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.Shade
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text

/** Listens to a page being drawn and does nothing; subclasses pick what they want to hear. */
internal abstract class QuietDevice : Device() {
    override fun fillPath(path: Path, evenOdd: Boolean, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = Unit
    override fun strokePath(path: Path, stroke: StrokeState, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = Unit
    override fun fillShade(shade: Shade?, ctm: Matrix?, alpha: Float, cp: Int) = Unit
    override fun clipPath(path: Path, evenOdd: Boolean, ctm: Matrix) = Unit
    override fun clipStrokePath(path: Path, stroke: StrokeState, ctm: Matrix) = Unit
    override fun clipText(text: Text?, ctm: Matrix?) = Unit
    override fun clipStrokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?) = Unit
    override fun clipImageMask(image: Image?, ctm: Matrix?) = Unit
    override fun popClip() = Unit
    override fun beginMask(area: Rect?, luminosity: Boolean, cs: ColorSpace?, backdrop: FloatArray?, cp: Int) = Unit
    override fun endMask() = Unit
    override fun close() = Unit
    override fun fillText(text: Text?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = Unit
    override fun strokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = Unit
    override fun ignoreText(text: Text?, ctm: Matrix?) = Unit
    override fun fillImage(image: Image?, ctm: Matrix?, alpha: Float, cp: Int) = Unit
    override fun fillImageMask(image: Image?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) = Unit
    override fun beginGroup(area: Rect?, cs: ColorSpace?, isolated: Boolean, knockout: Boolean, blendmode: Int, alpha: Float) = Unit
    override fun endGroup() = Unit
    override fun beginTile(area: Rect?, view: Rect?, xstep: Float, ystep: Float, ctm: Matrix?, id: Int, docId: Int) = 0
    override fun endTile() = Unit
    override fun renderFlags(set: Int, clear: Int) = Unit
    override fun setDefaultColorSpaces(dcs: DefaultColorSpaces?) = Unit
    override fun beginLayer(name: String?) = Unit
    override fun endLayer() = Unit
    override fun beginStructure(standard: Int, raw: String?, index: Int) = Unit
    override fun endStructure() = Unit
    override fun beginMetatext(meta: Int, metaText: String?) = Unit
    override fun endMetatext() = Unit
}
