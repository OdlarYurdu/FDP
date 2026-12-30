package az.odlaryurdu.fdp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.AttachmentInfo
import az.odlaryurdu.fdp.engine.Note
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.SignatureState
import az.odlaryurdu.fdp.engine.word.NotesDocument
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.word.DOCX_TYPE

enum class PanelTab(val icon: ImageVector, val label: Int) {
    CONTENTS(Icons.AutoMirrored.Rounded.Toc, R.string.panel_contents),
    THUMBNAILS(Icons.Rounded.GridView, R.string.panel_thumbnails),
    ANNOTATIONS(Icons.AutoMirrored.Rounded.Comment, R.string.panel_annotations),
    BOOKMARKS(Icons.Rounded.Bookmarks, R.string.panel_bookmarks),
    RESULTS(Icons.Rounded.Search, R.string.panel_results),
    LAYERS(Icons.Rounded.Layers, R.string.panel_layers),
    SIGNATURES(Icons.Rounded.Verified, R.string.panel_signatures),
    ATTACHMENTS(Icons.Rounded.AttachFile, R.string.panel_attachments),
}

/** Okular's side bar: every way to find a place in the document. */
@Composable
fun SidePanel(
    model: ReaderModel, tab: PanelTab, onTab: (PanelTab) -> Unit, onPicked: () -> Unit,
    onAttachment: (AttachmentInfo) -> Unit, modifier: Modifier = Modifier,
) {
    val tabs = PanelTab.entries.filter {
        when (it) {
            PanelTab.RESULTS -> model.finder.search.query.isNotEmpty()
            PanelTab.LAYERS -> model.layers.isNotEmpty()
            PanelTab.SIGNATURES -> model.signatures.isNotEmpty()
            PanelTab.ATTACHMENTS -> model.attachments.isNotEmpty()
            else -> true
        }
    }
    val current = tab.takeIf { it in tabs } ?: PanelTab.CONTENTS
    Column(modifier.fillMaxSize()) {
        PrimaryScrollableTabRow(tabs.indexOf(current), edgePadding = 4.dp, containerColor = Color.Transparent, minTabWidth = 56.dp) {
            tabs.forEach { t ->
                Tab(t == current, { onTab(t) }, icon = { Icon(t.icon, stringResource(t.label)) }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(stringResource(current.label), Modifier.padding(16.dp, 12.dp, 16.dp, 8.dp), style = MaterialTheme.typography.titleMedium)
        when (current) {
            PanelTab.CONTENTS -> Contents(model, onPicked)
            PanelTab.THUMBNAILS -> Thumbnails(model, onPicked)
            PanelTab.ANNOTATIONS -> Annotations(model, onPicked)
            PanelTab.BOOKMARKS -> BookmarkList(model, onPicked)
            PanelTab.RESULTS -> Results(model, onPicked)
            PanelTab.LAYERS -> Layers(model)
            PanelTab.SIGNATURES -> Signatures(model, onPicked)
            PanelTab.ATTACHMENTS -> LazyColumn {
                items(model.attachments) { a -> Entry(a.name, sizeText(a.size.toLong()), onClick = { onAttachment(a) }) }
            }
        }
    }
}

@Composable
private fun Entry(title: String, detail: String?, selected: Boolean = false, note: String? = null, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.padding(horizontal = 8.dp).fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(14.dp)).background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            if (!note.isNullOrEmpty()) Text(note, Modifier.padding(vertical = 2.dp), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic)
            if (!detail.isNullOrEmpty()) {
                Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

@Composable
private fun Empty(text: Int) {
    Text(
        stringResource(text), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Contents(model: ReaderModel, onPicked: () -> Unit) {
    val nodes = model.outline
    if (nodes.isEmpty()) return Empty(R.string.empty_contents)
    val closed = remember(nodes) { mutableStateListOf<Int>().apply { nodes.forEachIndexed { i, n -> if (n.hasChildren && n.depth >= 1) add(i) } } }
    val visible = remember(nodes, closed.toList()) {
        val hidden = closed.toHashSet()
        var skipBelow = Int.MAX_VALUE
        nodes.indices.filter { i ->
            val n = nodes[i]
            if (n.depth > skipBelow) return@filter false
            skipBelow = if (i in hidden) n.depth else Int.MAX_VALUE
            true
        }
    }
    // The chapter being read: the last entry that starts at or before this page.
    val here = nodes.indices.lastOrNull { nodes[it].page in 0..model.currentPage }
    val state = rememberLazyListState()
    LaunchedEffect(nodes) { visible.indexOf(here).takeIf { it > 3 }?.let { state.scrollToItem(it - 3) } }
    LazyColumn(state = state) {
        items(visible, key = { it }) { i ->
            val n = nodes[i]
            Row(
                Modifier.padding(horizontal = 8.dp).fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (i == here) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .clickable(enabled = n.page >= 0) {
                        model.goTo(n.page, n.y?.let { PRect(0f, it, 1f, it + 1f) })
                        onPicked()
                    }
                    .padding(start = (14 * n.depth.coerceAtMost(8)).dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (n.hasChildren) {
                    Icon(
                        if (i in closed) Icons.AutoMirrored.Rounded.KeyboardArrowRight else Icons.Rounded.KeyboardArrowDown,
                        stringResource(if (i in closed) R.string.expand else R.string.collapse),
                        Modifier.clip(CircleShape).clickable { if (i in closed) closed.remove(i) else closed.add(i) }.padding(8.dp).size(20.dp),
                    )
                } else {
                    Box(Modifier.width(36.dp))
                }
                Text(
                    n.title, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (n.depth == 0) FontWeight.Medium else FontWeight.Normal,
                )
                if (n.page >= 0) Text("${n.page + 1}", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A small picture of a page that renders itself when shown. */
@Composable
fun PageThumbnail(model: ReaderModel, page: Int, modifier: Modifier = Modifier, selected: Boolean = false) {
    val revision = model.revision(page)
    val mode = model.settings.colorMode
    val image by produceState<ImageBitmap?>(model.renderer.cachedThumbnail(page), page, revision, mode.isDark) { model.renderer.thumbnail(page, 240)?.let { value = it } }
    val size = model.pageSizes.getOrNull(page) ?: return
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier.aspectRatio((size.width / size.height).coerceIn(0.3f, 3f)).clip(shape).background(if (mode.isDark) Color.Black else Color.White)
            .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape),
    ) {
        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

@Composable
private fun Thumbnails(model: ReaderModel, onPicked: () -> Unit) {
    val current = model.currentPage
    val state = rememberLazyGridState(initialFirstVisibleItemIndex = (current - 2).coerceAtLeast(0))
    LazyVerticalGrid(GridCells.Adaptive(100.dp), state = state, contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(model.pageCount) { page ->
            val name = stringResource(R.string.page_n, page + 1)
            Column(
                Modifier.clip(RoundedCornerShape(6.dp)).clickable { model.goTo(page); onPicked() }.semantics(mergeDescendants = true) { contentDescription = name },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PageThumbnail(model, page, Modifier.fillMaxWidth(), selected = page == current)
                Text("${page + 1}", Modifier.padding(4.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

fun AnnotKind.label(): Int = when (this) {
    AnnotKind.HIGHLIGHT -> R.string.tool_highlight
    AnnotKind.UNDERLINE -> R.string.tool_underline
    AnnotKind.SQUIGGLY -> R.string.tool_squiggly
    AnnotKind.STRIKEOUT -> R.string.tool_strikeout
    AnnotKind.INK -> R.string.tool_ink
    AnnotKind.FREE_TEXT -> R.string.tool_text
    AnnotKind.TEXT -> R.string.tool_note
    AnnotKind.LINE -> R.string.tool_line
    AnnotKind.SQUARE -> R.string.tool_rectangle
    AnnotKind.CIRCLE -> R.string.tool_ellipse
    AnnotKind.POLYGON, AnnotKind.POLYLINE -> R.string.tool_polygon
    AnnotKind.STAMP -> R.string.tool_stamp
    AnnotKind.REDACT -> R.string.tool_redact
    AnnotKind.FILE -> R.string.panel_attachments
    AnnotKind.CARET, AnnotKind.OTHER -> R.string.annotation
}

/** Which of the annotations are listed. */
private enum class Shown(val label: Int) { ALL(R.string.notes_all), MARKED(R.string.notes_marked), WRITTEN(R.string.notes_written) }

@Composable
private fun Annotations(model: ReaderModel, onPicked: () -> Unit) {
    var reading by remember { mutableStateOf(true) }
    val list = remember { mutableStateListOf<Note>() }
    // What was read of a page holds until its next change.
    val known = remember(model) { HashMap<Int, Pair<Int, List<Note>>>() }
    var shown by rememberSaveable { mutableStateOf(Shown.ALL) }
    LaunchedEffect(model, model.changes) {
        val fresh = ArrayList<Note>()
        for (p in 0 until model.pageCount) {
            val revision = model.revision(p)
            val page = known[p]?.takeIf { it.first == revision } ?: (revision to model.marks.notesOf(p)).also { known[p] = it }
            fresh += page.second
            // The first reading fills the list as it goes; later ones replace it at once.
            if (reading && fresh.size > list.size) {
                list.clear()
                list.addAll(fresh)
            }
        }
        list.clear()
        list.addAll(fresh)
        reading = false
    }
    if (reading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (list.isEmpty() && !reading) return Empty(R.string.empty_annotations)
    val marked = list.filter { it.marked.isNotEmpty() }
    val written = list.filter { it.comment.isNotEmpty() }
    val these = when (shown) { Shown.ALL -> list; Shown.MARKED -> marked; Shown.WRITTEN -> written }
    val useful = these.filter { it.marked.isNotEmpty() || it.comment.isNotEmpty() }
    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Segments(Shown.entries.map { it to it.label }, shown, Modifier.weight(1f)) { shown = it }
        ExportNotes(model, useful, !reading)
    }
    if (these.isEmpty() && !reading) return Empty(R.string.empty_annotations)
    LazyColumn {
        itemsIndexed(these, key = { _, n -> "${n.annot.id}" }) { i, n ->
            val a = n.annot
            if (i == 0 || these[i - 1].annot.id.page != a.id.page) {
                Text(
                    stringResource(R.string.page_n, a.id.page + 1), Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                )
            }
            val kind = stringResource(a.kind.label())
            val title = n.marked.ifBlank { n.comment }.ifBlank { kind }
            val date = if (a.modifiedAt > 0) timeAgo(a.modifiedAt) else ""
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(start = 16.dp).size(12.dp).clip(CircleShape).background(a.color?.let { Color(it or 0xFF000000.toInt()) } ?: MaterialTheme.colorScheme.outline))
                Box(Modifier.weight(1f)) {
                    Entry(
                        title, listOf(if (title == kind) "" else kind, a.author, date).filter { it.isNotBlank() }.joinToString(" · "),
                        selected = model.marks.selectedAnnot?.id == a.id, note = n.comment.takeIf { n.marked.isNotBlank() },
                        onClick = {
                            model.goTo(a.id.page, a.rect)
                            model.marks.select(a.id)
                            onPicked()
                        },
                    ) {
                        if (model.canAnnotate && !a.locked) IconAction(Icons.Rounded.Delete, R.string.delete) { model.marks.deleteAnnot(a.id) }
                    }
                }
            }
        }
    }
}

/** Takes the listed notes out of the document. */
@Composable
private fun ExportNotes(model: ReaderModel, notes: List<Note>, ready: Boolean) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var open by remember { mutableStateOf(false) }
    val name = model.title.substringBeforeLast('.')
    val file = "$name (${stringResource(R.string.panel_annotations).lowercase()})"
    val document = NotesDocument(name, notes, { resources.getString(R.string.page_n, it + 1) }, { resources.getString(it.label()) })
    // The list may be read anew when the answer comes, so what is exported waits in the model.
    val word = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DOCX_TYPE)) { it?.let { to -> model.copies.exportNotes(true, to) } }
    val text = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { it?.let { to -> model.copies.exportNotes(false, to) } }
    Box {
        IconAction(Icons.Rounded.IosShare, R.string.notes_export, ready && notes.isNotEmpty()) { open = true }
        DropdownMenu(open, { open = false }) {
            @Composable
            fun item(label: Int, icon: ImageVector, action: () -> Unit) = DropdownMenuItem({ Text(stringResource(label)) }, { open = false; runCatching(action).onFailure { model.say(R.string.msg_no_app) } }, leadingIcon = { Icon(icon, null) })
            item(R.string.notes_word, Icons.Rounded.Description) { model.notes = document; word.launch("$file.docx") }
            item(R.string.notes_text, Icons.AutoMirrored.Rounded.Notes) { model.notes = document; text.launch("$file.txt") }
            item(R.string.share, Icons.Rounded.Share) { shareText(context, document.text()) }
        }
    }
}

@Composable
private fun BookmarkList(model: ReaderModel, onPicked: () -> Unit) {
    val marks = model.bookmarks.list
    val page = model.currentPage
    /** The page of the bookmark that gets another name. */
    var renaming by rememberSaveable { mutableStateOf<Int?>(null) }
    val marked = marks.any { it.page == page }
    FilledTonalButton({ model.bookmarks.toggle(page) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Icon(if (marked) Icons.Rounded.BookmarkRemove else Icons.Rounded.BookmarkAdd, null)
        Text(stringResource(if (marked) R.string.bookmark_remove else R.string.bookmark_add), Modifier.padding(start = 8.dp))
    }
    if (marks.isEmpty()) return Empty(R.string.empty_bookmarks)
    LazyColumn {
        items(marks) { m ->
            val name = stringResource(R.string.page_n, m.page + 1)
            Entry(m.title.ifBlank { name }, if (m.title.isBlank()) null else name, selected = m.page == page, onClick = { model.goTo(m.page); onPicked() }) {
                IconAction(Icons.Rounded.Edit, R.string.rename) { renaming = m.page }
                IconAction(Icons.Rounded.Delete, R.string.delete) { model.bookmarks.remove(m) }
            }
        }
    }
    marks.firstOrNull { it.page == renaming }?.let { m ->
        PromptDialog(stringResource(R.string.rename), m.title, { renaming = null }) {
            model.bookmarks.rename(m, it.trim())
            renaming = null
        }
    }
}

@Composable
private fun Results(model: ReaderModel, onPicked: () -> Unit) {
    val s = model.finder.search
    if (s.running) LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(
        stringResource(R.string.matches, s.hits.size), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
    )
    LazyColumn {
        itemsIndexed(s.hits) { i, hit ->
            Entry(hit.snippet.ifBlank { s.query }, stringResource(R.string.page_n, hit.page + 1), selected = i == s.current, onClick = { model.finder.showHit(i); onPicked() })
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
    }
}

@Composable
private fun Layers(model: ReaderModel) = LazyColumn {
    items(model.layers) { layer ->
        Entry(layer.name.ifBlank { "${layer.index + 1}" }, null, onClick = { model.setLayer(layer, !layer.visible) }) {
            Checkbox(layer.visible, { model.setLayer(layer, it) })
        }
    }
}

@Composable
private fun Signatures(model: ReaderModel, onPicked: () -> Unit) = Column {
    Text(
        stringResource(R.string.signature_note), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    LazyColumn {
        items(model.signatures) { s ->
            val state = when (s.state) {
                SignatureState.UNSIGNED -> R.string.signature_unsigned
                SignatureState.UNCHANGED -> R.string.signature_unchanged
                SignatureState.CHANGED_AFTER_SIGNING -> R.string.signature_changed
            }
            Entry(
                s.name.ifBlank { stringResource(R.string.signature) }, stringResource(state) + " · " + stringResource(R.string.page_n, s.page + 1),
                onClick = { model.goTo(s.page, s.rect); onPicked() },
            )
        }
    }
}

@Composable
fun sizeText(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(LocalContext.current, bytes)
