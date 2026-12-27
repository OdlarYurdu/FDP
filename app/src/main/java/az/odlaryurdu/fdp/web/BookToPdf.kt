package az.odlaryurdu.fdp.web

import android.content.Context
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

/** Prints all sheets of a workbook into one PDF, each on paper that is as wide as it needs. */
object BookToPdf {
    suspend fun convert(context: Context, book: Book, fonts: BundledFonts, target: File) {
        val letters = HashMap<String, String>()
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
}
