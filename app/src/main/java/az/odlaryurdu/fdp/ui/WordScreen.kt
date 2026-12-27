package az.odlaryurdu.fdp.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material.icons.automirrored.rounded.FormatAlignRight
import androidx.compose.material.icons.automirrored.rounded.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.rounded.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.FormatAlignJustify
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatClear
import androidx.compose.material.icons.rounded.FormatColorText
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.FormatStrikethrough
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.Functions
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.SearchOptions
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.word.DOCX_TYPE
import az.odlaryurdu.fdp.word.WordModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Word editor: the document in its pages and the usual tools below. */
@Composable
fun WordScreen(app: AppModel, model: WordModel) {
    when (val phase = model.phase) {
        is WordModel.Phase.Failed -> Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            var leaving by rememberSaveable { mutableStateOf(false) }
            val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DOCX_TYPE)) { to ->
                if (to != null) model.save(to, model.afterSave)
                model.afterSave = {}
            }
            fun saveCopy(then: () -> Unit) {
                model.afterSave = then
                saveCopy.launch(model.title.substringBeforeLast('.') + ".docx")
            }
            BackHandler { if (model.isDirty) leaving = true else app.closeEditor() }
            Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(56.dp), MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.damaged_title), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            Text(phase.reason, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
            Button(model::retry) { Text(stringResource(R.string.try_again)) }
            TextButton({ if (model.isDirty) leaving = true else app.closeEditor() }) { Text(stringResource(R.string.back)) }
            if (leaving) UnsavedDialog({ leaving = false }, onDiscard = app::closeEditor) { saveCopy(app::closeEditor) }
            NextDialog(app, ::saveCopy)
        }
        else -> Editor(app, model)
    }
    (model.phase as? WordModel.Phase.Password)?.let {
        PromptDialog(
            stringResource(R.string.password_needed), "", app::closeEditor, password = true, label = model.title,
            error = if (it.wrong) stringResource(R.string.password_wrong) else null, allowEmpty = false, onConfirm = model::open,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(app: AppModel, model: WordModel) {
    val context = LocalContext.current
    var leaving by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var linking by rememberSaveable { mutableStateOf(false) }
    val base = model.title.substringBeforeLast('.')

    val saveWord = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DOCX_TYPE)) { to ->
        if (to != null) model.save(to, model.afterSave)
        model.afterSave = {}
    }
    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { to ->
        if (to != null) model.savePdf(to, model.afterSave)
        model.afterSave = {}
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { from ->
        if (from != null) app.scope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { Images.forPdf(app.files.readBytes(from)) }.getOrNull() }
            if (bytes == null) model.say(R.string.msg_bad_image) else model.addImage(bytes, if (bytes[0] == 0x89.toByte()) "image/png" else "image/jpeg")
        }
    }

    fun save(then: () -> Unit = {}) {
        if (model.canSaveInPlace()) return model.save(then = then)
        model.afterSave = then
        if (model.uri == null) choosing = true else saveWord.launch("$base.docx")
    }

    BackHandler { if (model.isDirty) leaving = true else app.closeEditor() }
    var searching by rememberSaveable { mutableStateOf(false) }
    fun endSearch() {
        searching = false
        model.endSearch()
    }
    BackHandler(searching, ::endSearch)

    // On its side a phone has hardly any room left beside the keyboard, so the text gets that of the top bar.
    val cramped = WindowInsets.isImeVisible && LocalConfiguration.current.screenHeightDp < 480
    Column(Modifier.fillMaxSize().imePadding()) {
        if (searching) Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 3.dp) {
            SearchBar(remember(model) { WordSearching(model) }, ::endSearch, Modifier.statusBarsPadding())
        } else if (cramped) Spacer(Modifier.statusBarsPadding()) else Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 3.dp) {
            TopBar(
                model, onBack = { if (model.isDirty) leaving = true else app.closeEditor() }, onSave = ::save, onSearch = { searching = true },
                onSaveWord = { saveWord.launch("$base.docx") }, onSavePdf = { savePdf.launch("$base.pdf") },
                onShare = { pdf -> model.share(pdf) { share(context, app.files.shareUri(it), if (pdf) "application/pdf" else DOCX_TYPE) } },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(if (MaterialTheme.colorScheme.isBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainerHighest)) {
            // The view belongs to the document, not to this screen: after a rotation the same one comes back.
            key(model.page) {
                AndroidView({ model.page.apply { (parent as? ViewGroup)?.removeView(this) } }, Modifier.fillMaxSize())
            }
            if (model.phase == WordModel.Phase.Loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
            if (model.clipboardMenu) ClipboardMenu(model, Modifier.align(Alignment.TopCenter).padding(top = 10.dp))
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 6.dp) {
            Tools(model, onImage = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, onLink = { linking = true }, onFormula = model::writeFormula)
        }
    }
    model.formula?.let { draft ->
        FormulaScreen(draft, { model.formula = null }, drawn = false) { written -> model.setFormula(draft, written?.omml) }
    }

    if (choosing) Sheet({ choosing = false; model.afterSave = {} }, stringResource(R.string.word_save_title)) {
        ActionRow(Icons.Rounded.Description, stringResource(R.string.word_save_docx), stringResource(R.string.word_save_docx_hint)) { choosing = false; saveWord.launch("$base.docx") }
        ActionRow(Icons.Rounded.PictureAsPdf, stringResource(R.string.word_save_pdf), stringResource(R.string.word_save_pdf_hint)) { choosing = false; savePdf.launch("$base.pdf") }
    }
    if (linking) PromptDialog(stringResource(R.string.word_link), model.state.link.orEmpty(), { linking = false }, label = "https://") {
        linking = false
        model.setLink(it.trim().ifEmpty { null })
    }
    model.busy?.let {
        AlertDialog(onDismissRequest = {}, title = { Text(stringResource(it)) }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
    }
    if (leaving) UnsavedDialog({ leaving = false }, onDiscard = app::closeEditor) { save(app::closeEditor) }
    NextDialog(app) { save(it) }
}

private class WordSearching(private val model: WordModel) : Searching {
    override val state get() = model.search
    override val count get() = model.found
    override val canReplace get() = true
    override fun find(query: String, options: SearchOptions) = model.find(query, options)
    override fun go(step: Int) = model.nextHit(step)
    override fun replace(new: String) = model.replaceHit(new)
    override fun replaceAll(new: String) = model.replaceAllHits(new)
}

/** Another document waits for the end of this one. */
@Composable
fun NextDialog(app: AppModel, save: (then: () -> Unit) -> Unit) {
    val next = app.openNext ?: return
    fun go() {
        app.openNext = null
        app.closeEditor(reopen = false)
        app.open(next)
    }
    UnsavedDialog({ app.openNext = null }, onDiscard = ::go, onCancel = app::stay) { save(::go) }
}

@Composable
private fun TopBar(model: WordModel, onBack: () -> Unit, onSave: () -> Unit, onSearch: () -> Unit, onSaveWord: () -> Unit, onSavePdf: () -> Unit, onShare: (Boolean) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val ready = model.phase == WordModel.Phase.Ready
    Row(Modifier.statusBarsPadding().heightIn(min = BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = onBack)
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text((if (model.isDirty) "• " else "") + model.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            if (model.pages > 0) Text(stringResource(R.string.word_pages, model.pages), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconAction(Icons.AutoMirrored.Rounded.Undo, R.string.undo, model.state.canUndo, onClick = model::undo)
        // On a narrow screen only what can be used now, or nothing is left for the name.
        if (model.state.canRedo || LocalConfiguration.current.screenWidthDp >= 480) IconAction(Icons.AutoMirrored.Rounded.Redo, R.string.redo, model.state.canRedo, onClick = model::redo)
        if (model.isDirty) IconAction(Icons.Rounded.Save, R.string.save, ready, tint = MaterialTheme.colorScheme.primary, onClick = onSave)
        IconAction(Icons.Rounded.Search, R.string.search, ready, onClick = onSearch)
        Box {
            IconAction(Icons.Rounded.MoreVert, R.string.more, ready) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                @Composable
                fun item(label: Int, onClick: () -> Unit) = DropdownMenuItem({ Text(stringResource(label)) }, { menu = false; onClick() })
                item(R.string.word_save_docx, onSaveWord)
                item(R.string.word_save_pdf, onSavePdf)
                HorizontalDivider()
                item(R.string.word_share_docx) { onShare(false) }
                item(R.string.word_share_pdf) { onShare(true) }
            }
        }
    }
}

@Composable
private fun ClipboardMenu(model: WordModel, modifier: Modifier) = Surface(modifier, RoundedCornerShape(24.dp), MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp) {
    Row(Modifier.padding(horizontal = 6.dp)) {
        @Composable
        fun item(label: Int, onClick: () -> Unit) = TextButton({ onClick() }) { Text(stringResource(label), maxLines = 1) }
        if (model.state.selected) {
            item(R.string.cut) { model.copy(cut = true); model.clipboardMenu = false }
            item(R.string.copy) { model.copy(); model.clipboardMenu = false }
        }
        item(R.string.paste) { model.paste(); model.clipboardMenu = false }
        item(R.string.select_all) { model.selectAll() }
    }
}

private val STYLE_NAMES = mapOf(
    "Normal" to R.string.style_normal, "Title" to R.string.style_title, "Subtitle" to R.string.style_subtitle, "Heading1" to R.string.style_heading1,
    "Heading2" to R.string.style_heading2, "Heading3" to R.string.style_heading3, "Heading4" to R.string.style_heading4, "Quote" to R.string.style_quote,
)

/** Lists get these by themselves; they are not offered as styles. */
private val LIST_STYLES = mapOf("ListBullet" to R.string.word_bullets, "ListNumber" to R.string.word_numbers, "ListParagraph" to R.string.style_list)
private val SIZES = listOf(8f, 9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 32f, 36f, 48f, 72f)

@Composable
private fun Tools(model: WordModel, onImage: () -> Unit, onLink: () -> Unit, onFormula: () -> Unit) {
    val s = model.state
    val ready = model.phase == WordModel.Phase.Ready
    Row(Modifier.navigationBarsPadding().height(BAR_HEIGHT).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
        // A style of the document itself has only a name like "ListParagraph".
        val style = (STYLE_NAMES[s.style ?: "Normal"] ?: LIST_STYLES[s.style?.trimEnd(Char::isDigit)])?.let { stringResource(it) } ?: s.style.orEmpty().replace(Regex("(?<=\\p{Ll})(?=[\\p{Lu}\\d])"), " ")
        Choose(style, R.string.word_style, ready && model.styles.isNotEmpty(), 116) { close ->
            model.styles.sortedBy { STYLE_NAMES.keys.indexOf(it) }.forEach { id -> DropdownMenuItem({ Text(stringResource(STYLE_NAMES.getValue(id))) }, { close(); model.setStyle(id) }) }
        }
        Choose(s.size?.let(::points).orEmpty(), R.string.word_size, ready, 44) { close ->
            SIZES.forEach { v -> DropdownMenuItem({ Text(points(v)) }, { close(); model.run("font-size", "${points(v)}pt") }) }
        }
        Toggle(Icons.Rounded.FormatBold, R.string.word_bold, ready, "bold" in s.on) { model.run("bold") }
        Toggle(Icons.Rounded.FormatItalic, R.string.word_italic, ready, "italic" in s.on) { model.run("italic") }
        Toggle(Icons.Rounded.FormatUnderlined, R.string.tool_underline, ready, "underline" in s.on) { model.run("underline") }
        Toggle(Icons.Rounded.FormatStrikethrough, R.string.tool_strikeout, ready, "strikethrough" in s.on) { model.run("strikethrough") }
        ColorTool(Icons.Rounded.FormatColorText, R.string.word_color, ready, none = false) { model.run("text-color", it ?: "#000000") }
        ColorTool(Icons.Rounded.BorderColor, R.string.word_highlight, ready, none = true) { model.run("highlight-color", it ?: "none") }
        val aligns = listOf(
            Triple("left", Icons.AutoMirrored.Rounded.FormatAlignLeft, R.string.align_left), Triple("center", Icons.Rounded.FormatAlignCenter, R.string.align_center),
            Triple("right", Icons.AutoMirrored.Rounded.FormatAlignRight, R.string.align_right), Triple("justify", Icons.Rounded.FormatAlignJustify, R.string.align_justify),
        )
        Menu((aligns.firstOrNull { it.first == s.align } ?: aligns[0]).second, R.string.word_align, ready) { close ->
            aligns.forEach { (id, icon, name) -> DropdownMenuItem({ Text(stringResource(name)) }, { close(); model.run("text-align", id) }, leadingIcon = { Icon(icon, null) }) }
        }
        Toggle(Icons.AutoMirrored.Rounded.FormatListBulleted, R.string.word_bullets, ready, "bullet-list" in s.on) { model.run("bullet-list") }
        Toggle(Icons.Rounded.FormatListNumbered, R.string.word_numbers, ready, "numbered-list" in s.on) { model.run("numbered-list") }
        IconAction(Icons.AutoMirrored.Rounded.FormatIndentDecrease, R.string.word_indent_less, ready) { model.run("indent-decrease") }
        IconAction(Icons.AutoMirrored.Rounded.FormatIndentIncrease, R.string.word_indent_more, ready) { model.run("indent-increase") }
        Menu(Icons.Rounded.TableChart, R.string.word_table, ready, s.inTable) { close ->
            if (!s.inTable) listOf(2 to 2, 3 to 3, 4 to 3, 5 to 4).forEach { (rows, columns) ->
                DropdownMenuItem({ Text(stringResource(R.string.table_new, rows, columns)) }, { close(); model.addTable(rows, columns) })
            } else listOf(
                R.string.table_row_add to "table-add-row-after", R.string.table_column_add to "table-add-column-after",
                R.string.table_row_delete to "table-delete-row", R.string.table_column_delete to "table-delete-column", R.string.table_delete to "table-delete",
            ).forEach { (name, command) -> DropdownMenuItem({ Text(stringResource(name)) }, { close(); model.run(command) }) }
        }
        IconAction(Icons.Rounded.AddPhotoAlternate, R.string.tool_image, ready, onClick = onImage)
        IconAction(Icons.Rounded.Functions, R.string.formula, ready, onClick = onFormula)
        IconAction(Icons.Rounded.Link, R.string.word_link, ready && (s.selected || s.link != null), onClick = onLink)
        IconAction(Icons.Rounded.FormatClear, R.string.word_clear, ready) { model.run("clear-formatting") }
        IconAction(Icons.Rounded.ContentPaste, R.string.paste, ready, onClick = model::paste)
    }
}

@Composable
private fun Toggle(icon: ImageVector, label: Int, enabled: Boolean, on: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) scheme.primaryContainer else Color.Transparent)) {
        IconAction(icon, label, enabled, tint = if (on) scheme.onPrimaryContainer else null, Modifier.semantics { toggleableState = ToggleableState(on) }, onClick)
    }
}

@Composable
private fun Menu(icon: ImageVector, label: Int, enabled: Boolean, on: Boolean = false, items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Toggle(icon, label, enabled, on) { open = true }
        DropdownMenu(open, { open = false }) { items { open = false } }
    }
}

@Composable
private fun Choose(text: String, label: Int, enabled: Boolean, width: Int, items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = stringResource(label)
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled, role = Role.DropdownList) { open = true }.semantics { contentDescription = "$name: $text" }.height(48.dp).padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, Modifier.widthIn(min = 20.dp, max = width.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) { items { open = false } }
    }
}

@Composable
private fun ColorTool(icon: ImageVector, label: Int, enabled: Boolean, none: Boolean, onChoose: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconAction(icon, label, enabled) { open = true }
    if (open) Sheet({ open = false }, stringResource(label)) {
        ColorRow(null, { c -> open = false; onChoose(c?.let { "#%06x".format(it and 0xFFFFFF) }) }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), allowNone = none)
    }
}
