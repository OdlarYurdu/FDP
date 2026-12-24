package az.odlaryurdu.fdp.ui

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowRightAlt
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.StickyNote2
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Approval
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FormatStrikethrough
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Polyline
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.AnnotStyle
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.SearchOptions
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.Speech
import az.odlaryurdu.fdp.reader.Tool
import az.odlaryurdu.fdp.web.FormulaDraft
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---- Search -----------------------------------------------------------------------------------

@Composable
fun SearchBar(model: ReaderModel, onList: () -> Unit, onClose: () -> Unit) {
    val s = model.search
    var text by remember { mutableStateOf(TextFieldValue(s.query, TextRange(s.query.length))) }
    var options by remember { mutableStateOf(s.options) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { if (s.query.isEmpty()) focus.requestFocus() }
    LaunchedEffect(text.text, options) {
        if (text.text == model.search.query && options == model.search.options) return@LaunchedEffect
        // Wait for a pause in typing.
        delay(300)
        model.find(text.text, options)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.close, onClick = onClose)
            TextField(
                text, { text = it }, Modifier.weight(1f).focusRequester(focus), singleLine = true, isError = s.badPattern,
                placeholder = { Text(stringResource(R.string.search_hint)) },
                trailingIcon = {
                    when {
                        s.running -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        s.query.isNotEmpty() -> Text(
                            if (s.hits.isEmpty()) "0" else "${s.current + 1}/${s.hits.size}" + if (s.more) "+" else "", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelMedium,
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    if (text.text == model.search.query) model.nextHit(1) else model.find(text.text, options)
                }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, errorContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            IconAction(Icons.Rounded.KeyboardArrowUp, R.string.previous, s.hits.isNotEmpty()) { model.nextHit(-1) }
            IconAction(Icons.Rounded.KeyboardArrowDown, R.string.next, s.hits.isNotEmpty()) { model.nextHit(1) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (s.hits.isNotEmpty()) FilterChip(false, onList, { Text(stringResource(R.string.search_list)) }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, null, Modifier.size(18.dp)) })
            @Composable
            fun chip(label: Int, on: Boolean, change: SearchOptions) = FilterChip(on, { options = change }, { Text(stringResource(label)) })
            chip(R.string.search_case, options.matchCase, options.copy(matchCase = !options.matchCase))
            chip(R.string.search_diacritics, options.ignoreDiacritics, options.copy(ignoreDiacritics = !options.ignoreDiacritics))
            chip(R.string.search_regex, options.regex, options.copy(regex = !options.regex))
        }
        if (s.badPattern) Text(stringResource(R.string.search_bad_pattern), Modifier.padding(16.dp, 0.dp, 16.dp, 6.dp), MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

// ---- Floating actions -------------------------------------------------------------------------

/** Places the actions above [target] (px on screen), or below it when there is no room. */
@Composable
private fun BoxScope.Floating(target: () -> PRect?, content: @Composable () -> Unit) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, spring(dampingRatio = 0.75f, stiffness = 600f)) }
    Surface(
        Modifier.align(Alignment.TopStart).padding(horizontal = 8.dp).layout { measurable, constraints ->
            val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(constraints.maxWidth, constraints.maxHeight) {
                // Read here, a movement of the page only places the bar again.
                val target = target() ?: return@layout
                val gap = 14.dp.roundToPx()
                val x = (target.centerX - p.width / 2).roundToInt().coerceIn(0, (constraints.maxWidth - p.width).coerceAtLeast(0))
                val above = target.y0.roundToInt() - p.height - gap
                val below = target.y1.roundToInt() + gap + 24.dp.roundToPx()
                val top = BAR_HEIGHT.roundToPx() + 32.dp.roundToPx()
                val limit = constraints.maxHeight - p.height - BAR_HEIGHT.roundToPx() * 2
                p.place(x, if (above >= top) above.coerceAtMost(limit) else below.coerceIn(top, limit.coerceAtLeast(top)))
            }
        }.graphicsLayer {
            alpha = shown.value.coerceIn(0f, 1f)
            scaleX = 0.9f + 0.1f * shown.value
            scaleY = scaleX
        },
        PANEL_SHAPE, MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) { content() }
}

@Composable
fun BoxScope.SelectionBar(model: ReaderModel, speech: Speech, onSearch: (String) -> Unit) {
    val s = model.selection ?: return
    if (model.tool.marksText) return
    val vp = model.viewport
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val area = remember(s) { s.quads.map { it.bounds }.reduce(PRect::union) }
    Floating({ vp.visibleBoxes().firstOrNull { it.page == s.page }?.let { vp.toScreen(it, area) } }) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            if (model.canCopy) IconAction(Icons.Rounded.ContentCopy, R.string.copy) {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, s.text))) }
                model.clearSelection()
            }
            if (model.canAnnotate) {
                for (t in listOf(Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT)) {
                    IconAction(t.icon, t.label, tint = Color(model.settings.style(t).color)) { model.markSelection(t) }
                }
            }
            IconAction(Icons.Rounded.SelectAll, R.string.select_page) { model.selectPage(s.page) }
            IconAction(Icons.Rounded.Search, R.string.search) {
                onSearch(s.text.lineSequence().first().trim())
                model.clearSelection()
            }
            IconAction(Icons.AutoMirrored.Rounded.VolumeUp, R.string.read_aloud) {
                speech.readText(s.text, model.settings.speechRate) { model.say(R.string.msg_no_speech) }
            }
            if (model.canCopy) IconAction(Icons.Rounded.Share, R.string.share) { shareText(context, s.text) }
        }
    }
}

