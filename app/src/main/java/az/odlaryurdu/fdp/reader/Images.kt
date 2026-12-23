package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.Build
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import az.odlaryurdu.fdp.engine.PPoint
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Picture work for scans and inserted images. All of it is slow: keep it off the main thread. */
object Images {
    private const val MAX_SIDE = 3000

    /** Decodes any format Android knows, upright and at most [maxSide] px long. */
    fun decode(bytes: ByteArray, maxSide: Int = MAX_SIDE): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            val k = maxSide.toFloat() / max(info.size.width, info.size.height)
            // Cameras store wide colours; not every PDF reader would show them right.
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            if (k < 1f) decoder.setTargetSize((info.size.width * k).roundToInt().coerceAtLeast(1), (info.size.height * k).roundToInt().coerceAtLeast(1))
        }.let { b ->
            // An HDR layer would be written into the JPEG as a second picture, which confuses PDF readers.
            if (Build.VERSION.SDK_INT >= 34) b.gainmap = null
            if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, true)
        }

    /** JPEG or PNG bytes MuPDF can embed, with camera rotation already applied. */
    fun forPdf(bytes: ByteArray): ByteArray {
        val bitmap = try {
            decode(bytes)
        } catch (e: ImageDecoder.DecodeException) {
            throw IOException("Not a readable image", e)
        }
        return encode(bitmap)
    }

    fun encode(bitmap: Bitmap, quality: Int = 90): ByteArray = ByteArrayOutputStream().also {
        val transparent = bitmap.hasAlpha() && hasClearPixels(bitmap)
        if (transparent) bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) else bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it)
    }.toByteArray()

    fun isImage(bytes: ByteArray): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return o.outWidth > 0
    }

    private fun hasClearPixels(b: Bitmap): Boolean {
        val small = b.scale(64, 64)
        val px = IntArray(64 * 64)
        small.getPixels(px, 0, 64, 0, 0, 64, 64)
        return px.any { it ushr 24 < 250 }
    }

    // ---- Scanning -----------------------------------------------------------------------------

    enum class Filter { ORIGINAL, DOCUMENT, GRAY, BLACK_WHITE }

    val WHOLE = listOf(PPoint(0f, 0f), PPoint(1f, 0f), PPoint(1f, 1f), PPoint(0f, 1f))

    /** Corners of the sheet of paper in the picture as fractions; the [WHOLE] picture when no clear sheet is found. */
    fun findPaper(source: Bitmap): List<PPoint> = ScanMath.findPaper(pixels(shrink(source, 320))) ?: WHOLE

    fun looksLikeDocument(source: Bitmap) = ScanMath.looksLikeDocument(pixels(shrink(source, 1000)))

    /** Halves the picture until it is small, so that every pixel counts and noise averages out. */
    private fun shrink(source: Bitmap, maxSide: Int): Bitmap {
        var b = source
        while (max(b.width, b.height) >= maxSide * 2) b = b.scale((b.width / 2).coerceAtLeast(1), (b.height / 2).coerceAtLeast(1))
        val k = maxSide.toFloat() / max(b.width, b.height)
        return if (k >= 1f) b else b.scale((b.width * k).roundToInt().coerceAtLeast(1), (b.height * k).roundToInt().coerceAtLeast(1))
    }

    private fun pixels(b: Bitmap) = Pixels(b.width, b.height, IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) })

    /** Cuts out the quadrilateral [corners] (fractions) and straightens it into a rectangle with the proportions of the sheet. */
    fun straighten(source: Bitmap, corners: List<PPoint>): Bitmap {
        if (corners == WHOLE) return source
        val p = corners.map { PPoint(it.x * source.width, it.y * source.height) }
        fun side(a: Int, b: Int) = hypot(p[a].x - p[b].x, p[a].y - p[b].y)
        var w = max(side(0, 1), side(3, 2)).coerceAtLeast(16f)
        var h = max(side(0, 3), side(1, 2)).coerceAtLeast(16f)
        val aspect = ScanMath.aspect(p, source.width, source.height)
        if (w / h < aspect) w = h * aspect else h = w / aspect
        val k = min(1f, MAX_SIDE / max(w, h))
        val outW = (w * k).roundToInt().coerceAtLeast(16)
        val outH = (h * k).roundToInt().coerceAtLeast(16)
        val m = Matrix()
        m.setPolyToPoly(
            floatArrayOf(p[0].x, p[0].y, p[1].x, p[1].y, p[2].x, p[2].y, p[3].x, p[3].y), 0,
            floatArrayOf(0f, 0f, outW.toFloat(), 0f, outW.toFloat(), outH.toFloat(), 0f, outH.toFloat()), 0, 4,
        )
        val out = createBitmap(outW, outH)
        out.eraseColor(android.graphics.Color.WHITE)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
        android.graphics.Canvas(out).drawBitmap(source, m, paint)
        return out
    }

    fun enhance(source: Bitmap, filter: Filter): Bitmap {
        val p = when (filter) {
            Filter.ORIGINAL -> return source
            Filter.DOCUMENT -> ScanMath.clean(pixels(source))
            Filter.GRAY -> ScanMath.gray(pixels(source))
            Filter.BLACK_WHITE -> ScanMath.blackAndWhite(pixels(source))
        }
        return createBitmap(p.w, p.h).also { it.setPixels(p.data, 0, p.w, 0, 0, p.w, p.h) }
    }
}
