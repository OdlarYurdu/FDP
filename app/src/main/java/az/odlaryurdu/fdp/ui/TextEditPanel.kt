package az.odlaryurdu.fdp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.TextFormat
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.FontFamily
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.TextEdit
import az.odlaryurdu.fdp.reader.Viewport
import az.odlaryurdu.fdp.web.FormulaDraft
import kotlin.math.abs
import kotlin.math.roundToInt

/** What can be opened above the text, one at a time. */
private enum class Drawer { LOOK, COLOR, SIZE, SIGNS }

/** For a panel at the lower edge that is higher than the usual bar: the page can be moved up from under it. */
@Composable
fun Modifier.covering(vp: Viewport): Modifier {
    val panel = remember(vp) { Any() }
    DisposableEffect(panel) { onDispose { vp.coverBy(0f, panel) } }
    return onGloballyPositioned { vp.coverBy(it.findRootCoordinates().size.height - it.boundsInRoot().top, panel) }
}

/** Where printed text is written anew while the page above shows how it will look. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TextEditPanel(model: ReaderModel, edit: TextEdit) {
    var open by rememberSaveable { mutableStateOf<Drawer?>(null) }
    val style = edit.style
    val now = edit.target.style
    val formulas = edit.formulas
    val scheme = MaterialTheme.colorScheme
    val resources = LocalResources.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(edit) { focus.requestFocus() }
    val keyboard = LocalSoftwareKeyboardController.current
    // On a phone held sideways the keyboard leaves room for one row: the text, or what is opened above it.
    val height = LocalWindowInfo.current.containerDpSize.height
    val isLow = height < 480.dp
    val typing = WindowInsets.isImeVisible
    // The signs need more room than the other drawers.
    fun isInstead(d: Drawer?) = isLow || d == Drawer.SIGNS && height < 600.dp
    LaunchedEffect(typing) { if (typing && isInstead(open)) open = null }
    Column(Modifier.fillMaxWidth().covering(model.viewport).padding(8.dp), Arrangement.spacedBy(4.dp)) {
        if (open != null) Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { when (open) {
            Drawer.LOOK -> Look(edit)
            Drawer.COLOR -> ColorRow(style.color ?: now.color, { edit.style = style.copy(color = it!!.and(0xFFFFFF).takeIf { c -> c != now.color }) })
            Drawer.SIZE -> ValueSlider(R.string.text_size, style.size ?: now.size, 4f..maxOf(72f, now.size), ::points, Modifier.padding(horizontal = 8.dp)) { v ->
                edit.style = style.copy(size = v.takeIf { abs(it - now.size) > 0.25f }?.let { (it * 2).roundToInt() / 2f })
            }
            // Integrals, sums and roots have places to fill in, which a letter alone does not.
            Drawer.SIGNS -> Column {
                AssistChip({ edit.formula = FormulaDraft() }, { Text(stringResource(R.string.formula)) }, leadingIcon = { Icon(Icons.Rounded.Functions, null, Modifier.size(18.dp)) })
                MathSymbols { sign -> BEGINNINGS[sign]?.let { edit.formula = FormulaDraft(beginning = it) } ?: edit.insert(sign) }
            }
            null -> Unit
        } }
        if (formulas.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            formulas.forEachIndexed { i, (code, latex) ->
                val name = stringResource(R.string.formula) + " " + (i + 1)
                AssistChip({ edit.formula = FormulaDraft(code, latex) }, { Text(signOf(latex) + " " + name) }, leadingIcon = { Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp)) })
            }
        }
        edit.problem?.let {
            Text(
                resources.getString(it.text, *it.args), Modifier.padding(horizontal = 8.dp).testTag("text-problem").semantics { liveRegion = LiveRegionMode.Polite },
                scheme.error, style = MaterialTheme.typography.bodySmall,
            )
        }
        // Some of the page has to stay in sight, on small phones and with large letters too.
        val room = height / LocalDensity.current.fontScale.coerceAtLeast(1f)
        val lines = when {
            isLow -> if (typing) 1 else 3
            open == Drawer.SIGNS -> if (room < 700.dp) 1 else 2
            room < 700.dp -> if (room < 480.dp || open != null) 2 else 3
            else -> 5
        }

        @Composable
        fun field(modifier: Modifier) = OutlinedTextField(
            edit.text, edit::write, modifier.focusRequester(focus).testTag("text-edit"),
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (style.bold ?: now.bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (style.italic ?: now.italic) FontStyle.Italic else FontStyle.Normal,
                fontFamily = fontOf(style.family ?: now.family),
            ),
            visualTransformation = remember(formulas, scheme.primary) { FormulaSigns(formulas.toMap(), scheme.primary) },
            isError = edit.problem != null, maxLines = lines, shape = RoundedCornerShape(16.dp),
        )
        if (!isLow) field(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            fun toggle(d: Drawer) {
                open = d.takeIf { it != open }
                if (open != null && isInstead(open)) keyboard?.hide()
            }
            if (isLow) field(Modifier.weight(1f))
            Row(if (isLow) Modifier else Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Opener(Icons.Rounded.TextFormat, R.string.edit_look, open == Drawer.LOOK) { toggle(Drawer.LOOK) }
                val color = stringResource(R.string.edit_color)
                IconToggleButton(open == Drawer.COLOR, { toggle(Drawer.COLOR) }, Modifier.size(44.dp).semantics { contentDescription = color }) {
                    Box(
                        Modifier.size(if (open == Drawer.COLOR) 26.dp else 22.dp).clip(CircleShape).background(Color((style.color ?: now.color) or (0xFF shl 24)))
                            .border(if (open == Drawer.COLOR) 2.5.dp else 1.dp, if (open == Drawer.COLOR) scheme.primary else scheme.outline, CircleShape),
                    )
                }
                Opener(Icons.Rounded.FormatSize, R.string.text_size, open == Drawer.SIZE) { toggle(Drawer.SIZE) }
                Opener(Icons.Rounded.Functions, R.string.math_symbols, open == Drawer.SIGNS) { toggle(Drawer.SIGNS) }
                More(model, edit)
            }
            Spacer(Modifier.size(4.dp))
            IconButton(model.writing::cancelText, Modifier.size(48.dp)) { Icon(Icons.Rounded.Close, stringResource(R.string.cancel)) }
            FilledIconButton(model.writing::finishText, Modifier.size(48.dp)) { Icon(Icons.Rounded.Check, stringResource(R.string.done)) }
        }
    }
}

@Composable
private fun Opener(icon: ImageVector, label: Int, isOpen: Boolean, onClick: () -> Unit) =
    IconToggleButton(isOpen, { onClick() }, Modifier.size(44.dp)) { Icon(icon, stringResource(label)) }

@Composable
private fun Look(edit: TextEdit) {
    val style = edit.style
    val now = edit.target.style
    val bold = style.bold ?: now.bold
    val italic = style.italic ?: now.italic
    Column(Modifier.padding(horizontal = 8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            IconToggleButton(bold, { edit.style = style.copy(bold = it.takeIf { v -> v != now.bold }) }) { Icon(Icons.Rounded.FormatBold, stringResource(R.string.bold)) }
            IconToggleButton(italic, { edit.style = style.copy(italic = it.takeIf { v -> v != now.italic }) }) { Icon(Icons.Rounded.FormatItalic, stringResource(R.string.italic)) }
            listOf(FontFamily.SANS to R.string.font_sans, FontFamily.SERIF to R.string.font_serif, FontFamily.MONO to R.string.font_mono).forEach { (f, name) ->
                FilterChip((style.family ?: now.family) == f, { edit.style = style.copy(family = f.takeIf { it != now.family }) }, { Text(stringResource(name), fontFamily = fontOf(f)) })
            }
        }
        Text(now.fontName.substringAfter('+') + " · " + points(now.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun More(model: ReaderModel, edit: TextEdit) = Box {
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }, Modifier.size(44.dp)) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.more)) }
    DropdownMenu(open, { open = false }) {
        if (edit.line.canEditParagraph) {
            for ((whole, name) in listOf(true to R.string.edit_paragraph, false to R.string.edit_line)) DropdownMenuItem(
                { Text(stringResource(name)) }, { open = false; model.writing.chooseText(whole) }, leadingIcon = { RadioButton(edit.whole == whole, null) },
            )
            HorizontalDivider()
        }
        val red = MaterialTheme.colorScheme.error
        DropdownMenuItem({ Text(stringResource(R.string.edit_delete), color = red) }, { open = false; model.writing.deleteText() }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = red) })
    }
}

@Composable
private fun fontOf(family: FontFamily): androidx.compose.ui.text.font.FontFamily {
    val context = LocalContext.current
    return remember(family) {
        textFont(
            context,
            when (family) {
                FontFamily.SANS -> "Sans"
                FontFamily.SERIF, FontFamily.MATH -> "Serif"
                FontFamily.MONO -> "Mono"
            },
        )
    }
}

/** What the formula editor begins with for the signs that have places of their own. */
private val BEGINNINGS = mapOf(
    "∫" to "\\int_{#?}^{#?}#?", "∬" to "\\iint_{#?}#?", "∭" to "\\iiint_{#?}#?", "∮" to "\\oint_{#?}#?", "∯" to "\\oiint_{#?}#?", "∰" to "\\oiiint_{#?}#?",
    "∑" to "\\sum_{#?}^{#?}#?", "∏" to "\\prod_{#?}^{#?}#?", "∐" to "\\coprod_{#?}^{#?}#?", "√" to "\\sqrt{#?}", "∛" to "\\sqrt[3]{#?}", "∜" to "\\sqrt[4]{#?}",
)

/** The sign that tells a formula best. */
private fun signOf(latex: String) = when {
    "int" in latex -> "∫"
    "\\sum" in latex -> "∑"
    "\\prod" in latex || "\\coprod" in latex -> "∏"
    "\\sqrt" in latex -> "√"
    else -> "ƒ"
}

/** Shows signs in place of the letters that stand for formulas, which no font has. Each takes as much of the text as before. */
private class FormulaSigns(private val formulas: Map<Int, String>, private val color: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (formulas.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val shown = AnnotatedString.Builder()
        var i = 0
        while (i < text.length) {
            val c = Character.codePointAt(text, i)
            val latex = formulas[c]
            // A letter like this is two in the text, so a thin space goes with the sign.
            if (latex != null) shown.withStyle(SpanStyle(color, fontWeight = FontWeight.Bold, background = color.copy(alpha = 0.16f))) { append(signOf(latex) + "\u2009") }
            else shown.append(text.text.substring(i, i + Character.charCount(c)))
            i += Character.charCount(c)
        }
        return TransformedText(shown.toAnnotatedString(), OffsetMapping.Identity)
    }
}
