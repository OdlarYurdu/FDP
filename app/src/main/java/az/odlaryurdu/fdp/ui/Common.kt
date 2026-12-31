package az.odlaryurdu.fdp.ui

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Colours offered for annotations and text, with names for screen readers. */
val PALETTE = listOf(
    0xFFFFD54F to R.string.color_yellow, 0xFFFF8A65 to R.string.color_orange, 0xFFE53935 to R.string.color_red,
    0xFFEC407A to R.string.color_pink, 0xFF8E24AA to R.string.color_purple, 0xFF1E88E5 to R.string.color_blue,
    0xFF26C6DA to R.string.color_cyan, 0xFF43A047 to R.string.color_green, 0xFF9CCC65 to R.string.color_lime,
    0xFF795548 to R.string.color_brown, 0xFF757575 to R.string.color_gray, 0xFF212121 to R.string.color_black, 0xFFFFFFFF to R.string.color_white,
).map { (c, name) -> c.toInt() to name }

@Composable
fun ColorRow(selected: Int?, onSelect: (Int?) -> Unit, modifier: Modifier = Modifier, allowNone: Boolean = false) {
    // A colour that is not in the palette, such as that of printed text, is offered first.
    val other = remember { selected?.or(0xFF shl 24)?.takeIf { s -> PALETTE.none { (it.first xor s) and 0xFFFFFF == 0 } } }
    val scroll = rememberScrollState()
    val step = with(LocalDensity.current) { 46.dp.roundToPx() }
    // Another tool brings its own colour, which may be further along the row than one sees.
    LaunchedEffect(selected) {
        withFrameNanos { }
        val at = PALETTE.indexOfFirst { (argb, _) -> selected != null && (argb xor selected) and 0xFFFFFF == 0 }
        val start = (at + (if (other != null) 1 else 0) + if (allowNone) 1 else 0) * step
        if (at >= 0 && start !in scroll.value..scroll.value + scroll.viewportSize - step) scroll.animateScrollTo((start - 2 * step).coerceAtLeast(0))
    }
    Row(modifier.horizontalScroll(scroll), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        if (other != null) Dot(Color(other), stringResource(R.string.color_current), (selected ?: 0) and 0xFFFFFF == other and 0xFFFFFF) { onSelect(other) }
        if (allowNone) Dot(null, stringResource(R.string.color_none), selected == null) { onSelect(null) }
        PALETTE.forEach { (argb, name) ->
            Dot(Color(argb), stringResource(name), selected?.and(0xFFFFFF) == argb and 0xFFFFFF) { onSelect(argb) }
        }
    }
}

@Composable
fun Dot(color: Color?, name: String, isSelected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name; selected = isSelected },
        Alignment.Center,
    ) {
        Box(
            Modifier.size(if (isSelected) 34.dp else 28.dp).clip(CircleShape).background(color ?: scheme.surface)
                .border(if (isSelected) 2.5.dp else 1.dp, if (isSelected) scheme.primary else scheme.outlineVariant, CircleShape),
            Alignment.Center,
        ) {
            val mark = if ((color ?: scheme.surface).luminance() > 0.5f) Color.Black else Color.White
            if (color == null) Icon(Icons.Rounded.Block, null, Modifier.size(18.dp), scheme.onSurfaceVariant)
            else if (isSelected) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), mark)
        }
    }
}

/** A slider that reports its value once the finger lifts, so that dragging makes one undo step. */
@Composable
fun ValueSlider(
    @StringRes label: Int, value: Float, range: ClosedFloatingPointRange<Float>, text: (Float) -> String, modifier: Modifier = Modifier,
    onChange: (Float) -> Unit,
) {
    var now by remember(value) { mutableFloatStateOf(value) }
    val name = stringResource(label)
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(now, { now = it }, Modifier.weight(1f).semantics { contentDescription = name }, valueRange = range, onValueChangeFinished = { onChange(now) })
        // As wide for every number, or the slider would move under the finger.
        Text(text(now), Modifier.widthIn(min = 38.dp), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.End, maxLines = 1)
    }
}

fun percent(v: Float) = "${(v * 100).roundToInt()}%"
fun points(v: Float) = if (v < 10) "%.1f".format(v) else v.roundToInt().toString()

