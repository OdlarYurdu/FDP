package az.odlaryurdu.fdp.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.Screen
import az.odlaryurdu.fdp.data.LibraryEntry
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.table.XlsxBook
import az.odlaryurdu.fdp.table.old.OldBook
import az.odlaryurdu.fdp.word.DOCX_TYPE
import az.odlaryurdu.fdp.word.OLD_SLIDES_TYPE
import az.odlaryurdu.fdp.word.OLD_WORD_TYPE
import az.odlaryurdu.fdp.word.SLIDES_TYPES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** File types the app opens. All but PDF and Word are for reading only. */
val OPEN_TYPES = arrayOf(
    "application/pdf", DOCX_TYPE, OLD_WORD_TYPE, *SLIDES_TYPES.values.toTypedArray(), OLD_SLIDES_TYPE, *XlsxBook.TYPES.values.toTypedArray(), OldBook.TYPE, "application/epub+zip", "application/x-cbz", "application/vnd.comicbook+zip", "application/oxps",
    "application/vnd.ms-xpsdocument", "application/x-fictionbook+xml", "application/x-mobipocket-ebook", "text/*", "application/xhtml+xml", "application/octet-stream",
)

/** Lets the user choose a file on the phone or in a cloud, which then opens. */
@Composable
fun rememberFilePicker(app: AppModel): () -> Unit {
    val open = rememberLauncherForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: android.content.Context, input: Array<String>) =
            super.createIntent(context, input).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }) { it?.let(app::open) }
    return { open.launch(OPEN_TYPES) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(app: AppModel) {
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    /** The side that one has just gone to, while that is being said. */
    var side by remember { mutableStateOf<Boolean?>(null) }
    var removing by remember { mutableStateOf<LibraryEntry?>(null) }
    /** The address of the file that is getting another name. */
    var naming by rememberSaveable { mutableStateOf<String?>(null) }
    val open = rememberFilePicker(app)
    val newTitle = stringResource(R.string.new_document) + ".pdf"
    var adding by rememberSaveable { mutableStateOf(false) }
    val pictures = rememberPicturePickers(app.maker::addPictures)
    val entries = app.library.entries
    val finding = !query.isNullOrBlank()
    // What was read last is the likeliest to be wanted again. Alone in the list it needs no second place.
    val last = if (entries.size > 1) entries.maxByOrNull { it.openedAt } else null
    val shown = if (finding) entries.filter { it.title.contains(query!!.trim(), ignoreCase = true) } else entries
    val list = rememberLazyGridState()
    // Addresses, because the list changes its order whenever something is opened.
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val chosen = entries.filter { it.uri in picked }
    val selecting = chosen.isNotEmpty()
    var removingMany by rememberSaveable { mutableStateOf(false) }
    var merging by rememberSaveable { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    fun toggle(e: LibraryEntry) { picked = if (e.uri in picked) picked - e.uri else picked + e.uri }
    fun hold(e: LibraryEntry) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        toggle(e)
    }
    // Also with a search, whose words stay while files are chosen from what it finds.
    BackHandler(selecting || query != null) { if (selecting) picked = emptyList() else query = null }
    val atTop by remember { derivedStateOf { list.firstVisibleItemIndex == 0 } }

    Scaffold(
        topBar = {
            // The bar on its way out keeps what it showed.
            var were by remember { mutableStateOf(chosen) }
            if (selecting) SideEffect { were = chosen }
            Crossfade(selecting, animationSpec = tween(180), label = "bar") { on -> if (on) SelectionBar(app, chosen.ifEmpty { were }, all = shown.all { it.uri in picked }, onAll = { on ->
                val these = shown.map { it.uri }
                picked = if (on) (picked + these).distinct() else picked - these.toSet()
            }, onMerge = { merging = true }, onDelete = { removingMany = true }, onClose = { picked = emptyList() }) else TopAppBar(
                title = {
                    val q = query
                    if (q == null) SecretTitle(app.settings) { side = it }
                    else {
                        val field = remember { FocusRequester() }
                        LaunchedEffect(Unit) { if (q.isEmpty()) field.requestFocus() }
                        TextField(
                            q, { query = it }, Modifier.fillMaxWidth().focusRequester(field), singleLine = true, placeholder = { Text(stringResource(R.string.search_files)) },
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            ),
                        )
                    }
                },
                actions = {
                    if (app.library.entries.isNotEmpty()) {
                        if (query == null) IconAction(Icons.Rounded.Search, R.string.search) { query = "" } else IconAction(Icons.Rounded.Close, R.string.close) { query = null }
                    }
                    IconAction(Icons.Rounded.Settings, R.string.settings) { app.screen = Screen.SETTINGS }
                },
            ) }
        },
        bottomBar = {
            AnimatedVisibility(last != null && !selecting && query == null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                Box(Modifier.fillMaxWidth(), Alignment.Center) { last?.let { ContinueBar(app, it) } }
            }
        },
        floatingActionButton = {
            if (!selecting) ExtendedFloatingActionButton({ Text(stringResource(R.string.open_file)) }, { Icon(Icons.Rounded.FolderOpen, stringResource(R.string.open_file)) }, open, expanded = atTop)
        },
    ) { padding ->
        val whole: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
        LazyVerticalGrid(
            GridCells.Adaptive(340.dp), Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()), list,
            PaddingValues(16.dp, 4.dp, 16.dp, 96.dp + padding.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!finding) item("quick", whole) {
                Row(Modifier.animateItem(), Arrangement.spacedBy(10.dp)) {
                    Quick(Icons.Rounded.DocumentScanner, R.string.scan, Modifier.weight(1f)) { app.screen = Screen.SCAN }
                    Quick(Icons.Rounded.Image, R.string.images_to_pdf, Modifier.weight(1f)) { if (app.maker.pictures.items.isEmpty()) adding = true else app.screen = Screen.PICTURES }
                    Quick(Icons.Rounded.NoteAdd, R.string.new_document, Modifier.weight(1f)) { creating = true }
                }
            }
            if (entries.isEmpty()) item("welcome", whole) { Welcome() }
            else if (shown.isNotEmpty()) item("recent", whole) {
                Text(stringResource(R.string.recent), Modifier.padding(top = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
            }
            else if (finding) item("none", whole) { Text(stringResource(R.string.no_files_found), Modifier.padding(top = 48.dp), MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
            items(shown, key = { it.uri }) { e -> RecentCard(app, e, Modifier.animateItem(), if (selecting) e.uri in picked else null, { toggle(e) }, { hold(e) }, onRename = { naming = e.uri }, onRemove = { removing = e }) }
        }
        if (app.opening) Waiting()
    }

    side?.let { dark -> SideChange(dark) { side = null } }
    if (adding) AddPicturesSheet({ adding = false }, pictures)
    if (creating) Sheet({ creating = false }, stringResource(R.string.new_document)) {
        ChoiceCard(Icons.Rounded.PictureAsPdf, stringResource(R.string.new_pdf), stringResource(R.string.new_pdf_hint)) { creating = false; app.maker.createBlank(newTitle) }
        ChoiceCard(Icons.Rounded.Description, stringResource(R.string.new_word), stringResource(R.string.new_word_hint)) { creating = false; app.maker.createWord(newTitle.removeSuffix(".pdf") + ".docx") }
    }

    MakingDialog(app)
    // In the order in which they were touched.
    if (merging && chosen.size > 1) MergeSheet(picked.mapNotNull { uri -> chosen.firstOrNull { it.uri == uri } }, { merging = false }) { parts, title ->
        picked = emptyList()
        app.maker.merge(parts, title)
    }
    if (removingMany && selecting) {
        val own = chosen.count { app.files.isOwn(it.uri.toUri()) }
        val text = listOfNotNull(
            if (own > 0) stringResource(R.string.delete_many_text, own) else null,
            if (own < chosen.size) stringResource(R.string.remove_many_text, chosen.size - own) else null,
        ).joinToString("\n\n")
        ConfirmDialog(
            stringResource(if (own > 0) R.string.delete_many else R.string.remove_many), text, stringResource(if (own > 0) R.string.delete else R.string.remove),
            { removingMany = false }, dangerous = own > 0,
        ) {
            removingMany = false
            picked = emptyList()
            app.remove(chosen)
        }
    }

    entries.firstOrNull { it.uri == naming }?.let { e ->
        PromptDialog(stringResource(R.string.rename), Names.withoutExtension(e.title), { naming = null }, allowEmpty = false) { naming = null; app.rename(e, it) }
    }

    removing?.let { e ->
        val own = app.files.isOwn(e.uri.toUri())
        ConfirmDialog(
            stringResource(if (own) R.string.delete_file else R.string.remove_recent), e.title + "\n\n" + stringResource(if (own) R.string.delete_file_text else R.string.remove_recent_text),
            stringResource(if (own) R.string.delete else R.string.remove), { removing = null }, dangerous = own,
        ) { app.remove(e) }
    }
}

/** In place of the title while documents are chosen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(app: AppModel, chosen: List<LibraryEntry>, all: Boolean, onAll: (Boolean) -> Unit, onMerge: () -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    TopAppBar(
        { Text(stringResource(R.string.selected_n, chosen.size), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
        navigationIcon = { IconAction(Icons.Rounded.Close, R.string.cancel, onClick = onClose) },
        actions = {
            IconAction(Icons.Rounded.SelectAll, R.string.select_all) { onAll(!all) }
            if (chosen.size > 1) IconAction(Icons.Rounded.LibraryAdd, R.string.merge, chosen.all(::canBeMerged), onClick = onMerge)
            IconAction(Icons.Rounded.Share, R.string.share) {
                val files = chosen.mapNotNull { e -> app.files.forOthers(e.uri.toUri())?.let { it to fileType(e.title) } }
                if (files.size < chosen.size) app.messages.trySend(Message(R.string.msg_not_shared, chosen.size - files.size))
                if (files.isNotEmpty()) runCatching { share(context, files) }.onSuccess { onClose() }.onFailure { app.messages.trySend(Message(R.string.msg_no_app)) }
            }
            IconAction(Icons.Rounded.Delete, R.string.delete, onClick = onDelete)
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    )
}

@Composable
private fun Quick(icon: ImageVector, label: Int, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val touch = remember { MutableInteractionSource() }
    Column(
        modifier.sinking(touch).clip(RoundedCornerShape(20.dp)).background(scheme.card).clickable(touch, LocalIndication.current, role = Role.Button, onClick = onClick).padding(8.dp, 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(scheme.primaryContainer), Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), scheme.onPrimaryContainer) }
        Text(stringResource(label), Modifier.padding(top = 8.dp), scheme.onSurface, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2)
    }
}

private val ColorScheme.card get() = if (isBlack) surfaceContainerHigh else surfaceContainer

@Composable
private fun Welcome() = Column(Modifier.fillMaxWidth().padding(top = 72.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Image(painterResource(R.drawable.ic_logo), null, Modifier.size(96.dp))
    Text(stringResource(R.string.welcome_title), Modifier.padding(top = 20.dp), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    Text(stringResource(R.string.welcome_text), Modifier.padding(top = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
}

/** First pages that have been shown, so that they are there at once when the list comes back. */
private val shownThumbs = LruCache<String, ImageBitmap>(40)

internal fun forgetThumbnails() = shownThumbs.evictAll()

@Composable
fun Thumbnail(app: AppModel, e: LibraryEntry, modifier: Modifier) {
    val shown = "${e.uri} ${e.openedAt}"
    // The first card of the list stays while its document changes, and must not go on showing the picture of the one before.
    val thumb by key(e.uri) {
        produceState(shownThumbs[shown], shown) {
            // Of a document just closed the picture may still be on its way.
            for (wait in longArrayOf(0, 300, 1000, 3000)) {
                if (value != null) break
                delay(wait)
                value = withContext(Dispatchers.IO) { app.files.thumbnail(e.uri).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap() }?.also { shownThumbs.put(shown, it) }
            }
        }
    }
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.clip(shape).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape), Alignment.Center) {
        val t = thumb
        if (t != null) Image(t, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
        else Icon(Icons.Rounded.Description, null, tint = Color(0xFF9AA0A6))
    }
}

@Composable
private fun Progress(e: LibraryEntry, modifier: Modifier, track: Color) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    LinearProgressIndicator({ (e.page + 1f) / e.pageCount }, Modifier.weight(1f), trackColor = track, drawStopIndicator = {})
    Text("${e.page + 1} / ${e.pageCount}", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun EntryMenu(app: AppModel, e: LibraryEntry, onRename: () -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val own = app.files.isOwn(e.uri.toUri())
    Box {
        IconAction(Icons.Rounded.MoreVert, R.string.more) { menu = true }
        DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(16.dp)) {
            DropdownMenuItem({ Text(stringResource(if (e.pinned) R.string.unpin else R.string.pin)) }, { menu = false; app.togglePin(e) }, leadingIcon = { Icon(Icons.Rounded.PushPin, null) })
            DropdownMenuItem({ Text(stringResource(R.string.share)) }, {
                menu = false
                val uri = app.files.forOthers(e.uri.toUri())
                if (uri == null) app.messages.trySend(Message(R.string.msg_not_shared, 1))
                else runCatching { share(context, uri, fileType(e.title)) }.onFailure { app.messages.trySend(Message(R.string.msg_no_app)) }
            }, leadingIcon = { Icon(Icons.Rounded.Share, null) })
            // Files in other places belong to other apps, which may still look for them there.
            if (own) DropdownMenuItem({ Text(stringResource(R.string.rename)) }, { menu = false; onRename() }, leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, null) })
            DropdownMenuItem(
                { Text(stringResource(if (own) R.string.delete else R.string.remove)) }, { menu = false; onRemove() },
                leadingIcon = { Icon(Icons.Rounded.Delete, null) },
            )
        }
    }
}

