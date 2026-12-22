package az.odlaryurdu.fdp.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.Screen
import az.odlaryurdu.fdp.data.LibraryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** File types MuPDF opens. All but PDF are for reading only. */
val OPEN_TYPES = arrayOf(
    "application/pdf", "application/epub+zip", "application/x-cbz", "application/vnd.comicbook+zip", "application/oxps",
    "application/vnd.ms-xpsdocument", "application/x-fictionbook+xml", "application/x-mobipocket-ebook", "application/octet-stream",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(app: AppModel) {
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<LibraryEntry?>(null) }
    val open = rememberLauncherForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: android.content.Context, input: Array<String>) =
            super.createIntent(context, input).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }) { it?.let(app::open) }
    val newTitle = stringResource(R.string.new_document) + ".pdf"
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { if (it.isNotEmpty()) app.createFromImages(newTitle, it) }
    val shown = app.library.entries.filter { query.isNullOrBlank() || it.title.contains(query!!, ignoreCase = true) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val q = query
                    if (q == null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(painterResource(R.drawable.ic_logo), null, Modifier.size(34.dp))
                        Text("FDP", Modifier.padding(start = 10.dp), fontWeight = FontWeight.Bold)
                    } else TextField(
                        q, { query = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(stringResource(R.string.search_files)) },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        ),
                    )
                },
                actions = {
                    if (app.library.entries.isNotEmpty()) {
                        if (query == null) IconAction(Icons.Rounded.Search, R.string.search) { query = "" } else IconAction(Icons.Rounded.Close, R.string.close) { query = null }
                    }
                    IconAction(Icons.Rounded.Settings, R.string.settings) { app.screen = Screen.SETTINGS }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton({ Text(stringResource(R.string.open_file)) }, { Icon(Icons.Rounded.FolderOpen, null) }, { open.launch(OPEN_TYPES) })
        },
    ) { padding ->
        LazyVerticalGrid(
            GridCells.Adaptive(340.dp), Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Quick(Icons.Rounded.DocumentScanner, R.string.scan, Modifier.weight(1f)) { app.screen = Screen.SCAN }
                    Quick(Icons.Rounded.Image, R.string.images_to_pdf, Modifier.weight(1f)) { images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    Quick(Icons.Rounded.NoteAdd, R.string.new_document, Modifier.weight(1f)) { app.createBlank(newTitle) }
                }
            }
            if (app.library.entries.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Welcome() }
            else item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.recent), Modifier.padding(top = 10.dp), MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            }
            items(shown, key = { it.uri }) { e -> RecentCard(app, e, Modifier.animateItem(), onRemove = { removing = e }) }
        }
        if (app.opening) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
    }

    removing?.let { e ->
        val own = app.files.isOwn(e.uri.toUri())
        ConfirmDialog(
            stringResource(if (own) R.string.delete_file else R.string.remove_recent), e.title + "\n\n" + stringResource(if (own) R.string.delete_file_text else R.string.remove_recent_text),
            stringResource(if (own) R.string.delete else R.string.remove), { removing = null }, dangerous = own,
        ) { app.remove(e) }
    }
    app.recovered?.let { r ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.recover_title)) },
            text = { Text(stringResource(R.string.recover_text, r.title)) },
            confirmButton = { androidx.compose.material3.TextButton(app::restoreRecovered) { Text(stringResource(R.string.recover)) } },
            dismissButton = { androidx.compose.material3.TextButton(app::discardRecovered) { Text(stringResource(R.string.discard), color = MaterialTheme.colorScheme.error) } },
        )
    }
}

@Composable
private fun Quick(icon: ImageVector, label: Int, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.secondaryContainer).clickable(role = Role.Button, onClick = onClick).padding(8.dp, 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Text(stringResource(label), Modifier.padding(top = 6.dp), MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2, minLines = 1)
    }
}

@Composable
private fun Welcome() = Column(Modifier.fillMaxWidth().padding(top = 72.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Image(painterResource(R.drawable.ic_logo), null, Modifier.size(96.dp))
    Text(stringResource(R.string.welcome_title), Modifier.padding(top = 20.dp), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    Text(stringResource(R.string.welcome_text), Modifier.padding(top = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
}

@Composable
private fun RecentCard(app: AppModel, e: LibraryEntry, modifier: Modifier, onRemove: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val thumb by produceState<ImageBitmap?>(null, e.uri, e.openedAt) {
        value = withContext(Dispatchers.IO) { app.files.thumbnail(e.uri).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap() }
    }
    Surface(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable { app.open(e.uri.toUri()) }, RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val shape = RoundedCornerShape(6.dp)
            Box(Modifier.width(54.dp).height(72.dp).clip(shape).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape), Alignment.Center) {
                val t = thumb
                if (t != null) Image(t, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
                else Icon(Icons.Rounded.Description, null, tint = Color(0xFF9AA0A6))
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (e.pinned) Icon(Icons.Rounded.PushPin, stringResource(R.string.pinned), Modifier.padding(end = 4.dp).size(16.dp), MaterialTheme.colorScheme.tertiary)
                    Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                }
                Text(
                    if (System.currentTimeMillis() - e.openedAt < DateUtils.MINUTE_IN_MILLIS) stringResource(R.string.just_now) else DateUtils.getRelativeTimeSpanString(e.openedAt).toString(),
                    Modifier.padding(top = 2.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                if (e.pageCount > 0) Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator({ (e.page + 1f) / e.pageCount }, Modifier.weight(1f), drawStopIndicator = {})
                    Spacer(Modifier.width(10.dp))
                    Text("${e.page + 1} / ${e.pageCount}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Box {
                IconAction(Icons.Rounded.MoreVert, R.string.more) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(if (e.pinned) R.string.unpin else R.string.pin)) }, { menu = false; app.togglePin(e) })
                    DropdownMenuItem({ Text(stringResource(R.string.share)) }, {
                        menu = false
                        val uri = e.uri.toUri()
                        runCatching { share(context, if (uri.scheme == "file") app.files.shareUri(java.io.File(uri.path!!)) else uri, "application/pdf") }
                    })
                    DropdownMenuItem({ Text(stringResource(if (app.files.isOwn(e.uri.toUri())) R.string.delete else R.string.remove)) }, { menu = false; onRemove() })
                }
            }
        }
    }
}
