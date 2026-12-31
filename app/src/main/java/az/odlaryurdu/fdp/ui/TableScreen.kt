package az.odlaryurdu.fdp.ui

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.StickyNote2
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WidthNormal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.table.Area
import az.odlaryurdu.fdp.table.Choice
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.Sheet
import az.odlaryurdu.fdp.table.SheetView
import az.odlaryurdu.fdp.table.TableModel
import az.odlaryurdu.fdp.table.Totals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import az.odlaryurdu.fdp.table.Names as CellNames

/** A workbook as a table: what is on it stays where it is, and nothing floats over it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TableScreen(app: AppModel, model: ReaderModel) {
    val table = model.table ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val scheme = MaterialTheme.colorScheme
    var searching by rememberSaveable { mutableStateOf(false) }
    var going by rememberSaveable { mutableStateOf(false) }
    var opening by rememberSaveable { mutableStateOf(false) }
    var openLink by remember { mutableStateOf<String?>(null) }
    val pickFile = rememberFilePicker(app)
    val several = app.readers.size > 1
    val view = table.view

    fun endSearch() {
        searching = false
        table.endSearch()
    }

    fun copy(text: String) {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text))) }
    }

    fun copy(v: SheetView, area: Area) {
        scope.launch {
            val text = withContext(Dispatchers.Default) { v.copy(area) }
            if (text == null) model.say(R.string.table_too_much) else copy(text)
        }
    }

    BackHandler {
        when {
            searching -> endSearch()
            view?.choice != null -> view.choice = null
            else -> app.close(model)
        }
    }
    KeepScreenOn(model.settings.keepScreenOn)
    SystemBars(true, scheme.isDark)

    val sides = WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
    BoxWithConstraints(Modifier.fillMaxSize().background(scheme.surfaceContainerLow)) {
        // Across, a phone has hardly any height to give away.
        val low = maxHeight < 480.dp
        // Beside the keyboard the table itself needs what a small phone has left.
        val typing = searching && WindowInsets.isImeVisible && maxHeight / LocalDensity.current.fontScale.coerceAtLeast(1f) < 700.dp
        Column(Modifier.fillMaxSize().windowInsetsPadding(sides)) {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                Swap(searching) { search ->
                    if (search) SearchBar(table, ::endSearch, Modifier.padding(top = 4.dp)) else TableBar(
                        model, table, low, onBack = { app.close(model) }, onOpen = { opening = true }.takeUnless { several }, onSearch = { searching = true }, onGo = { going = true },
                    )
                }
                if (several && !(low && searching)) DocumentTabs(app, model, { app.close(model) }) { opening = true }
                if (app.opening || view?.isWhole == false) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
            view?.let { Notices(it) }
            Box(Modifier.weight(1f).fillMaxWidth().background(scheme.surfaceContainerLowest)) {
                when (val page = table.page) {
                    TableModel.Page.Loading -> Waiting()
                    is TableModel.Page.Failed -> Text(
                        stringResource(R.string.damaged_title) + "\n" + stringResource(page.reason), Modifier.align(Alignment.Center).padding(32.dp), scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    )
                    is TableModel.Page.Ready -> {
                        val hits = table.hits
                        val tab = table.tab
                        val keys = remember(hits, tab) { hitKeys(hits, tab) }
                        val hit = table.hit?.takeIf { it.tab == tab }?.let { Sheet.key(it.row, it.column) } ?: -1
                        val sheet = page.view.sheet
                        val chart = sheet.drawings.firstOrNull()?.chart?.takeIf { sheet.isChart }
                        if (chart != null) ChartView(chart, page.view.formats, table.fonts) else Grid(page.view, table.painter, keys, hit) { table.opened = it }
                        if (sheet.rowCount == 0 && sheet.drawings.isEmpty()) Text(stringResource(R.string.table_empty), Modifier.align(Alignment.Center), scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
            Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().animateContentSize()) {
                view?.area?.takeUnless { typing || !view.isWhole }?.let { area ->
                    if (area.isOne || view.sheet.mergedAt(area.top, area.left) == area) CellCard(view, area, low, { going = true }, { openLink = it }) { copy(view, Area(area.top, area.left, area.top, area.left)) }
                    else RangeCard(view, area, { going = true }, ::copy, { table.painter.run { for (c in area.left..area.right.coerceAtMost(area.left + 100)) if (!view.columns.isHidden(c)) view.widen(c, widthFor(view, c)) } }) { copy(view, area) }
                }
                if (table.book.tabs.size > 1 && !typing) SheetTabs(table, low)
            }
        }
    }

    // What was opened stays until it is gone from the screen.
    var last by remember { mutableStateOf(table.opened) }
    table.opened?.let { last = it }
    AnimatedVisibility(table.opened != null, enter = fadeIn() + scaleIn(initialScale = 0.96f), exit = fadeOut() + scaleOut(targetScale = 0.96f)) {
        BackHandler(table.opened != null) { table.opened = null }
        if (view != null) last?.let { DrawingScreen(view, it, table.fonts, table.scope) { table.opened = null } }
    }

    if (going && view != null) GoTo(view) { going = false }
    openLink?.let { uri ->
        ConfirmDialog(stringResource(R.string.open_link), Names.honest(uri), stringResource(R.string.open), { openLink = null }) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)) }.onFailure { model.say(R.string.msg_no_app) }
        }
    }
    LaunchedEffect(model.saving.outgoing) {
        val out = model.saving.outgoing ?: return@LaunchedEffect
        model.saving.outgoing = null
        share(context, app.files.shareUri(out.file), fileType(out.file.name))
    }
    model.busy?.let { b ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(b.label)) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = { b.cancel?.let { TextButton(it) { Text(stringResource(R.string.cancel)) } } },
        )
    }
    if (opening) OpenSheet(app, { opening = false }, pickFile)
}

@Composable
private fun TableBar(model: ReaderModel, table: TableModel, low: Boolean, onBack: () -> Unit, onOpen: (() -> Unit)?, onSearch: () -> Unit, onGo: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var checking by rememberSaveable { mutableStateOf(false) }
    if (checking) AiCheckSheet(model) { checking = false }
    val sheet = table.view?.sheet
    Row(Modifier.heightIn(min = if (low) 48.dp else 60.dp).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = onBack)
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(model.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            if (sheet != null && !low && table.view?.isWhole == true) Text(
                if (sheet.isChart) stringResource(R.string.chart) else pluralStringResource(R.plurals.table_rows, sheet.rowCount, sheet.rowCount) + " × " + pluralStringResource(R.plurals.table_columns, sheet.columnCount, sheet.columnCount),
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconAction(Icons.Rounded.Search, R.string.search, onClick = onSearch)
        IconAction(Icons.Rounded.Description, R.string.table_pages) { model.showPages() }
        Box {
            IconAction(Icons.Rounded.MoreVert, R.string.more) { menu = true }
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
                @Composable
                fun item(label: Int, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) =
                    DropdownMenuItem({ Text(stringResource(label)) }, { menu = false; onClick() }, leadingIcon = { Icon(icon, null) }, enabled = enabled)
                if (onOpen != null) item(R.string.open_another, Icons.Rounded.Add, onClick = onOpen)
                item(R.string.table_go, Icons.Rounded.MyLocation, sheet?.isChart == false, onGo)
                item(R.string.table_fit_screen, Icons.Rounded.FitScreen, sheet?.isChart == false) { table.view?.fitScreen() }
                HorizontalDivider()
                item(R.string.share, Icons.Rounded.Share) { model.saving.send(print = false) }
                item(R.string.print, Icons.Rounded.Print) { model.showPages { model.saving.send(print = true) } }
                if (model.settings.darkSide) item(R.string.ai_check, Icons.Rounded.AutoAwesome) { checking = true }
            }
        }
    }
}

/** What the file has and is not here to be seen. */
@Composable
private fun Notices(v: SheetView) {
    val text = listOfNotNull(
        stringResource(R.string.table_cut_here).takeIf { v.sheet.cut },
        stringResource(R.string.table_drawings).takeIf { v.sheet.lost > 0 },
    ).joinToString(" ")
    var closed by rememberSaveable(v) { mutableStateOf(false) }
    if (text.isEmpty() || closed) return
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(scheme.secondaryContainer.copy(alpha = 0.55f)).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Info, null, Modifier.size(18.dp), scheme.onSecondaryContainer)
        Text(text, Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp), scheme.onSecondaryContainer, style = MaterialTheme.typography.bodySmall)
        IconAction(Icons.Rounded.Close, R.string.close, tint = scheme.onSecondaryContainer) { closed = true }
    }
}

