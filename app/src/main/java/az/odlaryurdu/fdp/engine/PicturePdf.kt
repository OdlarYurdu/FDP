package az.odlaryurdu.fdp.engine

import java.io.Closeable
import java.io.OutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** How a picture sits on its page. */
enum class PictureLayout {
    /** The page has the proportions of the picture and the width of A4. */
    PICTURE,
    /** The picture fills an A4 page as far as it can. */
    A4,
    /** The same with a white border. */
    A4_BORDER,
}

/**
 * Writes a PDF with one picture on every page straight to its file. Every picture is forgotten as soon as it is written,
 * so that hundreds of photos need no more memory than one.
 */
class PicturePdf(out: OutputStream, private val layout: PictureLayout = PictureLayout.PICTURE) : Closeable {
    private val out = out.buffered(1 shl 16)
    private var at = 0L
    /** Where every object starts; the first two, the catalog and the list of pages, are written last. */
    private val places = arrayListOf(0L, 0L)
    private val pages = ArrayList<Int>()
    private val profiles = HashMap<List<Byte>, Int>()

    init {
        write("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n")
    }

    /** @param turns quarters to turn the picture clockwise, besides what it says itself */
    fun add(picture: Picture, turns: Int = 0) {
        val profile = picture.profile?.let { icc ->
            profiles.getOrPut(icc.asList()) { stream("/N ${picture.channels} /Alternate /${space(picture)}", icc) }
        }
        val image = stream(
            "/Type /XObject /Subtype /Image /Width ${picture.width} /Height ${picture.height} /BitsPerComponent ${picture.bits} " +
                "/ColorSpace ${if (profile != null) "[/ICCBased $profile 0 R]" else "/${space(picture)}"} " +
                if (picture.isJpeg) "/Filter /DCTDecode"
                else "/Filter /FlateDecode /DecodeParms << /Predictor 15 /Colors ${picture.channels} /BitsPerComponent ${picture.bits} /Columns ${picture.width} >>",
            picture.data,
        )
        val lying = Math.floorMod(turns, 2) == 1
        val w = (if (lying) picture.shownHeight else picture.shownWidth).toFloat()
        val h = (if (lying) picture.shownWidth else picture.shownHeight).toFloat()
        val wide = w > h
        var pageW = if (wide) LONG else SHORT
        var pageH = if (wide) SHORT else LONG
        if (layout == PictureLayout.PICTURE) {
            pageH = pageW * h / w
            // Readers need not show anything longer.
            if (pageH > MAX) {
                pageW *= MAX / pageH
                pageH = MAX
            }
            pageW = max(pageW, 3f)
            pageH = max(pageH, 3f)
        }
        val border = if (layout == PictureLayout.A4_BORDER) BORDER else 0f
        val k = if (layout == PictureLayout.PICTURE) 0f else min((pageW - 2 * border) / w, (pageH - 2 * border) / h)
        val boxW = if (k == 0f) pageW else w * k
        val boxH = if (k == 0f) pageH else h * k
        val m = upright(picture.orientation, turns)
        val place = floatArrayOf(
            m[0] * boxW, m[1] * boxH, m[2] * boxW, m[3] * boxH, m[4] * boxW + (pageW - boxW) / 2, m[5] * boxH + (pageH - boxH) / 2,
        )
        val content = stream("", "q ${place.joinToString(" ", transform = ::number)} cm /Im0 Do Q".toByteArray())
        pages += begin()
        write(
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${number(pageW)} ${number(pageH)}] " +
                "/Resources << /XObject << /Im0 $image 0 R >> >> /Contents $content 0 R >>\nendobj\n",
        )
    }

    /** Without this the file is no document. */
    fun finish() {
        require(pages.isNotEmpty())
        places[1] = at
        write("2 0 obj\n<< /Type /Pages /Count ${pages.size} /Kids [${pages.joinToString(" ") { "$it 0 R" }}] >>\nendobj\n")
        places[0] = at
        write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        val table = at
        write("xref\n0 ${places.size + 1}\n0000000000 65535 f \n")
        places.forEach { write(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
        write("trailer\n<< /Size ${places.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n")
        out.flush()
    }

    override fun close() = out.close()

    private fun space(p: Picture) = if (p.channels == 1) "DeviceGray" else "DeviceRGB"

    private fun begin(): Int {
        places += at
        write("${places.size} 0 obj\n")
        return places.size
    }

    private fun stream(entries: String, data: ByteArray): Int {
        val number = begin()
        write("<< $entries /Length ${data.size} >>\nstream\n")
        out.write(data)
        at += data.size
        write("\nendstream\nendobj\n")
        return number
    }

    private fun write(text: String) {
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        out.write(bytes)
        at += bytes.size
    }

    private fun number(v: Float) = String.format(Locale.ROOT, "%.4f", v).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }

    companion object {
        private const val SHORT = 595f
        private const val LONG = 842f
        private const val BORDER = 28.35f
        private const val MAX = 14400f

        /** Puts a picture (a square with sides of one) upright and then turns it by quarters. */
        internal fun upright(orientation: Int, turns: Int): FloatArray {
            // Where x and y come from, for every way in which a camera can have been held.
            var m = when (orientation) {
                2 -> floatArrayOf(-1f, 0f, 0f, 1f, 1f, 0f)
                3 -> floatArrayOf(-1f, 0f, 0f, -1f, 1f, 1f)
                4 -> floatArrayOf(1f, 0f, 0f, -1f, 0f, 1f)
                5 -> floatArrayOf(0f, -1f, -1f, 0f, 1f, 1f)
                6 -> floatArrayOf(0f, -1f, 1f, 0f, 0f, 1f)
                7 -> floatArrayOf(0f, 1f, 1f, 0f, 0f, 0f)
                8 -> floatArrayOf(0f, 1f, -1f, 0f, 1f, 0f)
                else -> floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
            }
            repeat(Math.floorMod(turns, 4)) { m = floatArrayOf(m[1], -m[0], m[3], -m[2], m[5], 1f - m[4]) }
            return m
        }
    }
}
