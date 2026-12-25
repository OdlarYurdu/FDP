package az.odlaryurdu.fdp.engine

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Pixmap
import java.io.Closeable
import java.io.File
import kotlin.math.hypot
import kotlin.math.max

/** How much is left of the pictures of a document: points per inch of paper, and the quality of the JPEG. */
enum class Shrink(val dpi: Int, val quality: Int) { LIGHT(220, 85), MEDIUM(150, 75), STRONG(100, 60) }

/**
 * Makes a document smaller. Pictures that have more points than anybody can see on their page get fewer; text, drawings
 * and scans in pure black and white stay as they are. Works on the file [source], step by step, on the engine thread.
 */
class Shrinker(source: File, password: String?, private val how: Shrink) : Closeable {
    private val pdf = PDFDocument.openDocument(source.path) as PDFDocument

    /** For pictures by their width and height: what share of their points is needed where they are shown largest. */
    private val needed = HashMap<Pair<Int, Int>, Float>()
    private val pictures: List<Int>
    val pageCount: Int
    val pictureCount get() = pictures.size

    init {
        if (pdf.needsPassword()) pdf.authenticatePassword(password.orEmpty())
        pageCount = pdf.countPages()
        val all = ArrayList<Int>()
        val masks = HashSet<Int>()
        for (number in 1 until pdf.countObjects()) {
            val o = pdf.newIndirect(number, 0)
            if (!o.isStream || o.get("Subtype").let { !it.isName || it.asName() != "Image" }) continue
            for (key in listOf("SMask", "Mask")) o.get(key).let { if (it.isIndirect) masks += it.asIndirect() }
            if (canBeSmaller(o)) all += number
        }
        pictures = all - masks
    }

    private fun canBeSmaller(o: PDFObject): Boolean {
        fun yes(key: String) = o.get(key).let { it.isBoolean && it.asBoolean() }
        fun number(key: String) = o.get(key).let { if (it.isNumber) it.asInteger() else 0 }
        // One bit is packed far better than any JPEG. Colours that stand for "nothing" would not survive one.
        return !yes("ImageMask") && number("BitsPerComponent") in setOf(0, 8, 16) && !o.get("Mask").isArray && number("SMaskInData") == 0 &&
            o.get("SMask").get("Matte").isNull && number("Width") * number("Height") > 10_000
    }

    /** Finds out how large the pictures of [page] are shown. */
    fun look(page: Int) {
        val device = object : QuietDevice() {
            override fun fillImage(image: Image?, ctm: Matrix?, alpha: Float, cp: Int) {
                if (image == null || ctm == null) return
                val size = image.width to image.height
                val share = max(hypot(ctm.a, ctm.b) / size.first, hypot(ctm.c, ctm.d) / size.second) * how.dpi / 72f
                needed[size] = max(needed[size] ?: 0f, share)
            }
        }
        val p = pdf.loadPage(page)
        try {
            p.run(device, Matrix(), null)
            device.close()
        } finally {
            device.destroy()
            p.destroy()
        }
    }

    /** Writes one of the [pictureCount] pictures anew, unless that would gain nothing. */
    fun shrink(index: Int) {
        val o = pdf.newIndirect(pictures[index], 0)
        val before = o.readRawStream().size
        val image = pdf.loadImage(o)
        try {
            // What no page shows is thrown away in the end.
            val share = needed[image.width to image.height] ?: return
            val k = if (share < 0.85f) share else 1f
            val jpeg = draw(image, isGray(o.get("ColorSpace")), max(1, (image.width * k).toInt()), max(1, (image.height * k).toInt()))
            if (jpeg.data.size > before * 0.85f) return
            o.put("Width", jpeg.width)
            o.put("Height", jpeg.height)
            o.put("BitsPerComponent", 8)
            o.put("ColorSpace", pdf.newName(if (jpeg.gray) "DeviceGray" else "DeviceRGB"))
            listOf("Decode", "DecodeParms", "Alternates").forEach(o::delete)
            Buffer().run { writeBytes(jpeg.data); o.writeRawStream(this); destroy() }
            o.put("Filter", pdf.newName("DCTDecode"))
        } finally {
            image.destroy()
        }
    }

    private class Jpeg(val data: ByteArray, val width: Int, val height: Int, val gray: Boolean)

    private fun draw(image: Image, gray: Boolean, width: Int, height: Int): Jpeg {
        // Its mask stays with it in the document and must not be drawn into it.
        val alone = if (image.mask == null) image else image.toPixmap().let { all -> Image(all).also { all.destroy() } }
        val pix = Pixmap(if (gray) ColorSpace.DeviceGray else ColorSpace.DeviceRGB, 0, 0, width, height)
        try {
            pix.clear(255)
            val device = DrawDevice(pix)
            try {
                device.fillImage(alone, Matrix(width.toFloat(), 0f, 0f, height.toFloat(), 0f, 0f), 1f, 0)
                device.close()
            } finally {
                device.destroy()
            }
            return Jpeg(pix.asJPEG(how.quality, false).let { b -> b.asByteArray().also { _ -> b.destroy() } }, width, height, gray)
        } finally {
            pix.destroy()
            if (alone !== image) alone.destroy()
        }
    }

    private fun isGray(space: PDFObject): Boolean = when {
        space.isName -> space.asName() in setOf("DeviceGray", "G", "CalGray")
        space.isArray -> when (space.get(0).asName()) {
            "CalGray" -> true
            "ICCBased" -> space.get(1).get("N").let { it.isNumber && it.asInteger() == 1 }
            else -> false
        }
        else -> false
    }

    fun save(destination: File) {
        pdf.subsetFonts()
        pdf.save(destination.path, "garbage=deduplicate,compress,objstms")
    }

    override fun close() = pdf.destroy()
}
