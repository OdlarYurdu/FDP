package az.odlaryurdu.fdp.ui

import android.content.ClipData
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LayersClear
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.DocumentInfo
import az.odlaryurdu.fdp.engine.DocumentSaver
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.FieldKind
import az.odlaryurdu.fdp.engine.FontFamily
import az.odlaryurdu.fdp.engine.FormField
import az.odlaryurdu.fdp.engine.StyleOverride
import az.odlaryurdu.fdp.reader.ColorMode
import az.odlaryurdu.fdp.reader.FitMode
import az.odlaryurdu.fdp.reader.Ocr
import az.odlaryurdu.fdp.reader.PageFlow
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.STAMP_NAMES
import az.odlaryurdu.fdp.reader.TextEdit
import az.odlaryurdu.fdp.web.FormulaDraft
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun <T> Choice(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) = Segments(options, selected, Modifier.padding(horizontal = 24.dp), onSelect)

// ---- View -------------------------------------------------------------------------------------

fun ColorMode.label(): Int = when (this) {
    ColorMode.NORMAL -> R.string.mode_normal
    ColorMode.COMFORT -> R.string.mode_comfort
    ColorMode.INVERT -> R.string.mode_invert
    ColorMode.HIGH_CONTRAST -> R.string.mode_contrast
}

@Composable
fun ViewSheet(model: ReaderModel, onDismiss: () -> Unit) = Sheet(onDismiss, stringResource(R.string.bar_view), clear = true) {
    val s = model.settings
    // The page that is open shows what each mode makes of it.
    val page = remember { model.currentPage }
    val sample by produceState(model.renderer.cachedThumbnail(page), page) { if (value == null) value = model.renderer.thumbnail(page, 320) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
        ColorMode.entries.forEach { m -> ModeCard(m, s.comfort, sample, m == s.colorMode, Modifier.weight(1f)) { s.colorMode = m } }
    }
    AnimatedVisibility(s.colorMode == ColorMode.COMFORT) {
        val name = stringResource(R.string.blue_light)
        Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(s.comfort, { s.comfort = it }, Modifier.weight(1f).semantics { contentDescription = name }, valueRange = ColorMode.COMFORT_RANGE)
            Text("−" + percent(s.comfort), Modifier.width(44.dp), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End, maxLines = 1)
        }
    }
    SheetSection(R.string.movement)
    Choice(listOf(true to R.string.move_scroll, false to R.string.move_book), s.continuous) {
        if (it == s.continuous) return@Choice
        s.continuous = it
        // One page at a time is best seen whole.
        model.setFit(if (it) FitMode.WIDTH else FitMode.PAGE)
        model.relayout()
    }
    SheetSection(R.string.page_layout)
    Choice(listOf(PageFlow.SINGLE to R.string.flow_single, PageFlow.FACING to R.string.flow_facing, PageFlow.FACING_COVER to R.string.flow_cover), s.flow) {
        s.flow = it
        model.relayout()
    }
    SheetSection(R.string.fit)
    Choice(listOf(FitMode.WIDTH to R.string.fit_width, FitMode.PAGE to R.string.fit_page), if (s.fit == FitMode.PAGE) FitMode.PAGE else FitMode.WIDTH) { model.setFit(it) }
    Spacer(Modifier.height(6.dp))
    SwitchRow(R.string.trim, s.trimMargins, { s.trimMargins = it; model.relayout() }, R.string.trim_hint)
    // In one column of pages there is no left and right.
    SwitchRow(R.string.rtl, s.rtl, { s.rtl = it; model.relayout() }, R.string.rtl_hint, enabled = s.flow != PageFlow.SINGLE || !s.continuous)
}

