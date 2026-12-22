package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.PdfSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/** The one thread all MuPDF work runs on: a document must never be used from two threads. */
object Engine {
    val dispatcher: CoroutineDispatcher =
        Executors.newSingleThreadExecutor { PdfSession.newThread("fdp-engine", it) }.asCoroutineDispatcher()
}