/** The name of what is chosen. A tap asks where to go. */
@Composable
private fun NameBox(name: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(scheme.primaryContainer).clickable(onClickLabel = stringResource(R.string.table_go), role = Role.Button, onClick = onClick)
            .heightIn(min = 32.dp).widthIn(min = 44.dp).padding(horizontal = 10.dp),
        Alignment.Center,
    ) { Text(name, color = scheme.onPrimaryContainer, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

/** All that is to be said about one cell: its whole value, how it is computed, its note and its link. */
@Composable
private fun CellCard(v: SheetView, area: Area, low: Boolean, onGo: () -> Unit, onLink: (String) -> Unit, onCopy: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val cell = v.sheet.cell(area.top, area.left)
    val key = Sheet.key(area.top, area.left)
    val text = remember(v, area) { v.fullText(cell, area.top, area.left) }
    val note = v.sheet.notes[key]
    val link = v.sheet.links[key]?.takeIf(::isWebLink)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 6.dp)) { NameBox(CellNames.cell(area.top, area.left), onGo) }
        Column(
            Modifier.weight(1f).heightIn(min = 44.dp, max = if (low) 64.dp else 168.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        ) {
            SelectionContainer {
                Column(Modifier.testTag("cell-value"), Arrangement.spacedBy(3.dp)) {
                    if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyLarge)
                    else if (cell?.formula == null) Text(stringResource(R.string.table_cell_empty), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    cell?.formula?.let { Text("=$it", color = scheme.primary, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                }
            }
            if (note != null) Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.AutoMirrored.Rounded.StickyNote2, stringResource(R.string.tool_note), Modifier.padding(top = 1.dp, end = 6.dp).size(16.dp), scheme.onSurfaceVariant)
                Text(note, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (link != null) Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { onLink(link) }.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Link, null, Modifier.padding(end = 6.dp).size(16.dp), scheme.primary)
                Text(Names.honest(link), color = scheme.primary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
        }
        IconAction(Icons.Rounded.ContentCopy, R.string.copy, text.isNotEmpty(), onClick = onCopy)
    }
}

/** What several cells come to. A tap on a number copies it. */
@Composable
private fun RangeCard(v: SheetView, area: Area, onGo: () -> Unit, onCopyText: (String) -> Unit, onFit: () -> Unit, onCopy: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val totals by produceState<Totals?>(null, v, area) {
        // While a finger is still choosing, only what it rests on is added up.
        if (value != null) delay(60)
        value = withContext(Dispatchers.Default) { v.totals(area) }
    }
    val kind = v.choice?.kind
    val name = when (kind) {
        Choice.Kind.COLUMNS -> nameOfColumns(area.left, area.right)
        Choice.Kind.ROWS -> "${area.top + 1}" + if (area.top == area.bottom) "" else ":${area.bottom + 1}"
        else -> area.toString()
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        NameBox(name, onGo)
        Row(Modifier.weight(1f).testTag("totals").horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val t = totals
            if (t != null) {
                fun shown(value: Double) =
                    if (t.format == NumberFormats.GENERAL) v.formats.show(value, "#,##0.####").text.trimEnd('.', ',') else v.formats.show(value, t.format).text.trim()
                // Days cannot be added up.
                if (t.numbers > 0 && !v.formats.isDate(t.format)) {
                    Total(R.string.table_sum, shown(t.sum), scheme.primary, onCopyText)
                    Total(R.string.table_average, average(v, t), scheme.onSurface, onCopyText)
                }
                Total(R.string.table_count, v.formats.show(t.filled.toDouble(), "#,##0").text, scheme.onSurface, onCopyText)
                if (t.numbers > 0) {
                    Total(R.string.table_least, shown(t.least), scheme.onSurface, onCopyText)
                    Total(R.string.table_most, shown(t.most), scheme.onSurface, onCopyText)
                }
            }
        }
        if (kind == Choice.Kind.COLUMNS) IconAction(Icons.Rounded.WidthNormal, R.string.table_fit, onClick = onFit)
        IconAction(Icons.Rounded.ContentCopy, R.string.copy, onClick = onCopy)
    }
}

private fun average(v: SheetView, t: Totals): String {
    val value = t.sum / t.numbers
    if (t.format == NumberFormats.GENERAL) return v.formats.show(value, "#,##0.##").text.trimEnd('.', ',')
    // A format without places would hide what an average is asked for.
    return v.formats.show(value, if ('.' in t.format || '%' in t.format) t.format else "#,##0.##").text.trim().trimEnd('.', ',')
}

@Composable
private fun Total(label: Int, value: String, colour: Color, onCopy: (String) -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = stringResource(R.string.copy), role = Role.Button) { onCopy(value) }.padding(horizontal = 9.dp, vertical = 5.dp),
) {
    Text(stringResource(label), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    Text(value, color = colour, style = MaterialTheme.typography.titleSmall, maxLines = 1)
}

@Composable
private fun SheetTabs(table: TableModel, low: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val list = rememberLazyListState((table.tab - 1).coerceAtLeast(0))
    LaunchedEffect(table.tab) { list.animateScrollToItem((table.tab - 1).coerceAtLeast(0)) }
    LazyRow(
        Modifier.fillMaxWidth().selectableGroup().padding(vertical = if (low) 2.dp else 6.dp), list,
        contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(table.book.tabs) { i, tab ->
            val on = i == table.tab
            val found = table.hits.count { it.tab == i }
            Row(
                Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(14.dp)).background(if (on) scheme.secondaryContainer else Color.Transparent)
                    .then(if (on) Modifier else Modifier.border(1.dp, scheme.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(14.dp)))
                    .selectable(on, role = Role.Tab) { table.show(i) }.testTag("sheet-tab").padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tab.colour?.let { Box(Modifier.padding(end = 8.dp).size(9.dp).background(Color(it), CircleShape)) }
                Text(tab.name, Modifier.widthIn(max = 220.dp), if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                if (found > 0) Text(
                    found.toString(), Modifier.padding(start = 8.dp).background(scheme.primary, CircleShape).padding(horizontal = 6.dp, vertical = 1.dp), scheme.onPrimary, style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun GoTo(v: SheetView, onClose: () -> Unit) {
    var tries by remember { mutableIntStateOf(0) }
    PromptDialog(
        stringResource(R.string.table_go), v.area?.toString().orEmpty(), onClose, label = stringResource(R.string.table_go_hint),
        error = if (tries > 0) stringResource(R.string.table_go_wrong) else null, allowEmpty = false,
    ) { text ->
        val area = CellNames.area(text.trim())
        if (area == null || area.top >= v.rows.count || area.left >= v.columns.count) tries++ else {
            v.choose(area.top, area.left)
            if (!area.isOne) v.choice = Choice(area.top, area.left, area.bottom.coerceAtMost(v.rows.count - 1), area.right.coerceAtMost(v.columns.count - 1))
            v.wanted = area.top to area.left
            onClose()
        }
    }
}
