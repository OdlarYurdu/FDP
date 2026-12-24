package az.odlaryurdu.fdp.reader

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Does [work] for a few items at once, but [take]s the results one after the other in their order. Never more than
 * [atOnce] results are held, however many items there are.
 */
suspend fun <T, R> workAhead(items: List<T>, atOnce: Int, work: suspend (T) -> R, take: suspend (T, R) -> Unit) = coroutineScope {
    // One more is always being taken, and one waits for its place.
    val ahead = Channel<Pair<T, Deferred<R>>>((atOnce - 2).coerceAtLeast(0))
    launch {
        for (item in items) ahead.send(item to async(Dispatchers.Default) { work(item) })
        ahead.close()
    }
    for ((item, result) in ahead) take(item, result.await())
}
