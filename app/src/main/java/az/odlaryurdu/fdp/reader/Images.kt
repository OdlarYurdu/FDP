package az.odlaryurdu.fdp.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import az.odlaryurdu.fdp.engine.PPoint
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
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
            if (k < 1f) decoder.setTargetSize((info.size.width * k).roundToInt().coerceAtLeast(1), (info.size.height * k).roundToInt().coerceAtLeast(1))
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

    fun encode(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().also {
        val transparent = bitmap.hasAlpha() && hasClearPixels(bitmap)
        if (transparent) bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) else bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it)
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

    /**
     * Corners of the sheet of paper in the picture (top left, top right, bottom right, bottom left),
     * as fractions of its size. The whole picture when no clear sheet is found.
     */
    fun findPaper(source: Bitmap): List<PPoint> {
        val k = 240f / max(source.width, source.height)
        val w = (source.width * k).roundToInt().coerceAtLeast(8)
        val h = (source.height * k).roundToInt().coerceAtLeast(8)
        val px = IntArray(w * h)
        source.scale(w, h).getPixels(px, 0, w, 0, 0, w, h)
        return findPaper(IntArray(w * h) { luma(px[it]) }, w, h) ?: WHOLE
    }

    val WHOLE = listOf(PPoint(0f, 0f), PPoint(1f, 0f), PPoint(1f, 1f), PPoint(0f, 1f))

    /** Paper is the largest bright area. Its corners are the points furthest out along the diagonals. */
    internal fun findPaper(luma: IntArray, w: Int, h: Int): List<PPoint>? {
        val threshold = otsu(luma)
        val seen = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var best = IntArray(0)
        for (start in luma.indices) {
            if (seen[start] || luma[start] <= threshold) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                fun visit(j: Int) {
                    if (!seen[j] && luma[j] > threshold) {
                        seen[j] = true
                        queue[tail++] = j
                    }
                }
                if (x > 0) visit(i - 1)
                if (x < w - 1) visit(i + 1)
                if (i >= w) visit(i - w)
                if (i < w * (h - 1)) visit(i + w)
            }
            if (tail > best.size) best = queue.copyOf(tail)
        }
        if (best.size < w * h * 0.15f) return null
        fun corner(score: (Int, Int) -> Int) = best.maxBy { score(it % w, it / w) }.let { PPoint((it % w + 0.5f) / w, (it / w + 0.5f) / h) }
        val quad = listOf(corner { x, y -> -x - y }, corner { x, y -> x - y }, corner { x, y -> x + y }, corner { x, y -> y - x })
        // The four corners must enclose about as much as the bright area has, else it is not a sheet.
        val area = abs(quad.indices.sumOf { i ->
            val a = quad[i]
            val b = quad[(i + 1) % 4]
            (a.x * b.y - b.x * a.y).toDouble()
        }) / 2 * w * h
        return quad.takeIf { best.size / area in 0.75..1.25 }
    }

    private fun otsu(luma: IntArray): Int {
        val hist = IntArray(256)
        luma.forEach { hist[it]++ }
        val sum = hist.indices.sumOf { it.toDouble() * hist[it] }
        var below = 0
        var sumBelow = 0.0
        var best = 0.0
        var threshold = 128
        for (t in 0..255) {
            below += hist[t]
            val above = luma.size - below
            if (below == 0 || above == 0) continue
            sumBelow += t.toDouble() * hist[t]
            val d = sumBelow / below - (sum - sumBelow) / above
            val between = below.toDouble() * above * d * d
            if (between > best) {
                best = between
                threshold = t
            }
        }
        return threshold
    }

    /** Cuts out the quadrilateral [corners] (fractions) and straightens it into a rectangle. */
    fun straighten(source: Bitmap, corners: List<PPoint>): Bitmap {
        if (corners == WHOLE) return source
        val p = corners.map { PPoint(it.x * source.width, it.y * source.height) }
        fun side(a: Int, b: Int) = hypot(p[a].x - p[b].x, p[a].y - p[b].y)
        val w = max(side(0, 1), side(3, 2)).roundToInt().coerceIn(16, MAX_SIDE)
        val h = max(side(0, 3), side(1, 2)).roundToInt().coerceIn(16, MAX_SIDE)
        val m = Matrix()
        m.setPolyToPoly(
            floatArrayOf(p[0].x, p[0].y, p[1].x, p[1].y, p[2].x, p[2].y, p[3].x, p[3].y), 0,
            floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat()), 0, 4,
        )
        val out = createBitmap(w, h)
        out.eraseColor(android.graphics.Color.WHITE)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
        android.graphics.Canvas(out).drawBitmap(source, m, paint)
        return out
    }

    /** Evens out shadows by comparing every pixel with the paper colour around it. */
    fun enhance(source: Bitmap, filter: Filter): Bitmap {
        if (filter == Filter.ORIGINAL) return source
        val w = source.width
        val h = source.height
        val px = IntArray(w * h)
        source.getPixels(px, 0, w, 0, 0, w, h)
        if (filter == Filter.GRAY) {
            for (i in px.indices) px[i] = luma(px[i]).let { gray(it) }
        } else {
            val paper = paperBrightness(px, w, h)
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val c = px[i]
                val white = paper.at(x, y).coerceAtLeast(40f)
                px[i] = if (filter == Filter.BLACK_WHITE) {
                    gray(((luma(c) / white - 0.62f) / 0.16f * 255f).roundToInt().coerceIn(0, 255))
                } else {
                    fun channel(shift: Int): Int {
                        val v = (c shr shift and 0xFF) / white
                        // Paper becomes white, ink a little darker, colours stay.
                        return ((v - 0.12f) / 0.78f * 255f).roundToInt().coerceIn(0, 255)
                    }
                    (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
                }
            }
        }
        return createBitmap(w, h).also { it.setPixels(px, 0, w, 0, 0, w, h) }
    }

    /** Local brightness of the paper on a coarse grid, read with linear interpolation. */
    private class PaperMap(val cells: FloatArray, val gw: Int, val gh: Int, val cell: Int) {
        fun at(x: Int, y: Int): Float {
            val gx = ((x.toFloat() / cell) - 0.5f).coerceIn(0f, gw - 1f)
            val gy = ((y.toFloat() / cell) - 0.5f).coerceIn(0f, gh - 1f)
            val x0 = gx.toInt()
            val y0 = gy.toInt()
            val x1 = (x0 + 1).coerceAtMost(gw - 1)
            val y1 = (y0 + 1).coerceAtMost(gh - 1)
            val fx = gx - x0
            val fy = gy - y0
            val top = cells[y0 * gw + x0] * (1 - fx) + cells[y0 * gw + x1] * fx
            val bottom = cells[y1 * gw + x0] * (1 - fx) + cells[y1 * gw + x1] * fx
            return top * (1 - fy) + bottom * fy
        }
    }

    private fun paperBrightness(px: IntArray, w: Int, h: Int): PaperMap {
        val cell = (max(w, h) / 48).coerceAtLeast(8)
        val gw = (w + cell - 1) / cell
        val gh = (h + cell - 1) / cell
        val cells = FloatArray(gw * gh)
        val hist = IntArray(256)
        for (gy in 0 until gh) for (gx in 0 until gw) {
            hist.fill(0)
            var n = 0
            for (y in gy * cell until minOf((gy + 1) * cell, h) step 2) for (x in gx * cell until minOf((gx + 1) * cell, w) step 2) {
                hist[luma(px[y * w + x])]++
                n++
            }
            // The brightest tenth of a cell is paper, unless all of it is ink.
            var left = n / 10
            var v = 255
            while (v > 0 && left >= hist[v]) left -= hist[v--]
            cells[gy * gw + gx] = v.toFloat()
        }
        // Dark cells inside pictures or thick letters take the brightness of their neighbours.
        val grown = FloatArray(cells.size)
        for (y in 0 until gh) for (x in 0 until gw) {
            var m = 0f
            for (dy in -2..2) for (dx in -2..2) {
                if (x + dx in 0 until gw && y + dy in 0 until gh) m = max(m, cells[(y + dy) * gw + x + dx])
            }
            grown[y * gw + x] = max(cells[y * gw + x], m * 0.8f)
        }
        return PaperMap(grown, gw, gh, cell)
    }

    private fun luma(c: Int) = ((c shr 16 and 0xFF) * 54 + (c shr 8 and 0xFF) * 183 + (c and 0xFF) * 19) shr 8
    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
}
