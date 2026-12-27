package az.odlaryurdu.fdp.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.word.SLIDES_TYPES
import az.odlaryurdu.fdp.word.SlidesModel

/** Changes the text of a presentation: a tap chooses it on the slide, and the slide follows what is written below. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SlidesScreen(app: AppModel, model: SlidesModel) {
    val context = LocalContext.current
    var leaving by rememberSaveable { mutableStateOf(false) }
    val type = SLIDES_TYPES.getValue(model.extension)
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(type)) { to ->
        if (to != null) model.save(to, model.afterSave)
        model.afterSave = {}
    }
    fun saveCopy(then: () -> Unit = {}) {
        model.afterSave = then
        saveAs.launch(model.title.substringBeforeLast('.') + ".${model.extension}")
    }
    fun save(then: () -> Unit = {}) = if (model.canSaveInPlace()) model.save(then = then) else saveCopy(then)
    fun back() { if (model.isDirty) leaving = true else app.closeEditor() }

    BackHandler(onBack = ::back)
    BackHandler(model.chosen != null) { model.leave() }
    val phase = model.phase
    if (phase is SlidesModel.Phase.Failed) Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(56.dp), MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.damaged_title), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
        Text(phase.reason, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
        Button(model::retry) { Text(stringResource(R.string.try_again)) }
        TextButton(::back) { Text(stringResource(R.string.back)) }
    } else Column(Modifier.fillMaxSize().imePadding()) {
        val cramped = WindowInsets.isImeVisible && LocalConfiguration.current.screenHeightDp < 480
        if (cramped) Spacer(Modifier.statusBarsPadding()) else Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 3.dp) {
            TopBar(model, ::back, ::save, { saveCopy() }) { model.share { share(context, app.files.shareUri(it), type) } }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(if (MaterialTheme.colorScheme.isBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainerHighest)) {
            // The view belongs to the document, not to this screen: after a rotation the same one comes back.
            key(model.page) {
                AndroidView({ model.page.apply { (parent as? ViewGroup)?.removeView(this) } }, Modifier.fillMaxSize())
            }
            if (phase == SlidesModel.Phase.Loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 6.dp) {
            Box(Modifier.navigationBarsPadding()) {
                AnimatedContent(model.chosen != null, label = "panel") { writing -> if (writing) model.chosen?.let { WritePanel(model, it) } else Slides(model) }
            }
        }
    }

    model.busy?.let {
        AlertDialog(onDismissRequest = {}, title = { Text(stringResource(it)) }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
    }
    if (leaving) UnsavedDialog({ leaving = false }, onDiscard = app::closeEditor) { save(app::closeEditor) }
    NextDialog(app, ::save)
}

@Composable
private fun TopBar(model: SlidesModel, onBack: () -> Unit, onSave: () -> Unit, onSaveCopy: () -> Unit, onShare: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val ready = model.phase == SlidesModel.Phase.Ready
    Row(Modifier.statusBarsPadding().height(BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = onBack)
        Text(
            (if (model.isDirty) "• " else "") + model.title, Modifier.weight(1f).padding(horizontal = 4.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
        )
        IconAction(Icons.AutoMirrored.Rounded.Undo, R.string.undo, model.canUndo, onClick = model::undo)
        // On a narrow screen only what can be used now, or nothing is left for the name.
        if (model.canRedo || LocalConfiguration.current.screenWidthDp >= 480) IconAction(Icons.AutoMirrored.Rounded.Redo, R.string.redo, model.canRedo, onClick = model::redo)
        if (model.isDirty) IconAction(Icons.Rounded.Save, R.string.save, ready, tint = MaterialTheme.colorScheme.primary, onClick = onSave)
        Box {
            IconAction(Icons.Rounded.MoreVert, R.string.more, ready) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.save_as)) }, { menu = false; onSaveCopy() })
                DropdownMenuItem({ Text(stringResource(R.string.share)) }, { menu = false; onShare() })
            }
        }
    }
}

/** From slide to slide, while no text is chosen. */
@Composable
private fun Slides(model: SlidesModel) = Row(Modifier.fillMaxWidth().heightIn(min = BAR_HEIGHT).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    val ready = model.phase == SlidesModel.Phase.Ready
    IconAction(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, R.string.previous, ready && model.slide > 0) { model.show(model.slide - 1) }
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        if (ready) {
            Text(stringResource(R.string.n_of_m, model.slide + 1, model.count), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(if (model.texts > 0) R.string.slides_hint else R.string.slides_no_text), color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, maxLines = 2, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    IconAction(Icons.AutoMirrored.Rounded.KeyboardArrowRight, R.string.next, ready && model.slide < model.count - 1) { model.show(model.slide + 1) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WritePanel(model: SlidesModel, chosen: SlidesModel.Chosen) = Column(Modifier.fillMaxWidth().padding(8.dp), Arrangement.spacedBy(4.dp)) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(chosen) { focus.requestFocus() }
    val isLow = LocalConfiguration.current.screenHeightDp < 480

    @Composable
    fun field(modifier: Modifier, lines: Int) = OutlinedTextField(
        chosen.value, model::write, modifier.focusRequester(focus).testTag("slide-text"), textStyle = MaterialTheme.typography.bodyLarge, maxLines = lines, shape = RoundedCornerShape(16.dp),
    )
    if (!isLow) field(Modifier.fillMaxWidth(), 5)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // On a phone held sideways the keyboard leaves room for one row.
        if (isLow) field(Modifier.weight(1f), if (WindowInsets.isImeVisible) 1 else 3)
        IconAction(Icons.Rounded.KeyboardArrowUp, R.string.slides_text_before, model.texts > 1) { model.next(-1) }
        IconAction(Icons.Rounded.KeyboardArrowDown, R.string.slides_text_after, model.texts > 1) { model.next(1) }
        if (!isLow) Spacer(Modifier.weight(1f))
        FilledIconButton(model::leave, Modifier.size(48.dp)) { Icon(Icons.Rounded.Check, stringResource(R.string.done)) }
    }
}
