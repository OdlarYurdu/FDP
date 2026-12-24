package az.odlaryurdu.fdp.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SaveAs
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.AttachmentInfo
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.FieldKind
import az.odlaryurdu.fdp.engine.FormField
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.Speech
import az.odlaryurdu.fdp.reader.Tool
import az.odlaryurdu.fdp.web.FormulaDraft
import az.odlaryurdu.fdp.word.DOCX_TYPE
import az.odlaryurdu.fdp.word.SLIDES_TYPES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a bar takes from the page, with the gap around it. */
val BAR_HEIGHT = 64.dp
private val PANEL_HEIGHT = 56.dp

/** Everything that opens on top of the page. */
enum class Overlay { NONE, EDIT, VIEW, TOOLS, PAGES, PRESENTATION, INFO, PASSWORD, SIGNATURE, OCR, GO_TO, STAMPS, FLATTEN, REDACT }

@Composable
fun ReaderScreen(app: AppModel, model: ReaderModel) {
    when (val phase = model.phase) {
        ReaderModel.Phase.Loading -> Waiting()
        is ReaderModel.Phase.Password -> {
            Box(Modifier.fillMaxSize())
            PromptDialog(
                stringResource(R.string.password_needed), "", app::closeReader, password = true, label = model.title,
                error = if (phase.wrong) stringResource(R.string.password_wrong) else null, allowEmpty = false, onConfirm = model::open,
            )
        }
        is ReaderModel.Phase.Failed -> Column(Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(56.dp), MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.damaged_title), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            Text(phase.reason, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
            Button(app::closeReader) { Text(stringResource(R.string.back)) }
        }
        ReaderModel.Phase.Ready -> MaterialTheme(readingScheme(model.settings)) { OpenDocument(app, model) }
    }
    if (phase(model) != ReaderModel.Phase.Ready) BackHandler { app.closeReader() }
}

private fun phase(model: ReaderModel) = model.phase

