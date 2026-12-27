package az.odlaryurdu.fdp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.reader.ReaderModel

val TABS_HEIGHT = 48.dp

/** The names of all open documents. A tap goes to one of them; only the one on the screen can be closed here, so that its changes are in sight when one is asked about them. */
@Composable
fun DocumentTabs(app: AppModel, model: ReaderModel, onClose: () -> Unit, onOpen: () -> Unit) {
    val at = app.readers.indexOf(model).coerceAtLeast(0)
    // The one before stays in sight, too.
    val list = rememberLazyListState((at - 1).coerceAtLeast(0))
    LaunchedEffect(at, app.readers.size) { list.animateScrollToItem((at - 1).coerceAtLeast(0)) }
    Row(Modifier.height(TABS_HEIGHT).fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f).fillMaxHeight().selectableGroup(), list, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(app.readers) { doc -> DocumentTab(doc, doc === model, onClose) { app.switchTo(doc) } }
        }
        IconAction(Icons.Rounded.Add, R.string.open_another, onClick = onOpen)
    }
}

@Composable
private fun DocumentTab(doc: ReaderModel, isShown: Boolean, onClose: () -> Unit, onChoose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val on = if (isShown) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    Row(
        Modifier.fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(if (isShown) scheme.secondaryContainer else scheme.surfaceContainerHighest.copy(alpha = 0.6f))
            .selectable(isShown, role = Role.Tab, onClick = onChoose).testTag("document-tab").padding(start = 12.dp, end = if (isShown) 0.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = if (doc.word == null) Icons.Rounded.PictureAsPdf else if (doc.isSlides) Icons.Rounded.Slideshow else if (doc.isTable) Icons.Rounded.TableChart else Icons.Rounded.Description
        Icon(icon, null, Modifier.size(18.dp), on)
        Text((if (doc.isDirty) "• " else "") + doc.title, Modifier.padding(start = 6.dp).widthIn(max = 150.dp), on, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        if (isShown) {
            val name = stringResource(R.string.close_document, doc.title)
            Icon(
                Icons.Rounded.Close, null,
                Modifier.fillMaxHeight().width(40.dp).clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = name }.padding(horizontal = 11.dp), on,
            )
        }
    }
}

/** The documents of the home screen, to open one more beside those that are open. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun OpenSheet(app: AppModel, onDismiss: () -> Unit, onPick: () -> Unit) = ModalBottomSheet(
    onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), scrimColor = BottomSheetDefaults.ScrimColor,
) {
    val scheme = MaterialTheme.colorScheme
    val entries = app.library.entries.filter { it.uri != app.reader?.uri?.toString() }
    LazyColumn(
        Modifier.semantics { testTagsAsResourceId = true }.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
    ) {
        item {
            Text(stringResource(R.string.open_another), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge)
            ChoiceCard(Icons.Rounded.FolderOpen, stringResource(R.string.choose_file), stringResource(R.string.choose_file_hint)) { onDismiss(); onPick() }
        }
        items(entries, { it.uri }) { e ->
            val open = app.readers.firstOrNull { it.uri.toString() == e.uri }
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 3.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button) {
                    onDismiss()
                    if (open != null) app.switchTo(open) else app.open(e.uri.toUri())
                }.testTag("document").padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Thumbnail(app, e, Modifier.width(42.dp).height(56.dp))
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(e.title, color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    Text(timeAgo(e.openedAt), Modifier.padding(top = 2.dp), scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                if (open != null) Icon(Icons.Rounded.CheckCircle, stringResource(R.string.already_open), tint = scheme.primary)
            }
        }
    }
}
