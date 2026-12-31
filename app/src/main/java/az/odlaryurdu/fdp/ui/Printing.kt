package az.odlaryurdu.fdp.ui

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import az.odlaryurdu.fdp.reader.Message
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread

/** Hands a finished PDF to the system's print dialog. */
fun printPdf(context: Context, title: String, file: File, pages: Int) {
    val manager = context.getSystemService(PrintManager::class.java)
    manager.print(title, object : PrintDocumentAdapter() {
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes?, cancel: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?) {
            if (cancel?.isCanceled == true) return callback.onLayoutCancelled()
            val info = PrintDocumentInfo.Builder(title).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(pages).build()
            callback.onLayoutFinished(info, old != new)
        }

        override fun onWrite(ranges: Array<out PageRange>?, to: ParcelFileDescriptor, cancel: CancellationSignal?, callback: WriteResultCallback) {
            thread {
                try {
                    file.inputStream().use { input -> FileOutputStream(to.fileDescriptor).use { input.copyTo(it) } }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: java.io.IOException) {
                    callback.onWriteFailed(Message.of(e).let { context.getString(it.text, *it.args) })
                }
            }
        }

        // The copy has no password and nobody else needs it.
        override fun onFinish() {
            file.delete()
        }
    }, null)
}