/** Colour, text and delete for the annotation that was tapped. */
@Composable
fun BoxScope.AnnotationActions(model: ReaderModel) {
    val a = model.selectedAnnot ?: return
    val vp = model.viewport
    var styling by remember(a.id) { mutableStateOf(false) }
    var writing by remember(a.id) { mutableStateOf(false) }
    val canStyle = (a.kind != AnnotKind.STAMP || a.formula != null) && a.kind != AnnotKind.REDACT && a.kind != AnnotKind.FILE
    Floating({ if (model.carried != null) null else vp.visibleBoxes().firstOrNull { it.page == a.id.page }?.let { vp.toScreen(it, a.rect) } }) {
        Column(Modifier.widthIn(max = 360.dp)) {
            if (a.contents.isNotBlank() && a.kind != AnnotKind.FREE_TEXT && a.formula == null) {
                Text(a.contents, Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 8)
                if (a.author.isNotBlank()) Text(a.author, Modifier.padding(horizontal = 16.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (canStyle && !a.locked) IconAction(Icons.Rounded.Palette, R.string.style) { styling = true }
                if (!a.locked && a.formula != null) IconAction(Icons.Rounded.Edit, R.string.formula) { model.formula = FormulaDraft(a.id, a.formula) }
                else if (!a.locked) IconAction(Icons.Rounded.Edit, if (a.kind == AnnotKind.FREE_TEXT) R.string.edit_text else R.string.comment) { writing = true }
                if (!a.locked) IconAction(Icons.Rounded.Delete, R.string.delete) { model.deleteAnnot(a.id) }
                IconAction(Icons.Rounded.Close, R.string.close, onClick = model::deselect)
            }
        }
    }
    if (writing) PromptDialog(stringResource(a.kind.label()), a.contents, { writing = false }, singleLine = false) {
        writing = false
        model.setContents(a.id, it)
    }
    if (styling) {
        val style = AnnotStyle(a.color ?: AnnotStyle().color, a.fillColor, a.opacity, a.borderWidth ?: 1f, a.fontSize ?: 14f)
        Sheet({ styling = false }, stringResource(R.string.style)) {
            StyleControls(
                style, hasWidth = a.borderWidth != null && a.kind in WIDTH_KINDS, hasFill = a.kind in FILL_KINDS, hasSize = a.kind == AnnotKind.FREE_TEXT,
                hasOpacity = a.kind != AnnotKind.TEXT && a.formula == null, onChange = model::restyleSelected,
            )
        }
    }
}

private val WIDTH_KINDS = setOf(AnnotKind.INK, AnnotKind.LINE, AnnotKind.SQUARE, AnnotKind.CIRCLE, AnnotKind.POLYGON, AnnotKind.POLYLINE)
private val FILL_KINDS = setOf(AnnotKind.SQUARE, AnnotKind.CIRCLE, AnnotKind.POLYGON)

@Composable
private fun StyleControls(
    style: AnnotStyle, hasWidth: Boolean, hasFill: Boolean, hasSize: Boolean, hasOpacity: Boolean, onChange: (AnnotStyle) -> Unit,
) = Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(4.dp)) {
    StyleSample(style, hasWidth, hasFill, hasSize)
    ColorRow(style.color, { onChange(style.copy(color = it!!)) })
    if (hasFill) {
        Text(stringResource(R.string.fill), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ColorRow(style.fillColor, { onChange(style.copy(fillColor = it)) }, allowNone = true)
    }
    if (hasWidth) ValueSlider(R.string.width, style.width, 0.5f..16f, ::points) { onChange(style.copy(width = it)) }
    if (hasSize) ValueSlider(R.string.text_size, style.fontSize, 6f..72f, ::points) { onChange(style.copy(fontSize = it.roundToInt().toFloat())) }
    if (hasOpacity) ValueSlider(R.string.opacity, style.opacity, 0.1f..1f, ::percent) { onChange(style.copy(opacity = it)) }
}

/** Shows what comes out before anything is drawn. */
@Composable
private fun StyleSample(style: AnnotStyle, hasWidth: Boolean, hasFill: Boolean, hasSize: Boolean) {
    val color = Color(style.color).copy(alpha = style.opacity)
    Box(Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)), Alignment.Center) {
        if (hasSize) Text("Aə", color = color, fontSize = style.fontSize.sp, maxLines = 1)
        else Canvas(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 16.dp)) {
            val width = (if (hasWidth) style.width else 10f).dp.toPx()
            if (hasFill) {
                style.fillColor?.let { drawRoundRect(Color(it).copy(alpha = style.opacity), cornerRadius = CornerRadius(4.dp.toPx())) }
                drawRoundRect(color, cornerRadius = CornerRadius(4.dp.toPx()), style = Stroke(width))
            } else {
                val wave = Path().apply {
                    moveTo(0f, size.height * 0.7f)
                    cubicTo(size.width * 0.3f, -size.height * 0.5f, size.width * 0.6f, size.height * 1.5f, size.width, size.height * 0.3f)
                }
                drawPath(wave, color, style = Stroke(width, cap = StrokeCap.Round))
            }
        }
    }
}