@Composable
private fun OpenDocument(app: AppModel, model: ReaderModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var chrome by rememberSaveable { mutableStateOf(true) }
    var panel by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(PanelTab.CONTENTS) }
    var overlay by rememberSaveable { mutableStateOf(Overlay.NONE) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var annotating by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val marker = remember { MarkerPlace() }
    var settleFirst by remember { mutableStateOf(false) }
    var signatureField by remember { mutableStateOf<FormField?>(null) }
    var openLink by remember { mutableStateOf<String?>(null) }

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { to ->
        if (to != null) model.save(to, then = model.afterSaveAs)
        model.afterSaveAs = {}
    }
    val textOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { it?.let(model::exportText) }
    val wordOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DOCX_TYPE)) { to ->
        val from = model.wordFile
        model.wordFile = null
        if (from != null) app.scope.launch {
            val ok = to == null || withContext(Dispatchers.IO) { runCatching { app.files.write(from, to) }.isSuccess }
            if (to != null) if (ok) model.say(R.string.msg_saved) else model.say(R.string.msg_failed, model.title)
            from.delete()
        }
    }
    val imageOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { it?.let { to -> model.exportImage(model.currentPage, to) } }
    val attachmentOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { to ->
        val a = model.attachment
        if (to != null && a != null) app.scope.launch {
            val bytes = model.contentOf(a) ?: return@launch
            val ok = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(to, "wt")!!.use { it.write(bytes) } }.isSuccess }
            if (ok) model.say(R.string.msg_saved) else model.say(R.string.msg_failed, a.name)
        }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { from ->
        if (from != null) app.scope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { Images.forPdf(app.files.readBytes(from)) }.getOrNull() }
            if (bytes == null) model.say(R.string.msg_bad_image) else model.addImage(bytes, 0.5f)
        }
    }

    fun save(then: () -> Unit = {}) {
        if (model.canSaveInPlace()) model.save(then = then) else {
            model.afterSaveAs = then
            saveAs.launch(model.title.substringBeforeLast('.') + ".pdf")
        }
    }

    /** Marks made on the pages are not part of the Word document, so they are settled first. */
    fun editWord() {
        if (model.isDirty) settleFirst = true else app.editWord()
    }

    fun leave() {
        if (model.isDirty) leaving = true else app.closeReader()
    }

    fun endModes() {
        annotating = false
        model.choose(Tool.VIEW)
    }

    BackHandler {
        when {
            panel -> panel = false
            model.selection != null -> model.clearSelection()
            model.selectedAnnot != null -> model.deselect()
            searching -> { searching = false; model.endSearch() }
            annotating || model.tool != Tool.VIEW -> endModes()
            model.canGoBack -> model.goBack()
            else -> leave()
        }
    }

    KeepScreenOn(model.settings.keepScreenOn)
    val showChrome = chrome || annotating || model.tool != Tool.VIEW || searching
    SystemBars(showChrome || overlay != Overlay.NONE, MaterialTheme.colorScheme.isDark)

    val colors = pageColors(model.settings.colorMode, model.settings.comfort)
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.desk).sideInsetsPadding()) {
        val wide = maxWidth >= 840.dp
        val top = with(density) { WindowInsets.statusBars.getTop(this) + BAR_HEIGHT.toPx() }
        val bottom = with(density) { WindowInsets.navigationBars.getBottom(this) + BAR_HEIGHT.toPx() }
        Row {
            AnimatedVisibility(wide && panel) {
                Surface(Modifier.width(320.dp).fillMaxHeight(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    SidePanel(model, tab, { tab = it }, {}, { model.attachment = it; attachmentOut.launch(it.name) }, Modifier.statusBarsPadding().navigationBarsPadding())
                }
            }
            Box(Modifier.weight(1f)) {
                PageView(
                    model, top, bottom, colors,
                    onLink = { if (isWebLink(it)) openLink = it else model.say(R.string.msg_link_blocked) },
                    onTapEmpty = { if (!annotating && !searching) chrome = !chrome },
                    marker = marker, onMarker = { overlay = Overlay.GO_TO },
                )
                PageMarker(model, showChrome, marker) { overlay = Overlay.GO_TO }
                SelectionBar(model, app.speech, onSearch = {
                    searching = true
                    model.find(it)
                })
                AnnotationActions(model)

                androidx.compose.animation.AnimatedVisibility(showChrome, Modifier.align(Alignment.TopCenter), fadeIn(), fadeOut()) {
                    // The clock stays readable whatever the page has below it.
                    val shade = MaterialTheme.colorScheme.surface
                    Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(shade.copy(alpha = 0.92f), shade.copy(alpha = 0.7f), shade.copy(alpha = 0f)))).statusBarsPadding().height(BAR_HEIGHT / 2))
                }
                androidx.compose.animation.AnimatedVisibility(showChrome, Modifier.align(Alignment.TopCenter), slideInVertically(BAR_MOVE) { -it } + fadeIn(), slideOutVertically(BAR_MOVE) { -it } + fadeOut()) {
                    Panel(Modifier.statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp).widthIn(max = 720.dp)) {
                        if (searching) SearchBar(model, onList = { tab = PanelTab.RESULTS; panel = true }, onClose = { searching = false; model.endSearch() })
                        else TopBar(
                            model, onBack = ::leave, onSearch = { searching = true }, onSave = { save() },
                            onMenu = { action ->
                                when (action) {
                                    FileAction.SAVE_AS -> saveAs.launch(model.title.substringBeforeLast('.') + ".pdf")
                                    FileAction.SHARE -> scope.launch { model.sharedCopy()?.let { share(context, app.files.shareUri(it), fileType(it.name)) } }
                                    FileAction.PRINT -> scope.launch { model.sharedCopy(withoutPassword = true)?.let { printPdf(context, model.title, it, model.pageCount) } }
                                    FileAction.WORD -> model.toWord { model.wordFile = it; wordOut.launch(model.title.substringBeforeLast('.') + ".docx") }
                                    FileAction.TEXT -> textOut.launch(model.title.substringBeforeLast('.') + ".txt")
                                    FileAction.IMAGE -> imageOut.launch("${model.title.substringBeforeLast('.')}-${model.currentPage + 1}.png")
                                    FileAction.PASSWORD -> overlay = Overlay.PASSWORD
                                    FileAction.INFO -> overlay = Overlay.INFO
                                }
                            },
                        )
                    }
                }
                androidx.compose.animation.AnimatedVisibility(showChrome, Modifier.align(Alignment.BottomCenter), slideInVertically(BAR_MOVE) { it } + fadeIn(), slideOutVertically(BAR_MOVE) { it } + fadeOut()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        SpeechBar(app.speech, model)
                        Panel(Modifier.navigationBarsPadding().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp).widthIn(max = 560.dp)) {
                            when {
                                annotating -> AnnotationBar(model, onStamps = { overlay = Overlay.STAMPS }, onClose = ::endModes)
                                model.tool != Tool.VIEW -> ModeHint(model.tool, ::endModes)
                                else -> BottomBar(
                                    model,
                                    onPanel = { panel = !panel },
                                    onView = { overlay = Overlay.VIEW },
                                    onAnnotate = {
                                        annotating = true
                                        model.choose(Tool.HIGHLIGHT)
                                    },
                                    onEditText = { if (model.word != null && !model.isSlides) editWord() else overlay = Overlay.EDIT },
                                    onTools = { overlay = Overlay.TOOLS },
                                )
                            }
                        }
                    }
                }
            }
        }
        if (!wide) Drawer(panel, { panel = false }) {
            SidePanel(model, tab, { tab = it }, { panel = false }, { model.attachment = it; attachmentOut.launch(it.name) }, Modifier.statusBarsPadding().navigationBarsPadding())
        }
    }

    // ---- Overlays -----------------------------------------------------------------------------

    val close = { overlay = Overlay.NONE }
    model.formula?.let { draft ->
        FormulaScreen(draft, { model.formula = null }) { written ->
            if (model.formula !== draft) return@FormulaScreen
            model.formula = null
            val drawing = written?.drawing
            if (drawing != null) model.setFormula(drawing, draft.place) else draft.place?.let(model::deleteAnnot)
        }
    }
    when (overlay) {
        Overlay.NONE -> Unit
        Overlay.EDIT -> Sheet(close, stringResource(R.string.bar_edit_text)) {
            ChoiceCard(Icons.Rounded.Description, stringResource(R.string.edit_word), stringResource(R.string.edit_word_hint), model.canCopy) { close(); app.editAsWord() }
            ChoiceCard(Icons.Rounded.EditNote, stringResource(R.string.edit_in_place), stringResource(R.string.edit_in_place_hint), model.canEdit) { close(); model.choose(Tool.EDIT_TEXT) }
        }
        Overlay.VIEW -> ViewSheet(model, close)
        Overlay.TOOLS -> ToolsSheet(model, close) { action ->
            close()
            when (action) {
                ToolAction.PAGES -> overlay = Overlay.PAGES
                ToolAction.OCR -> overlay = Overlay.OCR
                ToolAction.SIGNATURE -> overlay = Overlay.SIGNATURE
                ToolAction.IMAGE -> pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                ToolAction.FORMULA -> model.formula = FormulaDraft()
                ToolAction.READ_ALOUD -> readAloud(app.speech, model)
                ToolAction.PRESENTATION -> overlay = Overlay.PRESENTATION
                ToolAction.COPY_AREA -> model.choose(Tool.AREA)
                ToolAction.REDACT -> model.choose(Tool.REDACT)
                ToolAction.APPLY_REDACTIONS -> overlay = Overlay.REDACT
                ToolAction.FLATTEN -> overlay = Overlay.FLATTEN
            }
        }
        Overlay.PAGES -> PagesScreen(app, model, close)
        Overlay.PRESENTATION -> Presentation(model, close)
        Overlay.INFO -> InfoSheet(model, close)
        Overlay.PASSWORD -> PasswordDialog(model, close) { protection ->
            if (model.canSaveInPlace()) model.save(encryption = protection) else model.say(R.string.msg_save_first)
        }
        Overlay.SIGNATURE -> SignatureSheet({ close(); signatureField = null }) { png ->
            close()
            model.addImage(png, 0.35f, signatureField)
            signatureField = null
        }
        Overlay.OCR -> OcrSheet(app, model, close)
        Overlay.GO_TO -> PromptDialog(stringResource(R.string.go_to_page, model.pageCount), "${model.currentPage + 1}", close, number = true, allowEmpty = false) {
            close()
            it.trim().toIntOrNull()?.let { n -> model.goTo(n.coerceIn(1, model.pageCount) - 1) }
        }
        Overlay.STAMPS -> StampSheet(model, close)
        Overlay.FLATTEN -> ConfirmDialog(stringResource(R.string.flatten), stringResource(R.string.flatten_text), stringResource(R.string.flatten), close, onConfirm = model::flatten)
        Overlay.REDACT -> ConfirmDialog(
            stringResource(R.string.redact_apply), stringResource(R.string.redact_apply_text), stringResource(R.string.redact_apply), close, dangerous = true,
        ) {
            endModes()
            model.applyRedactions()
        }
    }

    model.textEdit?.let { edit ->
        val draft = edit.formula
        if (draft == null) TextEditSheet(model, edit)
        else FormulaScreen(draft, { edit.formula = null }) { written ->
            if (edit.formula !== draft) return@FormulaScreen
            edit.formula = null
            edit.setFormula(written?.drawing, draft.place)
        }
    }
    model.newText?.let {
        PromptDialog(stringResource(if (model.tool == Tool.NOTE) R.string.tool_note else R.string.tool_text), "", { model.newText = null }, singleLine = false, allowEmpty = false, onConfirm = model::addText)
    }
    model.openField?.let { f ->
        if (f.kind == FieldKind.SIGNATURE) {
            LaunchedEffect(f) {
                model.openField = null
                if (!f.signed) {
                    signatureField = f
                    overlay = Overlay.SIGNATURE
                }
            }
        } else {
            FieldDialog(model, f)
        }
    }
    model.areaCopy?.let { AreaDialog(app, it) { model.areaCopy = null } }
    openLink?.let { uri ->
        ConfirmDialog(stringResource(R.string.open_link), uri, stringResource(R.string.open), { openLink = null }) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)) }.onFailure { model.say(R.string.msg_no_app) }
        }
    }
    model.busy?.let { b ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(b.label)) },
            text = { if (b.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ b.progress }, Modifier.fillMaxWidth()) },
            confirmButton = { b.cancel?.let { TextButton(it) { Text(stringResource(R.string.cancel)) } } },
        )
    }
    if (settleFirst) UnsavedDialog({ settleFirst = false }, onDiscard = { app.editWord { then -> model.discardChanges(); then() } }) { app.editWord(::save) }
    if (leaving) UnsavedDialog({ leaving = false }, onDiscard = app::closeReader) { save(app::closeReader) }
    app.openNext?.let { next ->
        fun go() {
            app.openNext = null
            app.closeReader()
            app.open(next)
        }
        UnsavedDialog(app::stay, onDiscard = ::go) { save(::go) }
    }
}

