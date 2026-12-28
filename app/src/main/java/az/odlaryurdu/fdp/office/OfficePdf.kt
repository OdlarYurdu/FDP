package az.odlaryurdu.fdp.office

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import az.odlaryurdu.fdp.engine.OutlineNode
import az.odlaryurdu.fdp.engine.Picture
import az.odlaryurdu.fdp.engine.addContents
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.table.Pen
import az.odlaryurdu.fdp.ui.CanvasPen
import az.odlaryurdu.fdp.ui.GridFonts
import az.odlaryurdu.fdp.word.Preview
import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.LinkDestination
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/** Writes Office documents as a PDF without the page in which they are edited, whose script alone takes a phone seconds to begin with. */
internal object OfficePdf {
    /** Points for one of the pixels in which pages are laid out. */
    private const val PT = 0.75f
    /** Pixels of a picture for one of the layout. */
    private const val DETAIL = 2.5f
    /** So long a document may take that is not finished yet; then something is wrong with it. */
    private const val LONGEST = 60_000L
    /** Android keeps the pictures of all pages until they are written, so many pages with pictures are written in parts. */
    private const val MOST_WEIGHT = 48_000_000L

    /** Like [slides], returns false when the document has something in it that only the page for editing can lay out. */
    suspend fun word(context: Context, source: File, target: File, preview: Preview? = null) = made(context, target, preview) { pen, goOn, _ -> WordLayout(source, pen, goOn).leaves }

    suspend fun slides(context: Context, source: File, target: File, preview: Preview? = null) = made(context, target, preview) { pen, goOn, begins -> SlidesLayout(source, pen, begins = begins, goOn = goOn).leaves }

    private suspend fun made(context: Context, target: File, preview: Preview?, lay: (Pen, goOn: () -> Unit, begins: (Leaf) -> Unit) -> List<Leaf>): Boolean = withContext(Dispatchers.Default) {
        val began = SystemClock.elapsedRealtime()
        val goOn = {
            ensureActive()
            if (SystemClock.elapsedRealtime() - began > LONGEST) throw NotSimpleException("time")
        }
        val fonts = GridFonts(context)
        try {
            az.odlaryurdu.fdp.Steps.at("laying")
            // Nobody has to wait for the other pages.
            fun begins(first: Leaf) { if (preview != null && !preview.isDark && preview.first == null) preview.first = picture(context, first, fonts) }
            val all = lay(CanvasPen(Canvas(), fonts, DETAIL, plain = true), goOn, ::begins)
            begins(all[0])
            az.odlaryurdu.fdp.Steps.at("leaves")
            write(all, fonts, target, goOn)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        } catch (_: StackOverflowError) {
            false
        } catch (_: OutOfMemoryError) {
            false
        }
    }

    private fun picture(context: Context, leaf: Leaf, fonts: GridFonts): ImageBitmap {
        val scale = context.resources.displayMetrics.widthPixels.coerceIn(1, 1600) / leaf.width
        val bitmap = Bitmap.createBitmap((leaf.width * scale).roundToInt(), (leaf.height * scale).roundToInt().coerceIn(1, 4000), Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }
        leaf.draw(CanvasPen(Canvas(bitmap).apply { scale(scale, scale) }, fonts, scale, plain = true))
        return bitmap.asImageBitmap()
    }

    private suspend fun write(leaves: List<Leaf>, fonts: GridFonts, target: File, goOn: () -> Unit) {
        val raw = ArrayList<File>()
        val pictures = Pictures()
        try {
            var next = 0
            while (next < leaves.size) {
                val pdf = PdfDocument()
                try {
                    pictures.next()
                    while (next < leaves.size && pictures.weight < MOST_WEIGHT) {
                        goOn()
                        val leaf = leaves[next]
                        val page = pdf.startPage(PdfDocument.PageInfo.Builder(points(leaf.width), points(leaf.height), ++next).create())
                        page.canvas.scale(PT, PT)
                        leaf.draw(CanvasPen(page.canvas, fonts, DETAIL, plain = true, pictures::of))
                        pdf.finishPage(page)
                    }
                    raw += File("${target.path}.${raw.size}")
                    raw.last().outputStream().buffered().use(pdf::writeTo)
                } finally {
                    pdf.close()
                }
            }
            goOn()
            az.odlaryurdu.fdp.Steps.at("pdf written")
            withContext(Engine.dispatcher) { finish(raw, leaves, pictures.photos, target) }
        } finally {
            raw.forEach(File::delete)
        }
    }

    private fun points(px: Float) = max((px * PT).roundToInt(), 1)