/** Gives way a little under the finger. */
@Composable
fun Modifier.sinking(touch: InteractionSource): Modifier {
    val pressed by touch.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

/** Corners of everything that lies on top of a page. */
val PANEL_SHAPE = RoundedCornerShape(24.dp)

/** A bar that floats over the page. A fine line keeps it apart from pages of its own colour. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier, PANEL_SHAPE, if (scheme.isBlack) scheme.surfaceContainerHigh else scheme.surfaceContainerLow,
        shadowElevation = 4.dp, border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.6f)),
    ) { Box(Modifier.animateContentSize()) { content() } }
}

/** Appears only when something takes long enough to be noticed: most documents are there before that. */
@Composable
fun Waiting() {
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(250)
        late = true
    }
    if (late) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
}

/** The name of a button that has little room. Before a word is cut or broken in two, the letters get smaller. */
@Composable
fun Label(text: Int, color: Color, style: TextStyle, modifier: Modifier = Modifier, maxLines: Int = 1, minLines: Int = 1) = Text(
    stringResource(text), modifier, color, autoSize = remember(style.fontSize) { WholeWords(style.fontSize) }, style = style, textAlign = TextAlign.Center,
    overflow = TextOverflow.Ellipsis, maxLines = maxLines, minLines = minLines,
)

private data class WholeWords(private val largest: TextUnit) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        fun fits(size: TextUnit): Boolean {
            val r = performLayout(constraints, text, size)
            if (r.hasVisualOverflow || r.isLineEllipsized(r.lineCount - 1)) return false
            // Drawn, a line may be a little wider than it was measured.
            if ((0 until r.lineCount).any { r.getLineRight(it) - r.getLineLeft(it) > constraints.maxWidth - 2.dp.toPx() }) return false
            return (0 until r.lineCount - 1).all { val end = r.getLineEnd(it); end !in 1 until text.length || !text[end - 1].isLetter() || !text[end].isLetter() }
        }
        return (20 downTo 10).map { largest * (it / 20f) }.firstOrNull(::fits) ?: largest * 0.5f
    }
}

/** One of a few, side by side. The mark slides to what is chosen. */
@Composable
fun <T> Segments(options: List<Pair<T, Int>>, selected: T, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val at by animateFloatAsState(options.indexOfFirst { it.first == selected }.coerceAtLeast(0).toFloat(), spring(stiffness = Spring.StiffnessMediumLow), label = "segment")
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.fillMaxWidth().clip(shape).background(scheme.surfaceContainerHighest).padding(4.dp)
            .drawBehind {
                val w = size.width / options.size
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - (at + 1) * w else at * w
                drawRoundRect(scheme.primary, Offset(left, 0f), Size(w, size.height), CornerRadius(10.dp.toPx()))
            }
            .selectableGroup(),
    ) {
        options.forEach { (value, label) ->
            val on = value == selected
            val color by animateColorAsState(if (on) scheme.onPrimary else scheme.onSurfaceVariant, label = "segment text")
            Box(
                Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).selectable(on, role = Role.RadioButton) { onSelect(value) }.padding(horizontal = 4.dp),
                Alignment.Center,
            ) { Label(label, color, MaterialTheme.typography.labelLarge, maxLines = 2) }
        }
    }
}

