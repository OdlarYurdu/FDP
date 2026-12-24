package az.odlaryurdu.fdp.engine

import az.odlaryurdu.fdp.engine.word.SourceVector
import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.PathWalker
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.Shade
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Listens to a page being drawn and notes its lines, frames and areas. MuPDF's structured text knows them
 * too, but in version 1.28.5 its walker hands Android an invalid boolean for them, which ends the app.
 */
internal class DrawnShapes : QuietDevice() {
    val vectors = ArrayList<SourceVector>()
    /** Areas filled with a gradient; their colour has to be looked up on the drawn page. */
    val shades = ArrayList<PRect>()

    private val clips = ArrayList<PRect?>()
    private var masks = 0
    /** How much a transparent group, and those around it, let through. */
    private val groups = ArrayList<Float>()
    private val clip get() = clips.lastOrNull()

    private fun push(box: PRect?) {
        val old = clip
        clips += if (box == null) old else if (old == null) box else PRect(max(box.x0, old.x0), max(box.y0, old.y0), max(max(box.x0, old.x0), min(box.x1, old.x1)), max(max(box.y0, old.y0), min(box.y1, old.y1)))
    }

    private fun visible(box: PRect): PRect? {
        val c = clip ?: return box
        val r = PRect(max(box.x0, c.x0), max(box.y0, c.y0), min(box.x1, c.x1), min(box.y1, c.y1))
        return r.takeIf { it.x1 >= it.x0 && it.y1 >= it.y0 && (it.width > 0.01f || it.height > 0.01f) }
    }

    private fun add(box: PRect, color: Int, stroked: Boolean, rectangle: Boolean, frame: PRect? = null) {
        visible(box)?.let { vectors += SourceVector(it, color, stroked, rectangle, frame = frame) }
    }

    /** Pictures that are cut off, with the part of them that is seen. */
    val cropped = ArrayList<Pair<PRect, PRect>>()

    override fun fillImage(image: Image?, ctm: Matrix?, alpha: Float, cp: Int) {
        val box = areaOf(ctm ?: return)
        val seen = visible(box) ?: PRect(box.x0, box.y0, box.x0, box.y0)
        if (seen.width < box.width - 2 || seen.height < box.height - 2) cropped += box to seen
    }