/** A tap opens the document; holding it starts choosing several, and then taps choose. */
@Composable
private fun Modifier.card(touch: MutableInteractionSource, chosen: Boolean?, onToggle: () -> Unit, onHold: () -> Unit, onOpen: () -> Unit) =
    combinedClickable(touch, LocalIndication.current, onLongClick = onHold, onClick = if (chosen == null) onOpen else onToggle).semantics { if (chosen != null) selected = chosen }

@Composable
private fun Tick(on: Boolean) = Box(Modifier.size(48.dp), Alignment.Center) {
    if (on) Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary) else Icon(Icons.Rounded.RadioButtonUnchecked, null)
}

/** The document read last, always at hand below the list. */
@Composable
private fun ContinueBar(app: AppModel, e: LibraryEntry) {
    val scheme = MaterialTheme.colorScheme
    val touch = remember { MutableInteractionSource() }
    Row(
        Modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 10.dp).widthIn(max = 560.dp).fillMaxWidth().sinking(touch).clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(scheme.primaryContainer, scheme.tertiaryContainer)))
            .clickable(touch, LocalIndication.current, role = Role.Button) { app.open(e.uri.toUri()) }.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumbnail(app, e, Modifier.width(42.dp).height(56.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(stringResource(R.string.continue_reading), color = scheme.onPrimaryContainer.copy(alpha = 0.8f), style = MaterialTheme.typography.labelMedium)
            Text(e.title, color = scheme.onPrimaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (e.pageCount > 0) CompositionLocalProvider(LocalContentColor provides scheme.onPrimaryContainer) { Progress(e, Modifier.padding(top = 4.dp), scheme.onPrimaryContainer.copy(alpha = 0.2f)) }
        }
        Icon(Icons.Rounded.AutoStories, null, Modifier.padding(end = 6.dp), scheme.onPrimaryContainer)
    }
}

@Composable
private fun RecentCard(app: AppModel, e: LibraryEntry, modifier: Modifier, chosen: Boolean?, onToggle: () -> Unit, onHold: () -> Unit, onRename: () -> Unit, onRemove: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    val touch = remember { MutableInteractionSource() }
    val back by animateColorAsState(if (chosen == true) scheme.secondaryContainer else scheme.card, label = "card")
    Row(modifier.fillMaxWidth().sinking(touch).clip(shape).background(back).card(touch, chosen, onToggle, onHold) { app.open(e.uri.toUri()) }.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumbnail(app, e, Modifier.width(48.dp).height(64.dp))
        CompositionLocalProvider(LocalContentColor provides scheme.onSurfaceVariant) {
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (e.pinned) Icon(Icons.Rounded.PushPin, stringResource(R.string.pinned), Modifier.padding(end = 4.dp).size(16.dp), scheme.tertiary)
                    Text(e.title, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                }
                Text(timeAgo(e.openedAt), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall)
                if (e.pageCount > 0) Progress(e, Modifier.padding(top = 6.dp), scheme.outlineVariant.copy(alpha = 0.6f))
            }
            if (chosen == null) EntryMenu(app, e, onRename, onRemove) else Tick(chosen)
        }
    }
}