// ---- Annotation tools -------------------------------------------------------------------------

val Tool.icon: ImageVector
    get() = when (this) {
        Tool.HIGHLIGHT -> Icons.Rounded.BorderColor
        Tool.UNDERLINE -> Icons.Rounded.FormatUnderlined
        Tool.SQUIGGLY -> SquigglyIcon
        Tool.STRIKEOUT -> Icons.Rounded.FormatStrikethrough
        Tool.INK -> Icons.Rounded.Gesture
        Tool.ERASER -> EraserIcon
        Tool.TEXT -> Icons.Rounded.TextFields
        Tool.NOTE -> Icons.AutoMirrored.Rounded.StickyNote2
        Tool.LINE -> Icons.Rounded.HorizontalRule
        Tool.ARROW -> Icons.AutoMirrored.Rounded.ArrowRightAlt
        Tool.RECTANGLE -> Icons.Rounded.CropSquare
        Tool.ELLIPSE -> Icons.Rounded.RadioButtonUnchecked
        Tool.POLYGON -> Icons.Rounded.Polyline
        Tool.STAMP -> Icons.Rounded.Approval
        else -> Icons.Rounded.Edit
    }

val Tool.label: Int
    get() = when (this) {
        Tool.ERASER -> R.string.tool_eraser
        Tool.ARROW -> R.string.tool_arrow
        else -> kind?.label() ?: R.string.annotation
    }