    /** The pictures of a document, each read once for all the pages that it is on. */
    private class Pictures {
        private val known = IdentityHashMap<ByteArray, Pair<Bitmap, Int>>()
        /** Android would write a photo without its compression, many times as large. So a black line stands for it at first, whose length says which one it is. */
        val photos = ArrayList<Picture>()
        var weight = 0L
            private set

        fun next() {
            known.values.removeAll { (b, _) -> b.height > 1 }
            weight = 0
        }

        fun of(bytes: ByteArray, wide: Int, high: Int): Bitmap? {
            known[bytes]?.let { (b, w) -> if (b.height == 1 || wide <= w * 1.5f) return b }
            val jpeg = Picture.ofJpeg(bytes)?.takeIf { it.width.toLong() * it.height <= MOST_PIXELS && photos.size < MOST_PHOTOS }
            val bitmap = if (jpeg == null) CanvasPen.read(bytes, wide, high) ?: return null else {
                photos += jpeg
                Bitmap.createBitmap(FIRST_PHOTO + photos.size - 1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(-0x1000000); setHasAlpha(false) }
            }
            weight += bitmap.allocationByteCount
            known[bytes] = bitmap to wide
            return bitmap
        }
    }

    private const val FIRST_PHOTO = 3001
    private const val MOST_PHOTOS = 5000
    /** Larger photos are made smaller, or every look at them would take long. */
    private const val MOST_PIXELS = 16_000_000L

    /** Puts the parts together and adds what Android's PDF cannot have: photos as they are, links and the table of contents. */
    private fun finish(raw: List<File>, leaves: List<Leaf>, photos: List<Picture>, target: File) {
        val doc = PDFDocument.openDocument(raw[0].path) as PDFDocument
        try {
            for (f in raw.drop(1)) {
                val part = PDFDocument.openDocument(f.path) as PDFDocument
                try {
                    val map = doc.newPDFGraftMap()
                    for (i in 0 until part.countPages()) map.graftPage(-1, part, i)
                } finally {
                    part.destroy()
                }
            }
            if (photos.isNotEmpty()) for (i in 1 until doc.countObjects()) {
                val o = doc.newIndirect(i, 0)
                if (o.isStream && o.get("Subtype").asName() == "Image" && o.get("Height").asInteger() == 1) photos.getOrNull(o.get("Width").asInteger() - FIRST_PHOTO)?.let { doc.put(o, it) }
            }
            val places = HashMap<String, LinkDestination>()
            val heads = ArrayList<OutlineNode>()
            val over = ArrayList<Int>()
            for ((k, l) in leaves.withIndex()) for (n in l.names) {
                if (n.level == null) places.putIfAbsent(n.text, LinkDestination.XYZ(0, k, 0f, n.at * PT)) else {
                    while (over.isNotEmpty() && over.last() >= n.level) over.removeAt(over.size - 1)
                    heads += OutlineNode(n.text, k, n.at * PT, over.size, false)
                    over += n.level
                }
            }
            for ((k, l) in leaves.withIndex()) {
                val ways = l.ways.filter { w -> w.right > w.left && if (w.to.startsWith("#")) w.to.drop(1) in places else ':' in w.to }
                if (ways.isEmpty()) continue
                val page = doc.loadPage(k)
                for (w in ways) {
                    val rect = Rect(w.left * PT, w.top * PT, w.right * PT, w.bottom * PT)
                    if (w.to.startsWith("#")) page.createLink(rect, places.getValue(w.to.drop(1))) else page.createLink(rect, w.to)
                }
                page.destroy()
            }
            addContents(doc, heads, 0, leaves.size)
            doc.save(target.path, if (raw.size > 1) "compress,garbage=deduplicate" else "compress")
        } finally {
            doc.destroy()
        }
    }

    private fun PDFDocument.put(image: PDFObject, photo: Picture) {
        for (key in listOf("DecodeParms", "SMask", "Decode", "Length")) image.delete(key)
        val colours = newName(if (photo.channels == 1) "DeviceGray" else "DeviceRGB")
        image.put("Width", photo.width)
        image.put("Height", photo.height)
        image.put("BitsPerComponent", 8)
        image.put("ColorSpace", photo.profile?.let { p ->
            val profile = addStream(buffer(p)).also { it.put("N", photo.channels); it.put("Alternate", colours) }
            newArray().also { it.push(newName("ICCBased")); it.push(profile) }
        } ?: colours)
        image.put("Filter", newName("DCTDecode"))
        image.writeRawStream(buffer(photo.data))
    }

    private fun buffer(bytes: ByteArray) = Buffer().also { it.writeBytes(bytes) }
}
