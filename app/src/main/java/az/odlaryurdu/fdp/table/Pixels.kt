package az.odlaryurdu.fdp.table

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** A picture made of dots, as ARGB from the upper left on. */
class Pixels(val width: Int, val height: Int, val colours: IntArray) {
    /** The colour of all dots together. */
    fun mean(): Int {
        var r = 0L; var g = 0L; var b = 0L
        for (c in colours) { r += c shr 16 and 0xFF; g += c shr 8 and 0xFF; b += c and 0xFF }
        val n = colours.size.coerceAtLeast(1)
        return Styles.BLACK or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    }

    /** As a file that everything can show. */
    fun png(): ByteArray {
        val out = ByteArrayOutputStream()
        val to = DataOutputStream(out)
        to.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 13, 10, 26, 10))
        fun chunk(name: String, data: ByteArray) {
            val whole = name.toByteArray(Charsets.US_ASCII) + data
            to.writeInt(data.size)
            to.write(whole)
            to.writeInt(CRC32().apply { update(whole) }.value.toInt())
        }
        val head = ByteArrayOutputStream()
        DataOutputStream(head).run { writeInt(width); writeInt(height); write(byteArrayOf(8, 6, 0, 0, 0)) }
        chunk("IHDR", head.toByteArray())
        val data = ByteArrayOutputStream()
        val fast = Deflater(Deflater.BEST_SPEED)
        DeflaterOutputStream(data, fast).use { d ->
            val line = ByteArray(1 + 4 * width)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val c = colours[y * width + x]
                    line[1 + 4 * x] = (c shr 16).toByte(); line[2 + 4 * x] = (c shr 8).toByte(); line[3 + 4 * x] = c.toByte(); line[4 + 4 * x] = (c ushr 24).toByte()
                }
                d.write(line)
            }
        }
        fast.end()
        chunk("IDAT", data.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    companion object {
        /**
         * Reads a bitmap of Windows without the beginning of its file.
         * @param data where the dots are, or -1 when they follow the head
         * @param part left, top, width and height of what is wanted
         * @param most dots; null is given back for more
         */
        fun read(b: ByteArray, head: Int, data: Int, alpha: Boolean, part: IntArray?, most: Long): Pixels? {
            fun u8(at: Int) = if (at in b.indices) b[at].toInt() and 0xFF else 0
            fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
            fun i32(at: Int) = u16(at) or (u16(at + 2) shl 16)
            val size = i32(head)
            val old = size == 12
            if (size !in 12..200) return null
            val wide = if (old) u16(head + 4) else i32(head + 4)
            val tall = if (old) u16(head + 6) else i32(head + 8)
            val high = kotlin.math.abs(tall)
            val bits = u16(head + if (old) 10 else 14)
            val packed = if (old) 0 else i32(head + 16)
            if (wide !in 1..30_000 || high !in 1..30_000 || bits !in intArrayOf(1, 4, 8, 16, 24, 32) || packed !in 0..3) return null
            var masks = intArrayOf(0x7C00, 0x3E0, 0x1F)
            var at = head + size
            if (packed == 3) { masks = IntArray(3) { i32(head + 40 + 4 * it) }; if (size == 40) at += 12 } else if (bits == 32) masks = intArrayOf(0xFF0000, 0xFF00, 0xFF)
            val count = if (bits > 8) 0 else (if (old) 0 else i32(head + 32)).let { if (it in 1..(1 shl bits)) it else 1 shl bits }
            val step = if (old) 3 else 4
            val table = IntArray(1 shl minOf(bits, 8)) { i -> if (i < count) Styles.BLACK or (u8(at + step * i + 2) shl 16) or (u8(at + step * i + 1) shl 8) or u8(at + step * i) else Styles.BLACK }
            val from = if (data >= 0) data else at + step * count
            val l = (part?.get(0) ?: 0).coerceIn(0, wide - 1)
            val t = (part?.get(1) ?: 0).coerceIn(0, high - 1)
            val w = (part?.get(2) ?: wide).let { if (it <= 0) wide else it }.coerceAtMost(wide - l)
            val h = (part?.get(3) ?: high).let { if (it <= 0) high else it }.coerceAtMost(high - t)
            if (w.toLong() * h > most) return null
            val row = (wide.toLong() * bits + 31) / 32 * 4
            // Of a file that ends too early, what is there.
            val flat = if (packed == 1 || packed == 2) { if (wide.toLong() * high > most) return null else unpacked(b, from, wide, high, bits == 4) } else null
            fun shift(m: Int) = Integer.numberOfTrailingZeros(m).coerceAtMost(31)
            fun one(v: Int, m: Int): Int { if (m == 0) return 0; val top = m ushr shift(m); return ((v and m) ushr shift(m)) * 255 / top.coerceAtLeast(1) }
            val out = IntArray(w * h)
            for (y in 0 until h) {
                val line = if (tall > 0) high - 1 - (t + y) else t + y
                val start = (from + row * line).coerceAtMost(Int.MAX_VALUE / 2L).toInt()
                for (x in 0 until w) {
                    val n = l + x
                    out[y * w + x] = if (flat != null) table[flat[line * wide + n].toInt() and 0xFF and table.size - 1] else when (bits) {
                        1 -> table[u8(start + n / 8) shr (7 - n % 8) and 1]
                        4 -> table[if (n % 2 == 0) u8(start + n / 2) shr 4 else u8(start + n / 2) and 15]
                        8 -> table[u8(start + n)]
                        16 -> u16(start + 2 * n).let { v -> Styles.BLACK or (one(v, masks[0]) shl 16) or (one(v, masks[1]) shl 8) or one(v, masks[2]) }
                        24 -> Styles.BLACK or (u8(start + 3 * n + 2) shl 16) or (u8(start + 3 * n + 1) shl 8) or u8(start + 3 * n)
                        else -> i32(start + 4 * n).let { v ->
                            if (!alpha) Styles.BLACK or (one(v, masks[0]) shl 16) or (one(v, masks[1]) shl 8) or one(v, masks[2]) else {
                                // The colours have already been made darker by what can be seen through them.
                                val a = v ushr 24
                                fun back(c: Int) = if (a == 0) 0 else (c * 255 / a).coerceAtMost(255)
                                (a shl 24) or (back(v shr 16 and 0xFF) shl 16) or (back(v shr 8 and 0xFF) shl 8) or back(v and 0xFF)
                            }
                        }
                    }
                }
            }
            return Pixels(w, h, out)
        }

        /** Lines of equal dots that are only written once. */
        private fun unpacked(b: ByteArray, from: Int, w: Int, h: Int, halves: Boolean): ByteArray {
            val out = ByteArray(w * h)
            var p = from
            var x = 0
            var y = 0
            fun next() = if (p in b.indices) b[p++].toInt() and 0xFF else -1
            fun put(v: Int) { if (x < w && y < h) out[y * w + x] = v.toByte(); x++ }
            while (y < h) {
                val n = next()
                val v = next()
                if (v < 0) break
                if (n > 0) repeat(n) { put(if (!halves) v else if (it % 2 == 0) v shr 4 else v and 15) } else when (v) {
                    0 -> { x = 0; y++ }
                    1 -> break
                    2 -> { x += next().coerceAtLeast(0); y += next().coerceAtLeast(0) }
                    else -> {
                        var both = 0
                        repeat(v) { if (!halves) put(next()) else { if (it % 2 == 0) both = next(); put(if (it % 2 == 0) both shr 4 else both and 15) } }
                        val used = if (halves) (v + 1) / 2 else v
                        if (used % 2 == 1) next()
                    }
                }
            }
            return out
        }
    }
}
