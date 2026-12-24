package az.odlaryurdu.fdp.engine

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs

/**
 * A picture in a form that a PDF takes over as it is.
 * @property data JPEG file contents, or packed rows with PNG predictors when [isJpeg] is false
 * @property channels 1 for grey, 3 for colour
 * @property bits for every channel
 * @property profile what its colours mean exactly (ICC); without one they are the usual ones
 * @property orientation how to turn or mirror it to see it upright, 1 to 8 as cameras write it
 */
class Picture(
    val width: Int, val height: Int, val channels: Int, val bits: Int, val isJpeg: Boolean, val data: ByteArray,
    val profile: ByteArray? = null, val orientation: Int = 1,
) {
    val isTurned get() = orientation >= 5
    /** As it is seen. */
    val shownWidth get() = if (isTurned) height else width
    val shownHeight get() = if (isTurned) width else height

    companion object {
        /**
         * Takes a JPEG file as it is, without the loss of writing it anew. What is no picture, like the place where the photo
         * was taken, is left out. Null when a PDF could not show it right or the file is damaged.
         */
        fun ofJpeg(file: ByteArray): Picture? = runCatching { JpegFile(file).picture() }.getOrNull()

        /** Without any loss, for pictures of letters and drawings. [rgb] has 0xRRGGBB in rows. */
        fun ofPixels(rgb: IntArray, width: Int, height: Int): Picture {
            val grey = rgb.all { val c = it and 0xffffff; c shr 16 == c and 0xff && c shr 8 and 0xff == c and 0xff }
            val channels = if (grey) 1 else 3
            return packed(width, height, channels, 8, channels) { y, row ->
                var o = 0
                for (x in y * width until (y + 1) * width) {
                    val c = rgb[x]
                    if (!grey) {
                        row[o++] = (c shr 16).toByte()
                        row[o++] = (c shr 8).toByte()
                    }
                    row[o++] = c.toByte()
                }
            }
        }

        /** Black on white in 16 steps, which is enough for smooth letters and makes small files. [grey] has a byte per pixel. */
        fun ofGrey(grey: ByteArray, width: Int, height: Int): Picture = packed(width, height, 1, 4, 1) { y, row ->
            row.fill(0)
            for (x in 0 until width) {
                val v = ((grey[y * width + x].toInt() and 0xff) * 15 + 127) / 255
                row[x shr 1] = (row[x shr 1].toInt() or if (x and 1 == 0) v shl 4 else v).toByte()
            }
        }

        /** @param step how many bytes before the same channel of the pixel to the left is */
        private fun packed(width: Int, height: Int, channels: Int, bits: Int, step: Int, fill: (Int, ByteArray) -> Unit): Picture {
            val size = (width * channels * bits + 7) / 8
            val out = ByteArrayOutputStream()
            val deflater = Deflater(6)
            DeflaterOutputStream(out, deflater, 1 shl 15).use { zip ->
                var above = ByteArray(size)
                var row = ByteArray(size)
                val tries = Array(5) { ByteArray(size + 1).also { b -> b[0] = it.toByte() } }
                for (y in 0 until height) {
                    fill(y, row)
                    // Rows of packed pixels are seldom like their neighbours by numbers; they shrink best as they are or as what has changed.
                    val kinds = if (bits < 8) PACKED else ALL
                    zip.write(kinds.map { filtered(it, row, above, step, tries[it]) }.minBy(::weight))
                    above = row.also { row = above }
                }
            }
            deflater.end()
            return Picture(width, height, channels, bits, false, out.toByteArray())
        }

        private val PACKED = intArrayOf(0, 2)
        private val ALL = intArrayOf(0, 1, 2, 4)

        private fun weight(row: ByteArray): Int = row.sumOf { abs(it.toInt()) }

        private fun filtered(kind: Int, row: ByteArray, above: ByteArray, step: Int, to: ByteArray): ByteArray {
            for (i in row.indices) {
                val left = if (i >= step) row[i - step].toInt() and 0xff else 0
                val up = above[i].toInt() and 0xff
                val by = when (kind) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    else -> {
                        val corner = if (i >= step) above[i - step].toInt() and 0xff else 0
                        val a = abs(up - corner)
                        val b = abs(left - corner)
                        val c = abs(left + up - 2 * corner)
                        if (a <= b && a <= c) left else if (b <= c) up else corner
                    }
                }
                to[i + 1] = (row[i] - by).toByte()
            }
            return to
        }
    }
}