    private fun areaOf(m: Matrix) = PRect.bounding(listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).map { (u, v) -> PPoint(u * m.a + v * m.c + m.e, u * m.b + v * m.d + m.f) })

    // ---- Paths --------------------------------------------------------------------------------

    private class Piece(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val box: PRect, val curved: Boolean) {
        val level get() = !curved && (abs(x0 - x1) < 0.05f || abs(y0 - y1) < 0.05f)
    }

    /** The path in page coordinates, cut into its closed or open figures. */
    private fun figures(path: Path, m: Matrix, close: Boolean): List<List<Piece>> {
        val all = ArrayList<ArrayList<Piece>>()
        fun x(px: Float, py: Float) = px * m.a + py * m.c + m.e
        fun y(px: Float, py: Float) = px * m.b + py * m.d + m.f
        val walker = object : PathWalker {
            private var startX = 0f
            private var startY = 0f
            private var atX = 0f
            private var atY = 0f

            private fun to(nx: Float, ny: Float, curve: FloatArray = floatArrayOf()) {
                if (all.isEmpty()) all += ArrayList<Piece>()
                val xs = floatArrayOf(atX, nx) + curve.filterIndexed { i, _ -> i % 2 == 0 }
                val ys = floatArrayOf(atY, ny) + curve.filterIndexed { i, _ -> i % 2 == 1 }
                all.last() += Piece(atX, atY, nx, ny, PRect(xs.min(), ys.min(), xs.max(), ys.max()), curve.isNotEmpty())
                atX = nx
                atY = ny
            }

            /** A filled figure ends where it began, whether the file says so or not. */
            fun end() { if (close && all.isNotEmpty() && all.last().isNotEmpty()) closePath() }

            override fun moveTo(x: Float, y: Float) {
                end()
                all += ArrayList<Piece>()
                atX = x(x, y)
                atY = y(x, y)
                startX = atX
                startY = atY
            }
            override fun lineTo(x: Float, y: Float) = to(x(x, y), y(x, y))
            override fun curveTo(cx1: Float, cy1: Float, cx2: Float, cy2: Float, ex: Float, ey: Float) =
                to(x(ex, ey), y(ex, ey), floatArrayOf(x(cx1, cy1), y(cx1, cy1), x(cx2, cy2), y(cx2, cy2)))
            override fun closePath() {
                if (abs(atX - startX) > 0.01f || abs(atY - startY) > 0.01f) to(startX, startY)
            }
        }
        path.walk(walker)
        walker.end()
        return all.filter { it.isNotEmpty() }
    }

    /** Whether a figure is a rectangle but for its round corners. */
    private fun isFrame(figure: List<Piece>, box: PRect): Boolean {
        val most = min(box.width, box.height) * 0.4f
        return figure.size in 5..13 && figure.count { it.curved } in 1..8 && figure.all { p ->
            if (p.curved) p.box.width < most && p.box.height < most && (p.box.x0 - box.x0 < most * 0.1f || box.x1 - p.box.x1 < most * 0.1f) && (p.box.y0 - box.y0 < most * 0.1f || box.y1 - p.box.y1 < most * 0.1f)
            else abs(p.x0 - p.x1) < 0.05f && min(abs(p.x0 - box.x0), abs(p.x0 - box.x1)) < 0.1f || abs(p.y0 - p.y1) < 0.05f && min(abs(p.y0 - box.y0), abs(p.y0 - box.y1)) < 0.1f
        }
    }

    override fun fillPath(path: Path, evenOdd: Boolean, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (masks > 0 || alpha < 0.02f) return
        val pure = colorOf(cs, color)
        for (figure in figures(path, ctm, close = true)) {
            val box = figure.map { it.box }.reduce(PRect::union)
            val rgb = (alpha * (groups.lastOrNull() ?: 1f)).let { a -> if (a > 0.98f) pure else over(pure, a, box) }
            // All corners of a rectangle are corners of the box around it.
            val rectangle = figure.all { p -> p.level && (abs(p.x1 - box.x0) < 0.05f || abs(p.x1 - box.x1) < 0.05f) && (abs(p.y1 - box.y0) < 0.05f || abs(p.y1 - box.y1) < 0.05f) }
            add(box, rgb, stroked = false, rectangle = rectangle, frame = if (!rectangle && isFrame(figure, box)) box else null)
        }
    }

    /** What is seen where a colour lets the one below shine through. */
    private fun over(color: Int, alpha: Float, box: PRect): Int {
        val below = vectors.lastOrNull { !it.stroked && it.rectangle && it.box.x0 <= box.centerX && it.box.x1 >= box.centerX && it.box.y0 <= box.centerY && it.box.y1 >= box.centerY }?.color ?: 0xFFFFFF
        return listOf(16, 8, 0).fold(0) { sum, k -> sum or (((color shr k and 255) * alpha + (below shr k and 255) * (1 - alpha) + 0.5f).toInt().coerceIn(0, 255) shl k) }
    }

    override fun strokePath(path: Path, stroke: StrokeState, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (masks > 0 || alpha < 0.02f) return
        val rgb = colorOf(cs, color)
        val half = max(0.2f, stroke.lineWidth * sqrt(abs(ctm.a * ctm.d - ctm.b * ctm.c))) / 2
        for (figure in figures(path, ctm, close = false)) {
            val box = figure.map { it.box }.reduce(PRect::union)
            val frame = if (figure.any { it.curved } && isFrame(figure, box)) box else null
            for (p in figure) {
                val upright = abs(p.x0 - p.x1) < abs(p.y0 - p.y1)
                add(if (!p.level) p.box.inset(-half) else if (upright) PRect(p.box.x0 - half, p.box.y0, p.box.x1 + half, p.box.y1) else PRect(p.box.x0, p.box.y0 - half, p.box.x1, p.box.y1 + half), rgb, stroked = true, rectangle = p.level, frame = frame)
            }
        }
    }

    override fun fillShade(shade: Shade?, ctm: Matrix?, alpha: Float, cp: Int) {
        if (masks == 0 && alpha > 0.02f) clip?.let { shades += it }
    }

    /** Some programs print a line as a picture of nothing but ink that is stretched to its length. */
    override fun fillImageMask(image: Image?, ctm: Matrix?, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (masks > 0 || alpha < 0.02f || ctm == null || image == null || image.width.toLong() * image.height > SMALL) return
        val box = areaOf(ctm)
        if (min(box.width, box.height) < LINE && max(box.width, box.height) > min(box.width, box.height) * 3) add(box, colorOf(cs, color), stroked = false, rectangle = true)
    }

    /** MuPDF itself translates the colour, whatever ink or profile it is meant for. */
    private fun colorOf(cs: ColorSpace?, color: FloatArray?): Int {
        if (cs == null || color == null || color.isEmpty()) return 0
        fun byte(v: Float) = (v * 255 + 0.5f).toInt().coerceIn(0, 255)
        if (cs === ColorSpace.DeviceGray) return byte(color[0]) * 0x010101
        if (cs === ColorSpace.DeviceRGB && color.size >= 3) return (byte(color[0]) shl 16) or (byte(color[1]) shl 8) or byte(color[2])
        val pix = Pixmap(ColorSpace.DeviceRGB, 0, 0, 1, 1)
        val area = Path().apply { moveTo(-1f, -1f); lineTo(2f, -1f); lineTo(2f, 2f); lineTo(-1f, 2f); closePath() }
        return try {
            pix.clear(255)
            val device = DrawDevice(pix)
            device.fillPath(area, false, Matrix(), cs, color, 1f, 0)
            device.close()
            device.destroy()
            pix.samples.let { s -> ((s[0].toInt() and 255) shl 16) or ((s[1].toInt() and 255) shl 8) or (s[2].toInt() and 255) }
        } finally {
            area.destroy()
            pix.destroy()
        }
    }

    // ---- What hides parts of the page ---------------------------------------------------------

    override fun clipPath(path: Path, evenOdd: Boolean, ctm: Matrix) = 
        push(figures(path, ctm, close = true).flatten().map { it.box }.reduceOrNull(PRect::union) ?: PRect(0f, 0f, 0f, 0f))
    override fun clipStrokePath(path: Path, stroke: StrokeState, ctm: Matrix) = push(path.getBounds(stroke, ctm).toPRect())
    override fun clipText(text: Text?, ctm: Matrix?) = push(null)
    override fun clipStrokeText(text: Text?, stroke: StrokeState?, ctm: Matrix?) = push(null)
    override fun clipImageMask(image: Image?, ctm: Matrix?) = push(null)
    override fun beginGroup(area: Rect?, cs: ColorSpace?, isolated: Boolean, knockout: Boolean, blendmode: Int, alpha: Float) { groups += alpha * (groups.lastOrNull() ?: 1f) }
    override fun endGroup() { groups.removeLastOrNull() }
    override fun popClip() { clips.removeLastOrNull() }
    override fun beginMask(area: Rect?, luminosity: Boolean, cs: ColorSpace?, backdrop: FloatArray?, cp: Int) {
        push(null)
        masks++
    }
    override fun endMask() { masks = max(0, masks - 1) }

    private companion object {
        /** The thickest line and the most dots that the picture of a line has. */
        const val LINE = 2f
        const val SMALL = 4096
    }
}
