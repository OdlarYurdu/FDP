package az.odlaryurdu.fdp.reader

import az.odlaryurdu.fdp.engine.PdfSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

/** The one thread all MuPDF work runs on: a document must never be used from two threads. */
object Engine {
    val dispatcher: CoroutineDispatcher =
        Executors.newSingleThreadExecutor { PdfSession.newThread("fdp-engine", it) }.asCoroutineDispatcher()

    /** So many threads draw a page together with the one above. Half of the cores of a phone are slow, and the screen needs one too. */
    val HANDS = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)

    private val hands = Executors.newFixedThreadPool(maxOf(HANDS - 1, 1)) { PdfSession.newThread("fdp-draw", it) }

    /** Runs [work], which must not touch the document itself, beside the thread for that. */
    fun <T> beside(work: () -> T): CompletableFuture<T> = CompletableFuture.supplyAsync(work, hands)
}