/** A large choice with its picture and what it does. */
@Composable
fun ChoiceCard(icon: ImageVector, label: String, supporting: String, enabled: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val alpha = if (enabled) 1f else 0.38f
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(scheme.surfaceContainerHighest.copy(alpha = 0.6f))
            .clickable(enabled, role = Role.Button, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(scheme.primaryContainer.copy(alpha = alpha)), Alignment.Center) {
            Icon(icon, null, tint = scheme.onPrimaryContainer.copy(alpha = alpha))
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(label, color = scheme.onSurface.copy(alpha = alpha), style = MaterialTheme.typography.titleMedium)
            Text(supporting, Modifier.padding(top = 2.dp), scheme.onSurfaceVariant.copy(alpha = alpha), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** @param clear leaves the page behind the sheet in full light, for settings whose effect one wants to watch */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onDismiss: () -> Unit, title: String? = null, clear: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = if (clear) Color.Transparent else BottomSheetDefaults.ScrimColor,
    ) {
        Column(Modifier.semantics { testTagsAsResourceId = true }.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp).navigationBarsPadding()) {
            if (title != null) Text(title, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
fun SheetSection(@StringRes title: Int) {
    Text(
        stringResource(title), Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
fun SwitchRow(@StringRes label: Int, checked: Boolean, onChange: (Boolean) -> Unit, @StringRes hint: Int? = null, enabled: Boolean = true) {
    val alpha = if (enabled) 1f else 0.38f
    ListItem(
        headlineContent = { Text(stringResource(label), color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)) },
        supportingContent = hint?.let { { Text(stringResource(it)) } },
        trailingContent = { Switch(checked, null, enabled = enabled) },
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(horizontal = 8.dp),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
fun ActionRow(icon: ImageVector, label: String, supporting: String? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = supporting?.let { { Text(it) } },
        leadingContent = { Icon(icon, null) },
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
fun IconAction(icon: ImageVector, @StringRes label: Int, enabled: Boolean = true, tint: Color? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val name = stringResource(label)
    IconButton(onClick, modifier, enabled) {
        Icon(icon, name, tint = tint ?: LocalContentColor.current)
    }
}

@Composable
fun ConfirmDialog(title: String, text: String?, confirm: String, onDismiss: () -> Unit, dangerous: Boolean = false, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = text?.let { { Text(it, Modifier.verticalScroll(rememberScrollState())) } },
        confirmButton = {
            TextButton({ onDismiss(); onConfirm() }) { Text(confirm, color = if (dangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Passwords must not be written anywhere, not even for a rotation. */
private val forgetful = Saver<TextFieldValue, String>({ null }, { TextFieldValue(it) })

/** Asks for one piece of text. */
@Composable
fun PromptDialog(
    title: String, initial: String, onDismiss: () -> Unit, singleLine: Boolean = true, password: Boolean = false, number: Boolean = false,
    label: String? = null, error: String? = null, maxLength: Int = 0, allowEmpty: Boolean = true, confirm: String = stringResource(R.string.ok),
    extra: (@Composable () -> Unit)? = null, onConfirm: (String) -> Unit,
) {
    var value by rememberSaveable(stateSaver = if (password) forgetful else TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial, TextRange(if (number) 0 else initial.length, initial.length))) }
    var hidden by remember { mutableStateOf(password) }
    val focus = remember { FocusRequester() }
    val valid = allowEmpty || value.text.isNotBlank()
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The buttons must not be behind the keyboard. On a phone held sideways it leaves room for little more than the text.
    val density = LocalDensity.current
    val room = LocalWindowInfo.current.containerDpSize.height - with(density) { (WindowInsets.safeDrawing.getTop(this) + WindowInsets.safeDrawing.getBottom(this)).toDp() }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.heightIn(max = (room - 8.dp).coerceAtLeast(200.dp)),
        title = if (room < 180.dp) null else ({ Text(title) }),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value, { if (maxLength <= 0 || it.text.length <= maxLength) value = it },
                    Modifier.fillMaxWidth().focusRequester(focus).heightIn(max = 280.dp),
                    label = label?.let { { Text(it) } },
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else 3,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
                    trailingIcon = if (password) {
                        { IconAction(if (hidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, R.string.show_password) { hidden = !hidden } }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = if (password) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                        keyboardType = if (password) KeyboardType.Password else if (number) KeyboardType.Number else KeyboardType.Text,
                        imeAction = if (singleLine) ImeAction.Done else ImeAction.Default,
                    ),
                    keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(value.text) }),
                )
                extra?.invoke()
            }
        },
        confirmButton = { TextButton({ onConfirm(value.text) }, enabled = valid) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** "5 minutes ago", but never "0 minutes ago". */
@Composable
fun timeAgo(time: Long): String =
    if (System.currentTimeMillis() - time < DateUtils.MINUTE_IN_MILLIS) stringResource(R.string.just_now)
    else DateUtils.getRelativeTimeSpanString(time).toString()

/** Keeps clear of what is beside the content: a camera hole or, in landscape, the navigation buttons. */
@Composable
fun Modifier.sideInsetsPadding(): Modifier = windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))

/** A document that cannot be shown: [reason] in plain words, and what the system calls it only for who asks. The [buttons] lead away. */
@Composable
fun NotOpened(@StringRes reason: Int, detail: String?, buttons: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(56.dp), MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.damaged_title), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(reason), Modifier.padding(vertical = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        buttons()
        if (!detail.isNullOrBlank()) {
            var isOpen by rememberSaveable { mutableStateOf(false) }
            if (isOpen) Text(detail, Modifier.padding(top = 12.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            else TextButton({ isOpen = true }) { Text(stringResource(R.string.details)) }
        }
    }
