package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.Picture
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Picture work for scans and inserted images. All of it is slow: keep it off the main thread. */
object Images {
    private const val MAX_SIDE = 3000

    /** Decodes any format Android knows, upright and at most [maxSide] px long. */
    fun decode(bytes: ByteArray, maxSide: Int = MAX_SIDE): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            // Of a damaged file whatever is left is better than nothing.
            decoder.setOnPartialImageListener { true }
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

    // ---- Whole pages of pictures ----------------------------------------------------------------

    /** How much of a photo goes into a document. */
    enum class Quality(val maxSide: Int, val jpeg: Int) { SMALL(1600, 72), MEDIUM(2500, 86), ORIGINAL(Int.MAX_VALUE, 95) }

    /**
     * A picture for a page of its own. A photo that is small enough goes in as it is, without any loss.
     * @throws IOException when it cannot be read
     */
    fun forPage(bytes: ByteArray, quality: Quality): Picture = try {
        val asIs = Picture.ofJpeg(bytes)?.takeIf { max(it.width, it.height) <= quality.maxSide }
        if (asIs != null && quality == Quality.ORIGINAL) {
            // The parts are all there. This tells whether they are a picture, too.
            decode(bytes, 64)
            asIs
        } else {
            val bitmap = onWhite(decode(bytes, min(quality.maxSide, side(bytes, BIGGEST))))
            val photo = jpeg(bitmap, quality.jpeg)
            // Pictures of a screen and drawings are sharper without loss, and often smaller.
            val exact = if (isLossless(bytes) && bitmap.width * bitmap.height <= EXACT) Picture.ofPixels(pixels(bitmap).data, bitmap.width, bitmap.height) else null
            when {
                exact != null && (quality == Quality.ORIGINAL || exact.data.size <= photo.data.size * 1.3f) -> exact
                asIs != null && asIs.data.size <= photo.data.size * 1.2f -> asIs
                else -> photo
            }
        }
    } catch (e: ImageDecoder.DecodeException) {
        throw IOException("Not a readable image", e)
    }

    fun jpeg(bitmap: Bitmap, quality: Int): Picture = checkNotNull(
        Picture.ofJpeg(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()),
    )

    private const val EXACT = 6_000_000
    /** Pixels of a picture that is written anew. More do not fit into the memory of every phone. */
    private const val BIGGEST = 24_000_000

    /** The longer side when the picture has at most [area] pixels. */
    private fun side(bytes: ByteArray, area: Int): Int {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val k = sqrt(area / (o.outWidth.toDouble() * o.outHeight).coerceAtLeast(1.0))
        return if (o.outWidth <= 0 || k >= 1) Int.MAX_VALUE.takeIf { o.outWidth > 0 } ?: MAX_SIDE else (max(o.outWidth, o.outHeight) * k).toInt()
    }

    private fun isLossless(b: ByteArray) = b.size > 8 && (b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() || b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() || b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte())

    private fun onWhite(b: Bitmap): Bitmap {
        if (!b.hasAlpha()) return b
        val out = createBitmap(b.width, b.height)
        out.eraseColor(android.graphics.Color.WHITE)
        android.graphics.Canvas(out).drawBitmap(b, 0f, 0f, null)
        out.setHasAlpha(false)
        return out
    }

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

    val WHOLE = listOf(PPoint(0f, 0f), PPoint(1f, 0f), PPoint(1f, 1f), PPoint(0f, 1f))

    fun pixels(b: Bitmap) = Pixels(b.width, b.height, IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) })

    fun bitmap(p: Pixels) = createBitmap(p.w, p.h).also { it.setPixels(p.data, 0, p.w, 0, 0, p.w, p.h) }
}