/** A small page as it looks in one of the modes. */
@Composable
private fun ModeCard(mode: ColorMode, comfort: Float, sample: ImageBitmap?, on: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val filter = remember(mode, comfort) { mode.filter(comfort) }
    val frame by animateColorAsState(if (on) scheme.primary else scheme.outlineVariant, label = "frame")
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.clip(shape).selectable(on, role = Role.RadioButton, onClick = onSelect).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.78f).clip(shape).background(mode.paper(comfort)).border(if (on) 2.5.dp else 1.dp, frame, shape)) {
            if (sample != null) Image(sample, null, Modifier.fillMaxSize().padding(3.dp).clip(RoundedCornerShape(11.dp)), Alignment.TopCenter, ContentScale.Crop, colorFilter = filter)
            if (on) Box(Modifier.align(Alignment.BottomEnd).padding(7.dp).size(20.dp).clip(CircleShape).background(scheme.primary), Alignment.Center) {
                Icon(Icons.Rounded.Check, null, Modifier.size(14.dp), scheme.onPrimary)
            }
        }
        Text(
            stringResource(mode.label()), Modifier.padding(top = 6.dp), if (on) scheme.primary else scheme.onSurface, style = MaterialTheme.typography.labelMedium,
            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---- Tools ------------------------------------------------------------------------------------

enum class ToolAction { PAGES, OCR, SIGNATURE, IMAGE, FORMULA, READ_ALOUD, PRESENTATION, COPY_AREA, REDACT, APPLY_REDACTIONS, FLATTEN }

@Composable
fun ToolsSheet(model: ReaderModel, onDismiss: () -> Unit, onAction: (ToolAction) -> Unit) = Sheet(onDismiss, stringResource(R.string.bar_tools)) {
    val scheme = MaterialTheme.colorScheme

    @Composable
    fun RowScope.tile(icon: ImageVector, label: Int, action: ToolAction, back: Color, front: Color, enabled: Boolean = true) {
        val alpha = if (enabled) 1f else 0.38f
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(enabled, role = Role.Button) { onAction(action) }.padding(horizontal = 2.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(18.dp)).background(back.copy(alpha = alpha)), Alignment.Center) { Icon(icon, null, tint = front.copy(alpha = alpha)) }
            Text(
                stringResource(label), Modifier.padding(top = 6.dp), scheme.onSurface.copy(alpha = alpha), style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    fun group(title: Int, tiles: @Composable RowScope.() -> Unit) {
        SheetSection(title)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.spacedBy(4.dp), content = tiles)
    }
    group(R.string.tools_add) {
        tile(Icons.Rounded.AutoStories, R.string.tool_pages, ToolAction.PAGES, scheme.primaryContainer, scheme.onPrimaryContainer, model.canEdit)
        tile(Icons.Rounded.Draw, R.string.signature, ToolAction.SIGNATURE, scheme.primaryContainer, scheme.onPrimaryContainer, model.canAnnotate)
        tile(Icons.Rounded.AddPhotoAlternate, R.string.tool_image, ToolAction.IMAGE, scheme.primaryContainer, scheme.onPrimaryContainer, model.canAnnotate)
        tile(Icons.Rounded.Functions, R.string.formula, ToolAction.FORMULA, scheme.primaryContainer, scheme.onPrimaryContainer, model.canAnnotate)
    }
    group(R.string.tools_read) {
        tile(Icons.AutoMirrored.Rounded.VolumeUp, R.string.read_aloud, ToolAction.READ_ALOUD, scheme.secondaryContainer, scheme.onSecondaryContainer)
        tile(Icons.Rounded.Slideshow, R.string.presentation, ToolAction.PRESENTATION, scheme.secondaryContainer, scheme.onSecondaryContainer)
        tile(Icons.Rounded.DocumentScanner, R.string.tool_ocr, ToolAction.OCR, scheme.secondaryContainer, scheme.onSecondaryContainer, model.canEdit)
        tile(Icons.Rounded.Crop, R.string.tool_area, ToolAction.COPY_AREA, scheme.secondaryContainer, scheme.onSecondaryContainer, model.canCopy)
    }
    group(R.string.tools_protect) {
        tile(Icons.Rounded.VisibilityOff, R.string.tool_redact, ToolAction.REDACT, scheme.tertiaryContainer, scheme.onTertiaryContainer, model.canEdit)
        tile(Icons.Rounded.LayersClear, R.string.redact_apply, ToolAction.APPLY_REDACTIONS, scheme.tertiaryContainer, scheme.onTertiaryContainer, model.canEdit)
        tile(Icons.Rounded.Layers, R.string.flatten, ToolAction.FLATTEN, scheme.tertiaryContainer, scheme.onTertiaryContainer, model.canEdit)
        Spacer(Modifier.weight(1f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StampSheet(model: ReaderModel, onDismiss: () -> Unit) = Sheet(onDismiss, stringResource(R.string.tool_stamp)) {
    Text(stringResource(R.string.hint_stamp), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium)
    FlowRow(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        STAMP_NAMES.forEach { name ->
            // Stamps are printed in English in the document, in any reader.
            FilterChip(name == model.settings.lastStamp, { model.settings.lastStamp = name; onDismiss() }, { Text(name.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").uppercase(Locale.ROOT)) })
        }
    }
}

@Composable
fun OcrSheet(app: AppModel, model: ReaderModel, onDismiss: () -> Unit) = Sheet(onDismiss, stringResource(R.string.tool_ocr)) {
    var chosen by remember { mutableStateOf(setOf("aze", "eng")) }
    var all by remember { mutableStateOf(true) }
    Text(stringResource(R.string.ocr_text), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium)
    SheetSection(R.string.ocr_languages)
    Row(Modifier.padding(horizontal = 24.dp), Arrangement.spacedBy(8.dp)) {
        Ocr.LANGUAGES.forEach { l ->
            val name = when (l) {
                "aze" -> R.string.lang_az
                "tur" -> R.string.lang_tr
                else -> R.string.lang_en
            }
            FilterChip(l in chosen, { chosen = if (l in chosen) chosen - l else chosen + l }, { Text(stringResource(name)) })
        }
    }
    SheetSection(R.string.ocr_pages)
    Choice(listOf(true to R.string.all_pages, false to R.string.this_page), all) { all = it }
    Button(
        {
            onDismiss()
            model.recognizeText(app.ocr, Ocr.LANGUAGES.filter(chosen::contains), if (all) (0 until model.pageCount).toList() else listOf(model.currentPage))
        },
        Modifier.fillMaxWidth().padding(24.dp, 20.dp, 24.dp, 0.dp), enabled = chosen.isNotEmpty(),
    ) { Text(stringResource(R.string.start)) }
}

// ---- Editing printed text ---------------------------------------------------------------------

@Composable
fun TextEditSheet(model: ReaderModel, edit: TextEdit) {
    val target = edit.target
    var symbols by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val style = edit.style
    val now = target.style
    val formulas = edit.formulas
    val accent = MaterialTheme.colorScheme.primary
    Sheet({ model.textEdit = null }, stringResource(R.string.bar_edit_text)) {
        Column(Modifier.padding(horizontal = 24.dp).imePadding(), Arrangement.spacedBy(8.dp)) {
            if (edit.line.canEditParagraph) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(edit.whole, { edit.choose(whole = true) }, { Text(stringResource(R.string.edit_paragraph)) })
                FilterChip(!edit.whole, { edit.choose(whole = false) }, { Text(stringResource(R.string.edit_line)) })
            }
            val bold = style.bold ?: now.bold
            val italic = style.italic ?: now.italic
            OutlinedTextField(
                edit.text, { edit.text = it }, Modifier.fillMaxWidth().heightIn(max = 260.dp).testTag("text-edit"),
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
                    fontFamily = (style.family ?: now.family).let { f ->
                        remember(f) {
                            textFont(
                                context,
                                when (f) {
                                    FontFamily.SANS -> "Sans"
                                    FontFamily.SERIF, FontFamily.MATH -> "Serif"
                                    FontFamily.MONO -> "Mono"
                                },
                            )
                        }
                    },
                ),
                visualTransformation = remember(formulas, accent) { FormulaSigns(formulas.toMap(), accent) },
                supportingText = { Text(now.fontName.substringAfter('+') + " · " + points(now.size)) }, shape = RoundedCornerShape(16.dp),
            )
            if (formulas.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                formulas.forEachIndexed { i, (code, latex) ->
                    val name = stringResource(R.string.formula) + " " + (i + 1)
                    AssistChip({ edit.formula = FormulaDraft(code, latex) }, { Text(signOf(latex) + " " + name) }, leadingIcon = { Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp)) })
                }
            }
            // Integrals, sums and roots have places to fill in, which a letter alone does not.
            if (symbols) MathSymbols { sign -> BEGINNINGS[sign]?.let { edit.formula = FormulaDraft(beginning = it) } ?: edit.insert(sign) }
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                val name = stringResource(R.string.math_symbols)
                FilterChip(symbols, { symbols = !symbols }, { Text("∑ 𝑥") }, Modifier.semantics { contentDescription = name })
                AssistChip({ edit.formula = FormulaDraft() }, { Text(stringResource(R.string.formula)) }, leadingIcon = { Icon(Icons.Rounded.Functions, null, Modifier.size(18.dp)) })
                IconToggleButton(bold, { edit.style = style.copy(bold = it.takeIf { v -> v != now.bold }) }) { Icon(Icons.Rounded.FormatBold, stringResource(R.string.bold)) }
                IconToggleButton(italic, { edit.style = style.copy(italic = it.takeIf { v -> v != now.italic }) }) { Icon(Icons.Rounded.FormatItalic, stringResource(R.string.italic)) }
                listOf(FontFamily.SANS to R.string.font_sans, FontFamily.SERIF to R.string.font_serif, FontFamily.MONO to R.string.font_mono).forEach { (f, name) ->
                    FilterChip((style.family ?: now.family) == f, { edit.style = style.copy(family = f.takeIf { it != now.family }) }, { Text(stringResource(name)) })
                }
            }
            ColorRow(style.color ?: now.color, { edit.style = style.copy(color = it!!.and(0xFFFFFF).takeIf { c -> c != now.color }) })
            ValueSlider(R.string.text_size, style.size ?: now.size, 4f..maxOf(72f, now.size), ::points) { v ->
                edit.style = style.copy(size = v.takeIf { kotlin.math.abs(it - now.size) > 0.25f }?.let { (it * 2).roundToInt() / 2f })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ model.replaceText(target, "", StyleOverride()) }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.weight(1f))
                TextButton({ model.textEdit = null }) { Text(stringResource(R.string.cancel)) }
                Button({ model.replaceText(target, edit.text.text, style, edit.added) }) { Text(stringResource(R.string.apply)) }
            }
        }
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

// ---- Forms ------------------------------------------------------------------------------------

@Composable
fun FieldDialog(model: ReaderModel, field: FormField) {
    val close = { model.openField = null }
    val title = field.label.ifBlank { stringResource(R.string.form_field) }
    if (field.kind == FieldKind.TEXT) {
        PromptDialog(title, field.value, close, singleLine = !field.multiline, password = field.password, maxLength = field.maxLength) { model.fillField(field, it) }
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                field.options.forEach { o ->
                    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { model.fillField(field, o) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(o == field.value, null, Modifier.padding(12.dp))
                        Text(o)
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

// ---- Document ---------------------------------------------------------------------------------

@Composable
fun PasswordDialog(model: ReaderModel, onDismiss: () -> Unit, onChange: (Encryption) -> Unit) {
    var error by remember { mutableStateOf(false) }
    PromptDialog(
        stringResource(R.string.password), "", onDismiss, password = true, label = stringResource(R.string.password_new), allowEmpty = false,
        error = if (error) stringResource(R.string.password_invalid) else null, confirm = stringResource(R.string.password_set),
        extra = {
            Text(stringResource(R.string.password_text), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
            if (model.isEncrypted) TextButton({ onDismiss(); onChange(Encryption.Remove) }) { Text(stringResource(R.string.password_remove)) }
        },
    ) {
        if (DocumentSaver.isValidPassword(it)) {
            onDismiss()
            onChange(Encryption.Password(it))
        } else {
            error = true
        }
    }
}

@Composable
fun InfoSheet(model: ReaderModel, onDismiss: () -> Unit) {
    val info by produceState<DocumentInfo?>(null, model.changes) { value = model.info() }
    var editing by remember { mutableStateOf(false) }
    val i = info ?: return
    Sheet(onDismiss, stringResource(R.string.properties)) {
        if (editing) {
            var title by remember { mutableStateOf(i.title) }
            var author by remember { mutableStateOf(i.author) }
            var subject by remember { mutableStateOf(i.subject) }
            var keywords by remember { mutableStateOf(i.keywords) }
            Column(Modifier.padding(horizontal = 24.dp).imePadding(), Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.info_title)) })
                OutlinedTextField(author, { author = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.info_author)) })
                OutlinedTextField(subject, { subject = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.info_subject)) })
                OutlinedTextField(keywords, { keywords = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.info_keywords)) })
                Button({ model.setInfo(title, author, subject, keywords); editing = false }, Modifier.align(Alignment.End)) { Text(stringResource(R.string.apply)) }
            }
            return@Sheet
        }
        @Composable
        fun line(label: Int, value: String) {
            if (value.isBlank()) return
            Row(Modifier.padding(horizontal = 24.dp, vertical = 6.dp)) {
                Text(stringResource(label), Modifier.width(120.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
        line(R.string.info_file, model.title)
        line(R.string.info_title, i.title)
        line(R.string.info_author, i.author)
        line(R.string.info_subject, i.subject)
        line(R.string.info_keywords, i.keywords)
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        line(R.string.info_pages, "${i.pageCount}")
        line(R.string.info_size, "%.0f × %.0f mm".format(i.widthPt * 25.4f / 72, i.heightPt * 25.4f / 72))
        line(R.string.info_format, i.format)
        line(R.string.info_security, if (i.encryption == "None") stringResource(R.string.security_none) else i.encryption)
        line(R.string.info_creator, i.creator)
        line(R.string.info_producer, i.producer)
        line(R.string.info_created, pdfDate(i.created))
        line(R.string.info_modified, pdfDate(i.modified))
        if (model.canEdit) TextButton({ editing = true }, Modifier.padding(horizontal = 12.dp)) { Text(stringResource(R.string.edit)) }
    }
}

/** "D:20250131120000Z" as a readable date; anything else is shown as it is. */
fun pdfDate(raw: String): String {
    val d = Regex("""D:(\d{4})(\d{2})?(\d{2})?(\d{2})?(\d{2})?""").find(raw)?.groupValues ?: return raw
    return listOf(d[3], d[2], d[1]).filter { it.isNotEmpty() }.joinToString(".") + if (d[5].isNotEmpty()) " ${d[4]}:${d[5]}" else ""
}

@Composable
fun AreaDialog(app: AppModel, image: Bitmap, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    suspend fun file() = withContext(Dispatchers.IO) {
        app.files.shareFile("fdp-area.png").also { f -> f.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tool_area)) },
        text = { Image(image.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 360.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant)) },
        confirmButton = {
            TextButton({
                scope.launch {
                    val uri = app.files.shareUri(file())
                    clipboard.setClipEntry(ClipEntry(ClipData.newUri(context.contentResolver, "FDP", uri)))
                    onDismiss()
                }
            }) { Text(stringResource(R.string.copy)) }
        },
        dismissButton = {
            TextButton({ scope.launch { share(context, app.files.shareUri(file()), "image/png"); onDismiss() } }) { Text(stringResource(R.string.share)) }
        },
    )
}