@Composable
fun UnsavedDialog(onDismiss: () -> Unit, onDiscard: () -> Unit, onSave: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.unsaved_title)) },
    text = { Text(stringResource(R.string.unsaved_text)) },
    confirmButton = { TextButton({ onDismiss(); onSave() }) { Text(stringResource(R.string.save)) } },
    dismissButton = {
        Row {
            TextButton({ onDismiss(); onDiscard() }) { Text(stringResource(R.string.discard), color = MaterialTheme.colorScheme.error) }
            TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    },
)

@Composable
private fun Drawer(open: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    val name = stringResource(R.string.close)
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).pointerInput(Unit) { detectTapGestures { onClose() } }.clickable(onClickLabel = name, onClick = onClose))
    }
    AnimatedVisibility(open, enter = slideInHorizontally { -it }, exit = slideOutHorizontally { -it }) {
        Surface(Modifier.widthIn(max = 340.dp).fillMaxWidth(0.86f).fillMaxHeight(), RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp), MaterialTheme.colorScheme.surfaceContainerLow, shadowElevation = 8.dp) { content() }
    }
}

/** Quick at first, soft at the end. */
private val BAR_MOVE = tween<IntOffset>(260, easing = FastOutSlowInEasing)

// ---- Bars -------------------------------------------------------------------------------------

