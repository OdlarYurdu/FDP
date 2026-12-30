package az.odlaryurdu.fdp.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.reader.ReaderModel
import kotlinx.coroutines.launch

/** All pages at a glance: reorder by dragging, select to rotate, copy, extract or delete. */
@Composable
fun PagesScreen(app: AppModel, model: ReaderModel, onClose: () -> Unit) {
    var selected by rememberSaveable(stateSaver = listSaver<Set<Int>, Int>(save = { it.toList() }, restore = { it.toSet() })) { mutableStateOf(emptySet()) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf<Uri?>(null) }
    var wrong by remember { mutableStateOf(false) }
    val at = selected.maxOrNull()?.plus(1) ?: model.pageCount

    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { if (it.isNotEmpty()) model.pages.insertImages(at, it) }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from ->
        if (from != null) model.pages.insertDocument(at, from) { wrong = false; locked = from }
    }
    val extract = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { to ->
        if (to != null) model.copies.extractPages(selected.sorted(), to)
    }
    // Page numbers have changed after an edit.
    LaunchedEffect(model.pageCount) { selected = selected.filter { it < model.pageCount }.toSet() }
    BackHandler { if (selected.isNotEmpty()) selected = emptySet() else onClose() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.sideInsetsPadding().background(MaterialTheme.colorScheme.surface)) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.statusBarsPadding().height(BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (selected.isEmpty()) IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = onClose)
                    else IconAction(Icons.Rounded.Close, R.string.cancel) { selected = emptySet() }
                    Text(
                        if (selected.isEmpty()) stringResource(R.string.tool_pages) else stringResource(R.string.selected_n, selected.size),
                        Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = if (selected.isEmpty()) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    )
                    if (model.canUndo || model.canRedo) {
                        IconAction(Icons.AutoMirrored.Rounded.Undo, R.string.undo, model.canUndo, onClick = model::undo)
                        // Beside all of them a phone has no room for the name.
                        if (model.canRedo || LocalConfiguration.current.screenWidthDp >= 480) IconAction(Icons.AutoMirrored.Rounded.Redo, R.string.redo, model.canRedo, onClick = model::redo)
                    }
                    IconAction(Icons.Rounded.SelectAll, R.string.select_all) {
                        selected = if (selected.size == model.pageCount) emptySet() else (0 until model.pageCount).toSet()
                    }
                    IconAction(Icons.Rounded.Add, R.string.add_pages) { adding = true }
                }
            }
            PageGrid(model, selected, { p -> selected = if (p in selected) selected - p else selected + p }, { selected = emptySet() }, Modifier.weight(1f))
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                if (selected.isEmpty()) {
                    Text(stringResource(R.string.hint_pages), Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp, 14.dp), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Row(Modifier.navigationBarsPadding().height(BAR_HEIGHT).fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                        IconAction(Icons.AutoMirrored.Rounded.RotateLeft, R.string.rotate_left) { model.pages.rotate(selected, -90) }
                        IconAction(Icons.AutoMirrored.Rounded.RotateRight, R.string.rotate_right) { model.pages.rotate(selected, 90) }
                        IconAction(Icons.Rounded.ContentCopy, R.string.duplicate, selected.size == 1) { model.pages.duplicate(selected.first()) }
                        IconAction(Icons.Rounded.Upload, R.string.extract) { extract.launch(model.title.substringBeforeLast('.') + "-" + selected.minOf { it + 1 } + ".pdf") }
                        IconAction(Icons.Rounded.Delete, R.string.delete, selected.size < model.pageCount) { deleting = true }
                    }
                }
            }
        }
    }

    if (deleting) ConfirmDialog(stringResource(R.string.delete_pages, selected.size), null, stringResource(R.string.delete), { deleting = false }, dangerous = true) {
        model.pages.delete(selected)
        selected = emptySet()
    }
    if (adding) Sheet({ adding = false }, stringResource(R.string.add_pages)) {
        Text(stringResource(R.string.add_pages_at, at), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium)
        ActionRow(Icons.Rounded.InsertDriveFile, stringResource(R.string.blank_page)) { adding = false; model.pages.insertBlank(at) }
        ActionRow(Icons.Rounded.Image, stringResource(R.string.from_images)) {
            adding = false
            images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        ActionRow(Icons.Rounded.FileOpen, stringResource(R.string.from_pdf)) { adding = false; pdf.launch(arrayOf("application/pdf")) }
    }
    locked?.let { source ->
        PromptDialog(
            stringResource(R.string.password_needed), "", { locked = null }, password = true, allowEmpty = false, label = app.files.displayName(source),
            error = if (wrong) stringResource(R.string.password_wrong) else null,
        ) {
            locked = null
            model.pages.insertDocument(at, source, it) { wrong = true; locked = source }
        }
    }
}

@Composable
private fun PageGrid(model: ReaderModel, selected: Set<Int>, onToggle: (Int) -> Unit, onMoved: () -> Unit, modifier: Modifier) {
    val state = rememberLazyGridState(initialFirstVisibleItemIndex = (model.currentPage - 2).coerceAtLeast(0))
    // With its key a page keeps its card and its picture wherever it goes, while its number becomes another one.
    val read by produceState(model.pageKeys.isNotEmpty(), model) { model.readKeys(); value = true }
    if (!read) return Spacer(modifier)
    val keys = model.pageKeys.takeIf { it.size == model.pageCount && it.toSet().size == it.size }
    ReorderGrid(
        List(model.pageCount) { it }, keys ?: (model.pageCount to model.changes), state, "pages", modifier, key = { keys?.getOrNull(it) ?: it },
        onMove = { from, to ->
            onMoved()
            model.pages.move(from, to)
        },
    ) { i, page, place ->
        val name = stringResource(R.string.page_n, page + 1)
        val on = page in selected
        Column(
            place.clip(RoundedCornerShape(8.dp)).clickable { onToggle(page) }.semantics(mergeDescendants = true) { contentDescription = name; this.selected = on },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box {
                PageThumbnail(model, page, Modifier.fillMaxWidth(), on)
                if (on) Icon(Icons.Rounded.CheckCircle, null, Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp), MaterialTheme.colorScheme.primary)
            }
            Text("${i + 1}", Modifier.padding(4.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}
