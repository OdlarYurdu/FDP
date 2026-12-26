package android.print

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/**
 * Writes what an adapter would print straight into a PDF file, without the system's print screen.
 * It has to be in this package: only from here can the two callbacks be extended.
 */
class PdfPrint(private val attributes: PrintAttributes) {

    fun write(adapter: PrintDocumentAdapter, to: File, done: (Exception?) -> Unit) {
        adapter.onStart()
        fun finish(e: Exception?) {
            adapter.onFinish()
            done(e)
        }
        adapter.onLayout(null, attributes, CancellationSignal(), object : PrintDocumentAdapter.LayoutResultCallback() {
            override fun onLayoutFinished(info: PrintDocumentInfo, changed: Boolean) {
                val out = try {
                    ParcelFileDescriptor.open(to, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
                } catch (e: IOException) {
                    return finish(e)
                }
                adapter.onWrite(arrayOf(PageRange.ALL_PAGES), out, CancellationSignal(), object : PrintDocumentAdapter.WriteResultCallback() {
                    override fun onWriteFinished(pages: Array<out PageRange>) {
                        out.close()
                        finish(if (pages.isEmpty()) IOException("Nothing was printed") else null)
                    }

                    override fun onWriteFailed(error: CharSequence?) {
                        out.close()
                        finish(IOException(error?.toString() ?: "Printing failed"))
                    }

                    override fun onWriteCancelled() = onWriteFailed(null)
                })
            }

            override fun onLayoutFailed(error: CharSequence?) = finish(IOException(error?.toString() ?: "Printing failed"))

            override fun onLayoutCancelled() = onLayoutFailed(null)
        }, Bundle())
    }
}