/** Okular's quick annotation bar: one tap picks a tool, a second tap opens its settings. */
@Composable
fun AnnotationBar(model: ReaderModel, onStamps: () -> Unit, onClose: () -> Unit) {
    var settings by remember { mutableStateOf(false) }
    val tool = model.tool
    Column {
        AnimatedVisibility(tool.hasColor) {
            Row(Modifier.padding(start = 12.dp, top = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val style = model.settings.style(tool)
                ColorRow(style.color, { model.settings.setStyle(tool, style.copy(color = it!!)) }, Modifier.weight(1f))
                IconAction(Icons.Rounded.Tune, R.string.style) { settings = true }
            }
        }
        if (tool == Tool.POLYGON && model.polygon != null) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.hint_polygon), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                IconAction(Icons.Rounded.Check, R.string.done, onClick = model::finishPolygon)
            }
        }
        Row(Modifier.height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                for (t in ANNOTATION_TOOLS) {
                    val name = stringResource(t.label)
                    val on = t == tool
                    val scheme = MaterialTheme.colorScheme
                    val back by animateColorAsState(if (on) scheme.primaryContainer else scheme.primaryContainer.copy(alpha = 0f), label = "tool")
                    Box(
                        Modifier.padding(2.dp).size(44.dp).clip(RoundedCornerShape(14.dp)).background(back)
                            .clickable(role = Role.RadioButton) {
                                when {
                                    t == Tool.STAMP -> {
                                        model.choose(t)
                                        onStamps()
                                    }
                                    on && t.hasColor -> settings = true
                                    else -> model.choose(t)
                                }
                            }
                            .semantics { contentDescription = name; selected = on },
                        Alignment.Center,
                    ) {
                        Icon(t.icon, null, tint = if (on) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
                        // What the tool will draw with.
                        if (t.hasColor) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(16.dp, 3.dp).clip(CircleShape).background(Color(model.settings.style(t).color)))
                    }
                }
                IconAction(Icons.Rounded.Functions, R.string.formula, tint = MaterialTheme.colorScheme.onSurfaceVariant) { model.formula = FormulaDraft() }
            }
            IconAction(Icons.Rounded.Close, R.string.done, onClick = onClose)
        }
    }
    if (settings) Sheet({ settings = false }, stringResource(tool.label)) {
        val style = model.settings.style(tool)
        StyleControls(style, tool.hasWidth, tool.hasFill, tool == Tool.TEXT, hasOpacity = tool != Tool.NOTE) { model.settings.setStyle(tool, it) }
    }
}

private val ANNOTATION_TOOLS = listOf(
    Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY, Tool.INK, Tool.ERASER, Tool.TEXT, Tool.NOTE,
    Tool.ARROW, Tool.LINE, Tool.RECTANGLE, Tool.ELLIPSE, Tool.POLYGON, Tool.STAMP,
)

// ---- Reading aloud ----------------------------------------------------------------------------

@Composable
fun SpeechBar(speech: Speech, model: ReaderModel) {
    AnimatedVisibility(speech.state != Speech.State.OFF) {
        Surface(Modifier.padding(12.dp).widthIn(max = 520.dp).fillMaxWidth(), RoundedCornerShape(24.dp), MaterialTheme.colorScheme.primaryContainer, shadowElevation = 4.dp) {
            Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp)) {
                Text(speech.sentence, Modifier.padding(top = 8.dp, end = 12.dp), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                ValueSlider(R.string.speed, model.settings.speechRate, 0.5f..2.5f, { "%.1f×".format(it) }, Modifier.padding(end = 12.dp)) {
                    model.settings.speechRate = it
                    speech.changeRate(it)
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                    IconAction(Icons.Rounded.FastRewind, R.string.previous) { speech.skip(-1) }
                    val paused = speech.state == Speech.State.PAUSED
                    IconAction(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (paused) R.string.play else R.string.pause) { speech.togglePause() }
                    IconAction(Icons.Rounded.FastForward, R.string.next) { speech.skip(1) }
                    IconAction(Icons.Rounded.Stop, R.string.stop) { speech.stop() }
                }
            }
        }
    }
}