private enum class FileAction { SAVE_AS, SHARE, PRINT, WORD, TEXT, IMAGE, PASSWORD, INFO }

@Composable
private fun TopBar(model: ReaderModel, onBack: () -> Unit, onSearch: () -> Unit, onSave: () -> Unit, onMenu: (FileAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.height(PANEL_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = onBack)
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text((if (model.isDirty) "• " else "") + model.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.page_of, model.currentPage + 1, model.pageCount), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (model.canUndo || model.canRedo) {
            IconAction(Icons.AutoMirrored.Rounded.Undo, R.string.undo, model.canUndo, onClick = model::undo)
            IconAction(Icons.AutoMirrored.Rounded.Redo, R.string.redo, model.canRedo, onClick = model::redo)
        }
        if (model.isDirty) IconAction(Icons.Rounded.Save, R.string.save, tint = MaterialTheme.colorScheme.primary, onClick = onSave)
        IconAction(Icons.Rounded.Search, R.string.search, onClick = onSearch)
        Box {
            IconAction(Icons.Rounded.MoreVert, R.string.more) { menu = true }
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
                val marked = model.bookmarks.any { it.page == model.currentPage }
                @Composable
                fun item(label: Int, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) =
                    DropdownMenuItem({ Text(stringResource(label)) }, { menu = false; onClick() }, leadingIcon = { Icon(icon, null) }, enabled = enabled)
                item(if (marked) R.string.bookmark_remove else R.string.bookmark_add, if (marked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder) { model.toggleBookmark(model.currentPage) }
                HorizontalDivider()
                if (model.isPdf) item(if (model.word != null) R.string.word_save_pdf else R.string.save_as, Icons.Rounded.SaveAs) { onMenu(FileAction.SAVE_AS) }
                item(R.string.share, Icons.Rounded.Share) { onMenu(FileAction.SHARE) }
                if (model.isPdf) item(R.string.print, Icons.Rounded.Print) { onMenu(FileAction.PRINT) }
                if (model.word == null || model.isSlides) item(R.string.export_word, Icons.Rounded.Description, model.canCopy) { onMenu(FileAction.WORD) }
                item(R.string.export_text, Icons.AutoMirrored.Rounded.Notes, model.canCopy) { onMenu(FileAction.TEXT) }
                item(R.string.export_image, Icons.Rounded.Image, model.canCopy) { onMenu(FileAction.IMAGE) }
                HorizontalDivider()
                if (model.isPdf && model.word == null) item(R.string.password, Icons.Rounded.Lock) { onMenu(FileAction.PASSWORD) }
                item(R.string.properties, Icons.Rounded.Info) { onMenu(FileAction.INFO) }
            }
        }
    }
}

