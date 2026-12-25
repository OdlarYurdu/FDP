package az.odlaryurdu.fdp.scan

import az.odlaryurdu.fdp.reader.Pixels
import kotlin.math.max
import kotlin.math.min

/** Makes a photographed page look as it did when it was printed: white paper and dark letters, without shadows, creases and stains. */
class Cleaner(private val models: Models) {
    /**
     * How bright the clean page is everywhere, from black (0) to white (255), a byte for every pixel.
     * @param tones whether colours and the half-tones of pictures matter; otherwise all that is printed becomes as black as it can
     */
    fun ink(page: Pixels, tones: Boolean, goOn: () -> Unit = {}): ByteArray {
        val out = ByteArray(page.w * page.h)
        val step = TILE - 2 * EDGE
        val tile = FloatArray(TILE * TILE * 3)
        // Tiles overlap, and only their middle is used: at its edge a tile does not see enough of what is around.
        for (ty in 0 until max(1, (page.h + step - 1) / step)) for (tx in 0 until max(1, (page.w + step - 1) / step)) {
            goOn()
            val x0 = tx * step - EDGE
            val y0 = ty * step - EDGE
            for (y in 0 until TILE) {
                val row = mirrored(y0 + y, page.h) * page.w
                for (x in 0 until TILE) {
                    val c = page.data[row + mirrored(x0 + x, page.w)]
                    val i = y * TILE + x
                    tile[i] = (c shr 16 and 0xff) / 255f
                    tile[TILE * TILE + i] = (c shr 8 and 0xff) / 255f
                    tile[2 * TILE * TILE + i] = (c and 0xff) / 255f
                }
            }
            val clean = models.run(if (tones) "clean" else "print", tile, 1, 3, TILE, TILE).data
            for (y in EDGE until TILE - EDGE) {
                val oy = y0 + y
                if (oy >= page.h) break
                for (x in EDGE until min(TILE - EDGE, page.w - x0)) {
                    // What is nearly white or nearly black is meant to be that.
                    out[oy * page.w + x0 + x] = (((clean[y * TILE + x] - BLACK) / (WHITE - BLACK)) * 255 + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return out
    }

    private fun mirrored(i: Int, n: Int): Int {
        if (n == 1) return 0
        val k = Math.floorMod(i, 2 * n - 2)
        return if (k < n) k else 2 * n - 2 - k
    }

    /** Letters that a shadow has left grey become as black as the others. Pictures and faint marks stay as they are. */
    fun even(page: ByteArray, w: Int, h: Int): ByteArray {
        val gw = (w + CELL - 1) / CELL
        val gh = (h + CELL - 1) / CELL
        val dark = FloatArray(gw * gh)
        val white = FloatArray(gw * gh)
        val counts = IntArray(256)
        for (gy in 0 until gh) for (gx in 0 until gw) {
            counts.fill(0)
            for (y in gy * CELL until min(h, (gy + 1) * CELL)) for (x in gx * CELL until min(w, (gx + 1) * CELL)) counts[page[y * w + x].toInt() and 0xff]++
            // A few dark dots do not tell how dark the letters are.
            var left = CELL * CELL / 50
            var v = 0
            while (v < 255 && left >= counts[v]) left -= counts[v++]
            dark[gy * gw + gx] = 1 - v / 255f
            white[gy * gw + gx] = (230..255).sumOf { counts[it] } / counts.sum().toFloat()
        }
        /** The mean of a place and those around it. */
        fun around(value: (Int) -> Float) = FloatArray(gw * gh) { i ->
            var sum = 0f
            for (dy in -1..1) for (dx in -1..1) sum += value((i / gw + dy).coerceIn(0, gh - 1) * gw + (i % gw + dx).coerceIn(0, gw - 1))
            sum / 9
        }
        val squares = around { dark[it] * dark[it] }
        val sums = around { dark[it] }
        val letters = FloatArray(gw * gh) { squares[it] / max(sums[it], 1e-3f) }
        val paper = around { white[it] }
        val out = page.copyOf()
        for (y in 0 until h) {
            val fy = ((y + 0.5f) / CELL - 0.5f).coerceIn(0f, gh - 1f)
            val y0 = fy.toInt()
            val y1 = min(y0 + 1, gh - 1)
            for (x in 0 until w) {
                val light = page[y * w + x].toInt() and 0xff
                if (light == 0 || light == 255) continue
                val fx = ((x + 0.5f) / CELL - 0.5f).coerceIn(0f, gw - 1f)
                val x0 = fx.toInt()
                val x1 = min(x0 + 1, gw - 1)
                fun at(v: FloatArray): Float {
                    val top = v[y0 * gw + x0] + (v[y0 * gw + x1] - v[y0 * gw + x0]) * (fx - x0)
                    val low = v[y1 * gw + x0] + (v[y1 * gw + x1] - v[y1 * gw + x0]) * (fx - x0)
                    return top + (low - top) * (fy - y0)
                }
                val m = at(letters)
                val much = ((m - 0.3f) / 0.2f).coerceIn(0f, 1f) * ((at(paper) - 0.5f) / 0.15f).coerceIn(0f, 1f)
                if (much == 0f) continue
                val darker = 1 + much * ((1 / m).coerceIn(1f, 2.5f) - 1)
                out[y * w + x] = (255 - (255 - light) * darker).toInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /** The clean page in its colours: [ink] tells how dark everything is, the photo which colour it has. */
    fun coloured(page: Pixels, ink: ByteArray): Pixels {
        val paper = paper(page, ink)
        val out = IntArray(page.data.size)
        for (y in 0 until page.h) for (x in 0 until page.w) {
            val i = y * page.w + x
            val light = (ink[i].toInt() and 0xff) / 255f
            if (light >= 0.985f) {
                out[i] = -1
                continue
            }
            val c = page.data[i]
            val r = (c shr 16 and 0xff) / paper.at(0, x, y)
            val g = (c shr 8 and 0xff) / paper.at(1, x, y)
            val b = (c and 0xff) / paper.at(2, x, y)
            val l = 0.3f * r + 0.59f * g + 0.11f * b
            // The colour of the light is gone already. What is left of a tint in black letters is noise.
            val strong = max(r, max(g, b)) - min(r, min(g, b))
            val k = ((strong - 0.06f) / 0.10f).coerceIn(0f, 1f) * 1.15f
            out[i] = rgb((light + (r - l) * k) * 255, (light + (g - l) * k) * 255, (light + (b - l) * k) * 255)
        }
        return Pixels(page.w, page.h, out)
    }

    private class Paper(val cell: Int, val w: Int, val h: Int, val colours: Array<FloatArray>) {
        fun at(channel: Int, x: Int, y: Int): Float {
            val gx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, w - 1f)
            val gy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, h - 1f)
            val x0 = gx.toInt()
            val y0 = gy.toInt()
            val x1 = min(x0 + 1, w - 1)
            val y1 = min(y0 + 1, h - 1)
            val v = colours[channel]
            val top = v[y0 * w + x0] + (v[y0 * w + x1] - v[y0 * w + x0]) * (gx - x0)
            val low = v[y1 * w + x0] + (v[y1 * w + x1] - v[y1 * w + x0]) * (gx - x0)
            return max(20f, top + (low - top) * (gy - y0))
        }
    }

    /** The colour that white paper has all over the photo, taken from where the clean page is white. */
    private fun paper(page: Pixels, ink: ByteArray): Paper {
        val cell = max(8, max(page.w, page.h) / 100)
        val gw = (page.w + cell - 1) / cell
        val gh = (page.h + cell - 1) / cell
        val sum = Array(3) { FloatArray(gw * gh) }
        val count = FloatArray(gw * gh)
        for (y in 0 until page.h) for (x in 0 until page.w) {
            val i = y * page.w + x
            if ((ink[i].toInt() and 0xff) < 250) continue
            val at = y / cell * gw + x / cell
            val c = page.data[i]
            sum[0][at] += (c shr 16 and 0xff).toFloat()
            sum[1][at] += (c shr 8 and 0xff).toFloat()
            sum[2][at] += (c and 0xff).toFloat()
            count[at]++
        }
        // Where there is no white, as in the middle of a picture, the paper around it tells.
        val enough = cell * cell * 0.08f
        var known = BooleanArray(gw * gh) { count[it] >= enough }
        for (i in known.indices) if (known[i]) for (c in 0..2) sum[c][i] /= count[i]
        if (known.none { it }) for (c in 0..2) sum[c].fill(255f).also { known.fill(true) }
        while (known.any { !it }) {
            val next = known.copyOf()
            for (y in 0 until gh) for (x in 0 until gw) {
                if (known[y * gw + x]) continue
                var n = 0
                val s = FloatArray(3)
                for (dy in -1..1) for (dx in -1..1) {
                    val xx = x + dx
                    val yy = y + dy
                    if (xx !in 0 until gw || yy !in 0 until gh || !known[yy * gw + xx]) continue
                    n++
                    for (c in 0..2) s[c] += sum[c][yy * gw + xx]
                }
                if (n == 0) continue
                for (c in 0..2) sum[c][y * gw + x] = s[c] / n
                next[y * gw + x] = true
            }
            known = next
        }
        return Paper(cell, gw, gh, sum)
    }

    companion object {
        private const val TILE = 640
        private const val EDGE = 64

        /** About the height of a letter. */
        private const val CELL = 24
        private const val BLACK = 0.03f
        private const val WHITE = 0.95f
    }
}