/** Reads the parts of a JPEG file. Anything unusual ends in an exception. */
private class JpegFile(private val file: ByteArray) {
    private val kept = ByteArrayOutputStream(file.size)
    private var width = 0
    private var height = 0
    private var channels = 0
    private var orientation = 1
    private val profile = java.util.TreeMap<Int, ByteArray>()

    private fun byte(at: Int) = file[at].toInt() and 0xff
    private fun short(at: Int) = byte(at) shl 8 or byte(at + 1)
    private fun starts(at: Int, with: String) = with.indices.all { byte(at + it) == with[it].code }

    fun picture(): Picture {
        require(byte(0) == 0xff && byte(1) == 0xd8)
        keep(0, 2)
        var at = 2
        while (true) {
            require(byte(at) == 0xff)
            while (byte(at + 1) == 0xff) at++
            val marker = byte(at + 1)
            if (marker == 0xd9) break
            val end = at + 2 + short(at + 2)
            require(end <= file.size)
            val body = at + 4
            when (marker) {
                0xc0, 0xc1, 0xc2 -> {
                    require(byte(body) == 8 && channels == 0)
                    height = short(body + 1)
                    width = short(body + 3)
                    channels = byte(body + 5)
                    // Four channels are for printing, and readers do not agree about their colours.
                    require(width > 0 && height > 0 && (channels == 1 || channels == 3 && byte(body + 6) != 'R'.code))
                    keep(at, end)
                }
                0xc4, 0xdb, 0xdd -> keep(at, end)
                0xda -> {
                    require(channels > 0)
                    var stop = end
                    while (!(byte(stop) == 0xff && byte(stop + 1).let { it != 0 && it != 0xff && it !in 0xd0..0xd7 })) stop++
                    keep(at, stop)
                    at = stop
                    continue
                }
                0xe0 -> if (starts(body, "JFIF\u0000")) keep(at, end)
                0xe1 -> if (starts(body, "Exif\u0000\u0000")) orientation = runCatching { orientation(body + 6, end) }.getOrNull() ?: orientation
                0xe2 -> if (starts(body, "ICC_PROFILE\u0000")) profile[byte(body + 12)] = file.copyOfRange(body + 14, end)
                0xee -> if (starts(body, "Adobe")) keep(at, end)
                // Kinds of JPEG that PDF does not know.
                in 0xc3..0xcf -> error("Unusual JPEG")
            }
            at = end
        }
        require(channels > 0)
        // Cameras put more pictures behind the first one.
        kept.write(0xff)
        kept.write(0xd9)
        return Picture(width, height, channels, 8, true, kept.toByteArray(), usable(profile.values.fold(ByteArray(0)) { a, b -> a + b }), orientation)
    }

    private fun keep(from: Int, to: Int) = kept.write(file, from, to - from)

    private fun usable(icc: ByteArray): ByteArray? {
        if (icc.size < 132) return null
        val space = String(icc, 16, 4, Charsets.ISO_8859_1)
        val size = (0..3).fold(0) { a, i -> a shl 8 or (icc[i].toInt() and 0xff) }
        return icc.takeIf { size == icc.size && space == (if (channels == 1) "GRAY" else "RGB ") && String(icc, 36, 4, Charsets.ISO_8859_1) == "acsp" }
    }

    private fun orientation(tiff: Int, end: Int): Int {
        val little = byte(tiff) == 'I'.code
        fun two(at: Int) = if (little) byte(at) or (byte(at + 1) shl 8) else short(at)
        fun four(at: Int) = if (little) two(at) or (two(at + 2) shl 16) else two(at) shl 16 or two(at + 2)
        val folder = tiff + four(tiff + 4)
        for (i in 0 until two(folder)) {
            val entry = folder + 2 + i * 12
            require(entry in tiff..end - 12)
            if (two(entry) == 0x0112) return two(entry + 8).takeIf { it in 1..8 } ?: 1
        }
        return 1
    }
}
