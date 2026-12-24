package az.odlaryurdu.fdp.web

import android.annotation.SuppressLint
import android.content.Context
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.json.JSONObject
import java.io.InputStream

/** The formula editor. It brings its own keys, so the keyboard of the phone stays away. */
@SuppressLint("ViewConstructor")
class FormulaPage(
    context: Context,
    private val latex: String,
    /** Names of the panels and keys, and colours by the names the page uses. */
    private val labels: Map<String, String>,
    private val colors: Map<String, String>,
    private val fromStart: Boolean = false,
    private val beginning: String? = null,
    on: (event: String, value: Any?) -> Unit,
) : OfflinePage(context, on) {

    init {
        isVerticalScrollBarEnabled = false
        isHapticFeedbackEnabled = false
        setOnLongClickListener { true }
        loadUrl(ORIGIN + "index.html")
    }

    override fun start() = call("open", JSONObject().put("latex", latex).put("start", fromStart).put("begin", beginning).put("labels", JSONObject(labels)).put("colors", JSONObject(colors)))

    override fun file(path: String): Pair<String, InputStream> = typeOf(path) to context.assets.open("formula/$path")

    override fun onCheckIsTextEditor() = false
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = null
}
