package az.odlaryurdu.fdp.web

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Base64
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.BundledFonts
import az.odlaryurdu.fdp.data.extractAsset
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.PageEditor
import az.odlaryurdu.fdp.engine.PdfSession
import az.odlaryurdu.fdp.reader.Engine
import az.odlaryurdu.fdp.table.Book
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.TablePages
import az.odlaryurdu.fdp.ui.CanvasPen
import az.odlaryurdu.fdp.ui.GridFonts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale

/** Prints all sheets of a workbook into one PDF, each on paper that is as wide as it needs. */
object BookToPdf {
    suspend fun convert(context: Context, book: Book, fonts: BundledFonts, target: File) {
        val letters = HashMap<String, String>()
        val pen = CanvasPen(Canvas(), GridFonts(context), 1f)
        var whole: PdfSession? = null
        val part = File(target.path.removeSuffix(".pdf") + "-part.pdf")
        val first = File(target.path.removeSuffix(".pdf") + "-first.pdf")
        try {
            for (tab in book.tabs.indices) {
                val page = withContext(Dispatchers.IO) {
                    val sheet = book.load(tab)
                    TablePages.sheet(
                        sheet, NumberFormats(Locale.getDefault(), sheet.since1904), book.tabs[tab].name.takeIf { book.tabs.size > 1 },
                        { face -> letters.getOrPut(face) { Base64.encodeToString(context.extractAsset("fonts/$face.ttf").readBytes(), Base64.NO_WRAP) } },
                        pen::width, ::fit,
                    ) { rows, columns -> context.getString(R.string.table_cut, rows, columns) }
                } ?: continue
                TextToPdf.print(context, page, part)
                withContext(Engine.dispatcher) {
                    val pages = whole
                    if (pages == null) {
                        if (!part.renameTo(first)) throw IOException("Cannot store ${first.name}")
                        whole = PdfSession.open(first, null, fonts)
                    } else pages.pages.insertDocument(pages.pageCount, part)
                }
            }
            withContext(Engine.dispatcher) { whole?.saver?.save(target, Encryption.Remove) ?: PageEditor.createBlank(target) }
        } finally {
            withContext(NonCancellable + Engine.dispatcher) { whole?.close() }
            part.delete()
            first.delete()
        }
    }

    /** A picture with no more dots than a printed page of [w] × [h] can show, or null when it is of a kind that Android does not know. */
    private fun fit(bytes: ByteArray, w: Float, h: Float): ByteArray? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) null else if (bytes.size < SMALL) bytes else {
            var part = 1
            while (o.outWidth / (part * 2) >= w * SHARP && o.outHeight / (part * 2) >= h * SHARP) part *= 2
            if (part == 1 && bytes.size < LARGE) bytes else BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = part })?.let { b ->
                ByteArrayOutputStream().also { b.compress(if (b.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray().also { b.recycle() }
            }
        }
    } catch (_: OutOfMemoryError) {
        null
    }

    private const val SMALL = 300_000
    private const val LARGE = 4_000_000
    /** Dots for one pixel of a page. */
    private const val SHARP = 2.5f
}
