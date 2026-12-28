package az.odlaryurdu.fdp.word

import android.webkit.WebView
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.view.doOnAttach
import androidx.core.view.doOnNextLayout
import az.odlaryurdu.fdp.web.OfflinePage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * A document that can be read while it is still being written as a PDF: the page that lays it out is itself shown as soon
 * as there is something on it.
 */
@Stable
class Preview(val title: String, val isDark: Boolean, val cancel: () -> Unit) {
    /** Only its first page, as a picture, from a document that needs no such page to be laid out. On black paper there is none. */
    var first by mutableStateOf<ImageBitmap?>(null)
        internal set

    val isSeen get() = page != null || first != null

    /** What to show, or null while there is nothing to see. */
    var page by mutableStateOf<OfflinePage?>(null)
        private set

    /** @param painted called when [new] is really seen on the screen, which can be a while after it is there */
    internal fun show(new: OfflinePage, painted: () -> Unit) {
        if (page === new) return
        new.doOnAttach {
            new.doOnNextLayout {
                new.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                    override fun onComplete(id: Long) = painted()
                })
            }
        }
        if (isDark) new.call("darken")
        new.beLookedAt()
        page = new
    }

    /** The page at the upper edge of the screen and how much of it is above that. */
    suspend fun place(): Pair<Int, Float>? {
        val answer = CompletableDeferred<JSONObject?>()
        (page ?: return null).call("place") { answer.complete(it as? JSONObject) }
        val o = withTimeoutOrNull(1000) { answer.await() } ?: return null
        val part = o.optDouble("part", 0.0).toFloat()
        return o.optInt("page").coerceAtLeast(0) to if (part in 0f..1f) part else 0f
    }

    fun close() {
        page?.close()
        page = null
        first = null
    }
}
