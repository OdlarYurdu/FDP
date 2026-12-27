package az.odlaryurdu.fdp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import az.odlaryurdu.fdp.table.Ground
import az.odlaryurdu.fdp.table.Letters
import az.odlaryurdu.fdp.table.Look
import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.table.Route
import az.odlaryurdu.fdp.table.Stroke
import az.odlaryurdu.fdp.table.Styles
import az.odlaryurdu.fdp.table.SvgPen
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws on the screen.
 * @param detail pixels of the screen for one of the drawing: pictures are not read larger than that
 * @param plain whether letters stand beside each other as Word and PowerPoint put them, which move no pairs together
 * @param pictures reads a picture that is drawn so wide and so high
 */
class CanvasPen(private val canvas: Canvas, private val fonts: GridFonts, private val detail: Float, plain: Boolean = false, private val pictures: (ByteArray, Int, Int) -> Bitmap? = ::read) : Pen {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { if (plain) fontFeatureSettings = "'kern' 0, 'liga' 0" }
    private val path = Path()
    /** What the pictures that were drawn take, in bytes. */
    var weight = 0L
        private set

    override fun draw(route: Route, fill: Ground?, line: Stroke?, box: FloatArray?) {
        if (route.size == 0) return
        val path = path(route)
        if (fill != null) {
            this.fill.shader = if (fill.isPlain) null else shader(fill, box ?: route.bounds())
            this.fill.color = if (fill.isPlain) fill.stops[0].second else Styles.BLACK
            canvas.drawPath(path, this.fill)
        }
        if (line != null) {
            this.line.color = line.colour
            this.line.strokeWidth = line.width
            this.line.pathEffect = line.dash?.let { d -> DashPathEffect(FloatArray(d.size) { d[it] * max(line.width, 1f) }, 0f) }
            canvas.drawPath(path, this.line)
        }
    }

    private fun path(route: Route): Path {
        path.rewind()
        path.fillType = if (route.holes) Path.FillType.EVEN_ODD else Path.FillType.WINDING
        route.each { k, p, i -> when (k) {
            'M' -> path.moveTo(p[i], p[i + 1])
            'L' -> path.lineTo(p[i], p[i + 1])
            'C' -> path.cubicTo(p[i], p[i + 1], p[i + 2], p[i + 3], p[i + 4], p[i + 5])
            else -> path.close()
        } }
        return path
    }

    private fun shader(g: Ground, b: FloatArray): Shader {
        val colours = IntArray(g.stops.size) { g.stops[it].second }
        val places = FloatArray(g.stops.size) { g.stops[it].first }
        val cx = (b[0] + b[2]) / 2
        val cy = (b[1] + b[3]) / 2
        val angle = g.angle ?: return RadialGradient(cx, cy, max(max(b[2] - b[0], b[3] - b[1]) * 0.7f, 0.1f), colours, places, Shader.TileMode.CLAMP)
        val (dx, dy) = SvgPen.way(angle, b)
        return LinearGradient(cx - dx, cy - dy, cx + dx, cy + dy, colours, places, Shader.TileMode.CLAMP)
    }

    private fun set(l: Letters) {
        letters.typeface = fonts.of(Look(bold = l.bold, italic = l.italic, font = l.font))
        letters.textSize = l.size * Pen.PX
        letters.isUnderlineText = l.underline
        letters.letterSpacing = l.gap / letters.textSize
        letters.color = l.colour ?: Styles.BLACK
    }

    override fun width(text: String, letters: Letters): Float {
        set(letters)
        // What measures text as a whole rounds up, which leaves gaps where words of two kinds meet.
        return this.letters.getRunAdvance(text, 0, text.length, 0, text.length, false, text.length)
    }

    override fun write(text: String, x: Float, y: Float, letters: Letters, turn: Float) {
        set(letters)
        if (turn == 0f) return canvas.drawText(text, x, y, this.letters)
        canvas.save()
        canvas.rotate(-turn, x, y)
        canvas.drawText(text, x, y, this.letters)
        canvas.restore()
    }

    override fun picture(bytes: ByteArray, left: Float, top: Float, right: Float, bottom: Float, alpha: Float): Boolean {
        val bitmap = pictures(bytes, ((right - left) * detail).toInt(), ((bottom - top) * detail).toInt()) ?: return false
        weight += bitmap.allocationByteCount
        canvas.drawBitmap(bitmap, null, RectF(left, top, right, bottom), if (alpha == 1f) SMOOTH else Paint(SMOOTH).apply { this.alpha = (alpha * 255).roundToInt().coerceIn(0, 255) })
        return true
    }

    override fun at(x: Float, y: Float, w: Float, h: Float, turn: Float, flipX: Boolean, flipY: Boolean, what: () -> Unit) {
        canvas.save()
        canvas.translate(x, y)
        if (turn != 0f) canvas.rotate(turn, w / 2, h / 2)
        if (flipX || flipY) canvas.scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f, w / 2, h / 2)
        what()
        canvas.restore()
    }

    override fun within(left: Float, top: Float, right: Float, bottom: Float, what: () -> Unit) {
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        what()
        canvas.restore()
    }

    override fun through(route: Route, what: () -> Unit) {
        canvas.save()
        canvas.clipPath(path(route))
        what()
        canvas.restore()
    }

    companion object {
        private val SMOOTH = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private const val MOST_SIDE = 3000

        /** The picture, not much larger than [wide] × [high], or null when it is of a kind that Android does not know. */
        fun read(bytes: ByteArray, wide: Int, high: Int): Bitmap? = try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) null else {
                var part = 1
                while (o.outWidth / (part * 2) >= max(wide, 1) && o.outHeight / (part * 2) >= max(high, 1) || max(o.outWidth, o.outHeight) / part > MOST_SIDE) part *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = part })
            }
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}
