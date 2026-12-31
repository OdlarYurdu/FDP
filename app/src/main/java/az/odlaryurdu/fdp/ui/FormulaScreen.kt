package az.odlaryurdu.fdp.ui

import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.Formula
import az.odlaryurdu.fdp.web.FormulaDraft
import az.odlaryurdu.fdp.web.FormulaPage
import az.odlaryurdu.fdp.web.WrittenFormula
import org.json.JSONObject

/** The names of the panels and keys of the formula editor. */
private val LABELS = mapOf(
    "numbers" to R.string.math_numbers, "letters" to R.string.math_letters, "greek" to R.string.math_greek, "operators" to R.string.math_operators,
    "functions" to R.string.math_functions, "formats" to R.string.math_formats, "binary" to R.string.math_binary, "relations" to R.string.math_relations,
    "sets" to R.string.math_sets, "attributes" to R.string.math_attributes, "brackets" to R.string.math_brackets, "others" to R.string.math_others,
    "examples" to R.string.math_examples, "left" to R.string.key_left, "right" to R.string.key_right, "next" to R.string.key_next, "space" to R.string.key_space,
    "erase" to R.string.delete, "shift" to R.string.key_shift, "text" to R.string.key_text,
)

/** Writes a formula with the elements of LibreOffice Math, also as a drawing when it is to be [drawn] on a PDF page. [onDone] gets null when an existing one was emptied. */
@Composable
fun FormulaScreen(draft: FormulaDraft<*>, onClose: () -> Unit, drawn: Boolean = true, onDone: (WrittenFormula?) -> Unit) {
    val context = LocalContext.current
    val labels = LABELS.mapValues { stringResource(it.value) }
    val scheme = MaterialTheme.colorScheme
    var ready by remember { mutableStateOf(false) }
    var canUndo by remember { mutableStateOf(false) }
    var canRedo by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var leaving by remember { mutableStateOf(false) }

    var pages by remember { mutableIntStateOf(0) }

    lateinit var page: FormulaPage
    page = remember(pages) {
        fun Color.css() = "#%06x".format(toArgb() and 0xFFFFFF)
        val colors = mapOf(
            "surface" to scheme.surface.css(), "bar" to scheme.surfaceContainer.css(), "key" to (if (scheme.isBlack) scheme.surfaceContainerHigh else scheme.surfaceContainerLowest).css(),
            "ink" to scheme.onSurface.css(), "quiet" to scheme.onSurfaceVariant.css(), "accent" to scheme.primary.css(), "on" to scheme.onPrimary.css(),
        )
        FormulaPage(context, draft.latex, labels, colors, draft.fromStart, draft.beginning.takeIf { draft.latex.isBlank() && !draft.changed }) { event, value ->
            when (event) {
                "ready" -> {
                    ready = true
                    page.requestFocus()
                }
                "state" -> (value as? JSONObject)?.let {
                    draft.latex = it.getString("latex")
                    canUndo = it.getBoolean("undo")
                    if (canUndo) draft.changed = true
                    canRedo = it.getBoolean("redo")
                    problem = null
                }
                "done" -> (value as? JSONObject)?.let { o ->
                    fun number(name: String) = o.getDouble(name).toFloat()
                    runCatching {
                        val drawing = if (drawn) Formula(o.getString("latex"), number("x"), number("bottom"), number("width"), number("height"), o.getString("ops"), o.getString("omml")) else null
                        WrittenFormula(drawing, o.getString("omml"))
                    }.onSuccess(onDone).onFailure { problem = R.string.msg_bad_formula }
                }
                "failed" -> problem = R.string.msg_bad_formula
                "old" -> problem = R.string.webview_old
                // The system has ended the page, or it is too old and never came. What was written goes on in a new one.
                "gone" -> if (ready) {
                    ready = false
                    pages++
                } else onClose()
            }
        }
    }
    DisposableEffect(page) { onDispose { page.close() } }

    fun leave() {
        if (draft.latex.isNotBlank() && draft.latex != draft.original && draft.changed) leaving = true else onClose()
    }
    BackHandler { leave() }

    Surface(Modifier.fillMaxSize(), color = scheme.surfaceContainer) {
        Column(Modifier.sideInsetsPadding()) {
            Row(Modifier.statusBarsPadding().height(BAR_HEIGHT).fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.Rounded.Close, R.string.cancel) { leave() }
                Text(stringResource(R.string.formula), Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                IconAction(Icons.AutoMirrored.Rounded.Undo, R.string.undo, canUndo) { page.call("undo") }
                IconAction(Icons.AutoMirrored.Rounded.Redo, R.string.redo, canRedo) { page.call("redo") }
                val empty = draft.latex.isBlank()
                if (draft.place != null && !empty) IconAction(Icons.Rounded.Delete, R.string.formula_delete, ready) { onDone(null) }
                Button({
                    when {
                        empty -> onDone(null)
                        // The editor may put an equation in other words. One that nobody changed stays as it was.
                        draft.place != null && !draft.changed -> onClose()
                        else -> page.call("finish", drawn)
                    }
                }, Modifier.padding(start = 8.dp), enabled = ready && (!empty || draft.place != null)) {
                    Text(stringResource(if (draft.place == null) R.string.insert else if (empty) R.string.delete else R.string.apply))
                }
            }
            problem?.let {
                Text(stringResource(it), Modifier.fillMaxWidth().padding(16.dp, 6.dp), scheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
            Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
                key(page) { AndroidView<WebView>({ page }, Modifier.fillMaxSize().testTag("formula-page")) }
                if (!ready && problem == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }
    if (leaving) ConfirmDialog(stringResource(R.string.formula_discard), null, stringResource(R.string.discard), { leaving = false }, dangerous = true, onConfirm = onClose)
}