@Composable
private fun BottomBar(model: ReaderModel, onPanel: () -> Unit, onView: () -> Unit, onAnnotate: () -> Unit, onEditText: () -> Unit, onTools: () -> Unit) {
    Row(Modifier.height(PANEL_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        BarButton(Icons.AutoMirrored.Rounded.Toc, R.string.bar_contents, onClick = onPanel)
        BarButton(Icons.Rounded.Tune, R.string.bar_view, onClick = onView)
        BarButton(Icons.Rounded.Brush, R.string.bar_annotate, model.canAnnotate, onAnnotate)
        BarButton(Icons.Rounded.EditNote, R.string.bar_edit_text, model.canEdit || model.canCopy, onEditText)
        BarButton(Icons.Rounded.Apps, R.string.bar_tools, onClick = onTools)
    }
}

@Composable
private fun RowScope.BarButton(icon: ImageVector, label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.35f)
    Column(
        Modifier.weight(1f).fillMaxHeight().padding(vertical = 4.dp).clip(RoundedCornerShape(18.dp)).clickable(enabled, role = Role.Button, onClick = onClick),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint)
        Text(stringResource(label), Modifier.padding(top = 2.dp), tint, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ModeHint(tool: Tool, onDone: () -> Unit) {
    val text = when (tool) {
        Tool.EDIT_TEXT -> R.string.hint_edit_text
        Tool.AREA -> R.string.hint_area
        Tool.REDACT -> R.string.hint_redact
        else -> R.string.hint_draw
    }
    Row(Modifier.heightIn(min = PANEL_HEIGHT).fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(text), Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
        TextButton(onDone) { Text(stringResource(R.string.done)) }
    }
}

/** Page number that doubles as a handle for fast scrolling. */
@Composable
private fun BoxScope.PageMarker(model: ReaderModel, visible: Boolean, place: MarkerPlace, onClick: () -> Unit) {
    val vp = model.viewport
    if (model.pageCount < 2 || !vp.isReady) return
    val density = LocalDensity.current
    val name = stringResource(R.string.go_to)
    val track = with(density) { vp.height - (BAR_HEIGHT * 2 + 130.dp).toPx() }
    if (track <= 0) return
    AnimatedVisibility(visible, Modifier.align(Alignment.TopEnd), fadeIn(), fadeOut()) {
        DisposableEffect(place) { onDispose { place.bounds = null } }
        // Without a touch handler of its own: see MarkerPlace.
        Box(
            Modifier.statusBarsPadding().padding(top = BAR_HEIGHT + 12.dp).offset { IntOffset(0, (track * vp.progress).toInt()) }
                .onGloballyPositioned {
                    place.bounds = it.boundsInRoot()
                    place.track = track
                }
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    onClick(name) { onClick(); true }
                }
                .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.82f), RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp)),
        ) {
            Row(Modifier.padding(start = 8.dp, end = 12.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.UnfoldMore, null, Modifier.size(16.dp), MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.7f))
                Text("${model.currentPage + 1}", Modifier.padding(start = 4.dp), MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

// ---- System -----------------------------------------------------------------------------------

@Composable
private fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
fun SystemBars(visible: Boolean, dark: Boolean? = null) {
    val view = LocalView.current
    if (dark != null) DisposableEffect(dark) {
        val controller = (view.context as? android.app.Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        val before = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = !dark
        controller?.isAppearanceLightNavigationBars = !dark
        onDispose {
            if (before != null) {
                controller.isAppearanceLightStatusBars = before
                controller.isAppearanceLightNavigationBars = before
            }
        }
    }
    DisposableEffect(visible) {
        val window = (view.context as? android.app.Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) controller?.show(WindowInsetsCompat.Type.systemBars()) else controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** What other apps are told about a file they get. */
fun fileType(name: String) = when (name.substringAfterLast('.').lowercase()) {
    "pdf" -> "application/pdf"
    "docx" -> DOCX_TYPE
    else -> SLIDES_TYPES[name.substringAfterLast('.').lowercase()] ?: "*/*"
}

/** Links to other places, such as files or commands of other apps, are not followed: a document may come from anyone. */
fun isWebLink(uri: String) = uri.substringBefore(':', "").lowercase() in setOf("http", "https", "mailto", "tel")

fun share(context: Context, uri: Uri, type: String) {
    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(send, null))
}

/** Several files at once, each with its type. */
fun share(context: Context, files: List<Pair<Uri, String>>) {
    if (files.size == 1) return share(context, files[0].first, files[0].second)
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType(files.map { it.second }.distinct().singleOrNull() ?: "*/*")
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map { it.first })).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, files[0].first).apply { files.drop(1).forEach { addItem(ClipData.Item(it.first)) } }
    context.startActivity(Intent.createChooser(send, null))
}

fun shareText(context: Context, text: String) =
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

private fun readAloud(speech: Speech, model: ReaderModel) = speech.readDocument(
    model.currentPage, model.pageCount, model.settings.speechRate, model::plainText,
    onPage = { if (it != model.currentPage) model.goTo(it, jump = false) },
    onFailure = { model.say(R.string.msg_no_speech) },
)
