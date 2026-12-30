package az.odlaryurdu.fdp.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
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
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.engine.Encryption
import az.odlaryurdu.fdp.engine.FieldKind
import az.odlaryurdu.fdp.engine.SearchOptions
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.Speech
import az.odlaryurdu.fdp.reader.Tool
import az.odlaryurdu.fdp.web.FormulaDraft
import az.odlaryurdu.fdp.table.XlsxBook
import az.odlaryurdu.fdp.table.old.OldBook
import az.odlaryurdu.fdp.text.TextPages
import az.odlaryurdu.fdp.word.DOCX_TYPE
import az.odlaryurdu.fdp.word.OLD_SLIDES
import az.odlaryurdu.fdp.word.OLD_SLIDES_TYPE
import az.odlaryurdu.fdp.word.OLD_WORD_TYPE
import az.odlaryurdu.fdp.word.SLIDES_TYPES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a bar takes from the page, with the gap around it. */
val BAR_HEIGHT = 64.dp
internal val PANEL_HEIGHT = 56.dp

/** Everything that opens on top of the page. */
enum class Overlay { NONE, EDIT, VIEW, TOOLS, PAGES, PRESENTATION, INFO, PASSWORD, SIGNATURE, OCR, GO_TO, STAMPS, FLATTEN, REDACT, SPLIT, SHRINK, AI }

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
        is ReaderModel.Phase.Failed -> Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(56.dp), MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.damaged_title), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleLarge)
            Text(phase.reason, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
            Button(app::closeReader) { Text(stringResource(R.string.back)) }
        }
        ReaderModel.Phase.Table -> MaterialTheme(readingScheme(model.settings)) { TableScreen(app, model) }
        ReaderModel.Phase.Ready -> MaterialTheme(readingScheme(model.settings)) {
            var begins by remember(model) { mutableStateOf(model.isNew && !model.isTable && app.readers.size == 1) }
            SideEffect { model.isNew = false }
            if (begins) FirstLook(model, app::closeReader) { begins = false } else OpenDocument(app, model)
        }
    }
    if (phase(model).let { it != ReaderModel.Phase.Ready && it != ReaderModel.Phase.Table }) BackHandler { app.closeReader() }
}

private fun phase(model: ReaderModel) = model.phase

/** The clock stays readable whatever the page has below it. */
@Composable
internal fun Shade(modifier: Modifier = Modifier) {
    val shade = MaterialTheme.colorScheme.surface
    Box(modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(shade.copy(alpha = 0.92f), shade.copy(alpha = 0.7f), shade.copy(alpha = 0f)))).statusBarsPadding().height(BAR_HEIGHT / 2))
}

@OptIn(ExperimentalLayoutApi::class)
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
    var replacing by rememberSaveable { mutableStateOf(false) }
    /** The bar for searching begins anew whenever a search is asked for, also while it is open. */
    var searches by rememberSaveable { mutableIntStateOf(0) }
    var annotating by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    /** To the table that these are the pages of. */
    var returning by remember { mutableStateOf(false) }
    val marker = remember { MarkerPlace() }
    var settleFirst by remember { mutableStateOf(false) }
    var openLink by remember { mutableStateOf<String?>(null) }
    var opening by rememberSaveable { mutableStateOf(false) }
    val pickFile = rememberFilePicker(app)
    val several = app.readers.size > 1
    val tabs = if (several) TABS_HEIGHT else 0.dp

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { to ->
        if (to != null) model.saving.save(to, model.saveAsProtection, model.afterSaveAs)
        model.afterSaveAs = {}
        model.saveAsProtection = Encryption.Keep
    }
    val textOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { it?.let(model.copies::exportText) }
    val wordOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DOCX_TYPE)) { to ->
        val from = model.wordFile
        model.wordFile = null
        if (from != null) app.scope.launch {
            val ok = to == null || withContext(Dispatchers.IO) { runCatching { app.files.write(from, to) }.isSuccess }
            if (to != null) if (ok) model.say(R.string.msg_saved) else model.say(R.string.msg_failed, model.title)
            from.delete()
        }
    }
    val imageOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { it?.let { to -> model.copies.exportImage(model.currentPage, to) } }
    val attachmentOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { to ->
        val a = model.attachment
        if (to != null && a != null) app.scope.launch {
            val bytes = model.contentOf(a) ?: return@launch
            val ok = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(to, "wt")!!.use { it.write(bytes) } }.isSuccess }
            if (ok) model.say(R.string.msg_saved) else model.say(R.string.msg_failed, a.name)
        }
    }
    val appendix = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) model.pages.append(it) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { from ->
        if (from != null) app.scope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { Images.forPdf(app.files.readBytes(from)) }.getOrNull() }
            if (bytes == null) model.say(R.string.msg_bad_image) else model.marks.addImage(bytes, 0.5f)
        }
    }

    fun save(then: () -> Unit = {}) {
        if (model.saving.canSaveInPlace()) model.saving.save(then = then) else {
            model.afterSaveAs = then
            saveAs.launch(model.title.substringBeforeLast('.') + ".pdf")
        }
    }

    fun editOffice(first: (then: () -> Unit) -> Unit = { it() }) = if (model.isSlides) app.editSlides(first) else app.editWord(first)

    /** Marks made on the pages are not part of the document of Office, so they are settled first. */
    fun editSettled() {
        if (model.isDirty) settleFirst = true else editOffice()
    }

    fun leave() {
        if (model.isDirty) leaving = true else app.close(model)
    }

    fun back() {
        if (!model.isTable) leave() else if (model.isDirty) returning = true else model.showTable()
    }

    fun endModes() {
        annotating = false
        model.marks.choose(Tool.VIEW)
    }

    fun startSearch(replaces: Boolean = false) {
        replacing = replaces
        searching = true
        searches++
    }

    BackHandler {
        when {
            panel -> panel = false
            model.writing.textEdit != null -> model.writing.finishText()
            model.letters.selection != null -> model.letters.clearSelection()
            model.marks.selectedAnnot != null -> model.marks.deselect()
            searching -> { searching = false; model.finder.endSearch() }
            annotating || model.marks.tool != Tool.VIEW -> endModes()
            model.canGoBack -> model.goBack()
            else -> back()
        }
    }

    KeepScreenOn(model.settings.keepScreenOn)
    // While one types what to look for, the page needs the little space that the keyboard leaves.
    val typing = searching && WindowInsets.isImeVisible
    val showChrome = chrome || annotating || model.marks.tool != Tool.VIEW || searching
    SystemBars(showChrome || overlay != Overlay.NONE, MaterialTheme.colorScheme.isDark)

    val colors = pageColors(model.settings.colorMode, model.settings.comfort)
    // The room for the page stays the same while the system bars come and go, or everything would be laid out anew.
    val sides = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.desk).windowInsetsPadding(sides)) {
        val wide = maxWidth >= 840.dp
        val top = with(density) { WindowInsets.statusBarsIgnoringVisibility.getTop(this) + (BAR_HEIGHT + tabs).toPx() }
        val bottom = with(density) { WindowInsets.navigationBarsIgnoringVisibility.getBottom(this) + BAR_HEIGHT.toPx() }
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
                PageMarker(model, showChrome, marker, tabs) { overlay = Overlay.GO_TO }
                SelectionBar(model, app.speech, onSearch = {
                    model.finder.find(it)
                    startSearch()
                })
                AnnotationActions(model)

                androidx.compose.animation.AnimatedVisibility(showChrome, Modifier.align(Alignment.TopCenter), fadeIn(), fadeOut()) { Shade() }
                // The bar for searching is higher than the usual one. What is found must not disappear behind it.
                var above by remember { mutableIntStateOf(0) }
                LaunchedEffect(model, searching, above) {
                    val seen = model.finder.isHitVisible
                    model.viewport.coverTopBy(if (searching) above.toFloat() else 0f)
                    if (seen) model.finder.showHit(model.finder.search.current)
                }
                DisposableEffect(model) { onDispose { model.viewport.coverTopBy(0f) } }
                // On a phone held sideways there was no room for it beside the keyboard.
                val isLow = LocalConfiguration.current.screenHeightDp < 480
                LaunchedEffect(typing) { if (searching && !typing && isLow) model.finder.showHit(model.finder.search.current) }
                androidx.compose.animation.AnimatedVisibility(showChrome, Modifier.align(Alignment.TopCenter), slideInVertically(BAR_MOVE) { -it } + fadeIn(), slideOutVertically(BAR_MOVE) { -it } + fadeOut()) {
                    Panel(Modifier.onSizeChanged { above = it.height }.statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp).widthIn(max = 720.dp)) {
                        Column {
                            Swap(searching) { search ->
                            if (search) key(searches) {
                                SearchBar(remember(model) { PdfSearching(model) }, { searching = false; model.finder.endSearch() }, replaces = replacing) { tab = PanelTab.RESULTS; panel = true }
                            } else TopBar(
                            model, onBack = ::back, onOpen = { opening = true }.takeUnless { several }, onSearch = { startSearch() }, onSave = { save() }, onPresent = { overlay = Overlay.PRESENTATION },
                            onMenu = { action ->
                                when (action) {
                                    FileAction.SAVE_AS -> saveAs.launch(model.title.substringBeforeLast('.') + ".pdf")
                                    FileAction.SHARE -> model.saving.send(print = false)
                                    FileAction.PRINT -> model.saving.send(print = true)
                                    FileAction.WORD -> model.copies.toWord { model.wordFile = it; wordOut.launch(model.title.substringBeforeLast('.') + ".docx") }
                                    FileAction.TEXT -> textOut.launch(model.title.substringBeforeLast('.') + ".txt")
                                    FileAction.IMAGE -> imageOut.launch("${model.title.substringBeforeLast('.')}-${model.currentPage + 1}.png")
                                    FileAction.PASSWORD -> overlay = Overlay.PASSWORD
                                    FileAction.INFO -> overlay = Overlay.INFO
                                    FileAction.AI -> overlay = Overlay.AI
                                }
                            },
                        )
                            }
                            if (several) DocumentTabs(app, model, onClose = ::leave) { opening = true }
                            if (app.opening) LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                // What is found must not be behind the keyboard either.
                if (searching) Spacer(Modifier.align(Alignment.BottomCenter).covering(model.viewport).imePadding().fillMaxWidth().height(1.dp))
                androidx.compose.animation.AnimatedVisibility(showChrome && !typing, Modifier.align(Alignment.BottomCenter), slideInVertically(BAR_MOVE) { it } + fadeIn(), slideOutVertically(BAR_MOVE) { it } + fadeOut()) {
                    // On a small phone the panel for text may need all the height there is, but not the place of the clock.
                    Column(Modifier.statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                        SpeechBar(app.speech, model)
                        Panel(Modifier.navigationBarsPadding().imePadding().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp).widthIn(max = if (model.writing.textEdit != null && LocalConfiguration.current.screenHeightDp < 480) 800.dp else 560.dp)) {
                            val edit = model.writing.textEdit
                            if (edit != null) TextEditPanel(model, edit) else Swap(if (annotating) null else model.marks.tool) { tool -> when (tool) {
                                null -> AnnotationBar(model, onStamps = { overlay = Overlay.STAMPS }, onClose = ::endModes)
                                Tool.VIEW -> BottomBar(
                                    model,
                                    onPanel = { panel = !panel },
                                    onView = { overlay = Overlay.VIEW },
                                    onAnnotate = {
                                        annotating = true
                                        model.marks.choose(Tool.HIGHLIGHT)
                                    },
                                    onEditText = { if (model.word != null && !model.isSlides && !model.isText) editSettled() else overlay = Overlay.EDIT },
                                    onTools = { overlay = Overlay.TOOLS },
                                )
                                else -> ModeHint(tool, ::endModes)
                            } }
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
    model.marks.formula?.let { draft ->
        FormulaScreen(draft, { model.marks.formula = null }) { written ->
            if (model.marks.formula !== draft) return@FormulaScreen
            model.marks.formula = null
            val drawing = written?.drawing
            if (drawing != null) model.marks.setFormula(drawing, draft.place) else draft.place?.let(model.marks::deleteAnnot)
        }
    }
    when (overlay) {
        Overlay.NONE -> Unit
        Overlay.EDIT -> Sheet(close, stringResource(R.string.bar_edit_text)) {
            if (model.isSlides) ChoiceCard(Icons.Rounded.Slideshow, stringResource(R.string.edit_slides), stringResource(R.string.edit_slides_hint)) { close(); editSettled() }
            ChoiceCard(Icons.Rounded.Description, stringResource(R.string.edit_word), stringResource(R.string.edit_word_hint), model.canCopy) { close(); app.editAsWord() }
            ChoiceCard(Icons.Rounded.EditNote, stringResource(R.string.edit_in_place), stringResource(R.string.edit_in_place_hint), model.canEdit) { close(); model.marks.choose(Tool.EDIT_TEXT) }
        }
        Overlay.VIEW -> ViewSheet(model, close)
        Overlay.TOOLS -> ToolsSheet(model, close) { action ->
            close()
            when (action) {
                ToolAction.PAGES -> overlay = Overlay.PAGES
                ToolAction.OCR -> overlay = Overlay.OCR
                ToolAction.SIGNATURE -> overlay = Overlay.SIGNATURE
                ToolAction.IMAGE -> pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                ToolAction.FORMULA -> model.marks.formula = FormulaDraft()
                ToolAction.READ_ALOUD -> readAloud(app.speech, model)
                ToolAction.PRESENTATION -> overlay = Overlay.PRESENTATION
                ToolAction.REPLACE -> startSearch(replaces = true)
                ToolAction.COPY_AREA -> model.marks.choose(Tool.AREA)
                ToolAction.REDACT -> model.marks.choose(Tool.REDACT)
                ToolAction.APPLY_REDACTIONS -> overlay = Overlay.REDACT
                ToolAction.FLATTEN -> overlay = Overlay.FLATTEN
                ToolAction.MERGE -> appendix.launch(arrayOf("application/pdf"))
                ToolAction.SPLIT -> overlay = Overlay.SPLIT
                ToolAction.SHRINK -> overlay = Overlay.SHRINK
            }
        }
        Overlay.PAGES -> PagesScreen(app, model, close)
        Overlay.PRESENTATION -> Presentation(model, close)
        Overlay.INFO -> InfoSheet(model, close)
        Overlay.AI -> AiCheckSheet(model, close)
        Overlay.PASSWORD -> PasswordDialog(model, close) { protection ->
            if (model.saving.canSaveInPlace()) model.saving.save(encryption = protection) else {
                // The protected file has to go somewhere else.
                model.saveAsProtection = protection
                saveAs.launch(model.title.substringBeforeLast('.') + ".pdf")
            }
        }
        Overlay.SIGNATURE -> SignatureSheet({ close(); model.signatureField = null }) { png ->
            close()
            model.marks.addImage(png, 0.35f, model.signatureField)
            model.signatureField = null
        }
        Overlay.OCR -> OcrSheet(app, model, close)
        Overlay.GO_TO -> PromptDialog(stringResource(R.string.go_to_page, model.pageCount), "${model.currentPage + 1}", close, number = true, allowEmpty = false) {
            close()
            it.trim().toIntOrNull()?.let { n -> model.goTo(n.coerceIn(1, model.pageCount) - 1) }
        }
        Overlay.STAMPS -> StampSheet(model, close)
        Overlay.SPLIT -> SplitSheet(model, close)
        Overlay.SHRINK -> ShrinkSheet(model, close)
        Overlay.FLATTEN -> ConfirmDialog(stringResource(R.string.flatten), stringResource(R.string.flatten_text), stringResource(R.string.flatten), close, onConfirm = model.marks::flatten)
        Overlay.REDACT -> ConfirmDialog(
            stringResource(R.string.redact_apply), stringResource(R.string.redact_apply_text), stringResource(R.string.redact_apply), close, dangerous = true,
        ) {
            endModes()
            model.marks.applyRedactions()
        }
    }

    MadeDialog(app, model)
    model.writing.textEdit?.let { edit ->
        val draft = edit.formula
        if (draft != null) FormulaScreen(draft, { edit.formula = null }) { written ->
            if (edit.formula !== draft) return@FormulaScreen
            edit.formula = null
            edit.setFormula(written?.drawing, draft.place)
        }
    }
    model.marks.newText?.let {
        PromptDialog(stringResource(if (model.marks.tool == Tool.NOTE) R.string.tool_note else R.string.tool_text), "", { model.marks.newText = null }, singleLine = false, allowEmpty = false, onConfirm = model.marks::addText)
    }
    model.openField?.let { f ->
        if (f.kind == FieldKind.SIGNATURE) {
            LaunchedEffect(f) {
                model.openField = null
                if (!f.signed) {
                    model.signatureField = f
                    overlay = Overlay.SIGNATURE
                }
            }
        } else {
            FieldDialog(model, f)
        }
    }
    model.letters.areaCopy?.let { AreaDialog(app, it) { model.letters.areaCopy = null } }
    openLink?.let { uri ->
        ConfirmDialog(stringResource(R.string.open_link), Names.honest(uri), stringResource(R.string.open), { openLink = null }) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)) }.onFailure { model.say(R.string.msg_no_app) }
        }
    }
    LaunchedEffect(model.saving.outgoing) {
        val out = model.saving.outgoing ?: return@LaunchedEffect
        model.saving.outgoing = null
        if (out.print) printPdf(context, model.title, out.file, model.pageCount) else share(context, app.files.shareUri(out.file), fileType(out.file.name))
    }
    model.busy?.let { b ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(b.label)) },
            text = { if (b.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ b.progress }, Modifier.fillMaxWidth()) },
            confirmButton = { b.cancel?.let { TextButton(it) { Text(stringResource(R.string.cancel)) } } },
        )
    }
    if (settleFirst) UnsavedDialog({ settleFirst = false }, onDiscard = { editOffice { then -> model.discardChanges(); then() } }) { editOffice(::save) }
    if (leaving) UnsavedDialog({ leaving = false }, onDiscard = { app.close(model) }) { save { app.close(model) } }
    if (returning) UnsavedDialog({ returning = false }, onDiscard = model::showTable) { save() }
    if (opening) OpenSheet(app, { opening = false }, pickFile)
}

private class PdfSearching(private val model: ReaderModel) : Searching {
    override val state get() = model.finder.search
    override val count get() = model.finder.search.hits.size
    override val canReplace get() = model.canEdit
    override fun find(query: String, options: SearchOptions) = model.finder.find(query, options)
    override fun go(step: Int) = model.finder.nextHit(step)
    override fun replace(new: String) = model.finder.replaceHit(new)
    override fun replaceAll(new: String) = model.finder.replaceAllHits(new)
}

@Composable
fun UnsavedDialog(onDismiss: () -> Unit, onDiscard: () -> Unit, onCancel: () -> Unit = onDismiss, onSave: () -> Unit) = AlertDialog(
    onDismissRequest = onCancel,
    title = { Text(stringResource(R.string.unsaved_title)) },
    text = { Text(stringResource(R.string.unsaved_text)) },
    confirmButton = { TextButton({ onDismiss(); onSave() }) { Text(stringResource(R.string.save)) } },
    // Not in a row of their own: with large letters each may need a line for itself.
    dismissButton = {
        TextButton({ onDismiss(); onDiscard() }) { Text(stringResource(R.string.discard), color = MaterialTheme.colorScheme.error) }
        TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
    },
)

@Composable
private fun Drawer(open: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    val name = stringResource(R.string.close)
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).pointerInput(Unit) { detectTapGestures { onClose() } }.clickable(onClickLabel = name, onClick = onClose))
    }
    var pulled by remember { mutableFloatStateOf(0f) }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (open) pulled = 0f }
    val shift by animateFloatAsState(pulled, if (held) snap() else spring(stiffness = Spring.StiffnessMediumLow), label = "drawer")
    AnimatedVisibility(open, enter = slideInHorizontally(spring(0.9f, 380f)) { -it }, exit = slideOutHorizontally(tween(200)) { -it }) {
        Surface(
            Modifier.widthIn(max = 340.dp).fillMaxWidth(0.86f).fillMaxHeight().graphicsLayer { translationX = shift }.pointerInput(Unit) {
                // Pushed back to where it came from.
                detectHorizontalDragGestures(
                    onDragStart = { held = true },
                    onDragEnd = {
                        held = false
                        if (pulled < -72.dp.toPx()) onClose() else pulled = 0f
                    },
                    onDragCancel = {
                        held = false
                        pulled = 0f
                    },
                ) { _, d -> pulled = (pulled + d).coerceAtMost(0f) }
            }, RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp), MaterialTheme.colorScheme.surfaceContainerLow, shadowElevation = 8.dp) { content() }
    }
}

/** One bar takes the place of another. */
@Composable
internal fun <T> Swap(state: T, content: @Composable (T) -> Unit) = AnimatedContent(
    state, transitionSpec = { fadeIn(tween(180, 40)) + scaleIn(tween(180, 40), 0.96f) togetherWith fadeOut(tween(90)) }, label = "bar",
) { content(it) }

/** Quick at first, soft at the end. */
private val BAR_MOVE = tween<IntOffset>(260, easing = FastOutSlowInEasing)

// ---- Bars -------------------------------------------------------------------------------------

private enum class FileAction { SAVE_AS, SHARE, PRINT, WORD, TEXT, IMAGE, PASSWORD, INFO, AI }

@Composable
private fun TopBar(model: ReaderModel, onBack: () -> Unit, onOpen: (() -> Unit)?, onSearch: () -> Unit, onSave: () -> Unit, onPresent: () -> Unit, onMenu: (FileAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.heightIn(min = PANEL_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = onBack)
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text((if (model.isDirty) "• " else "") + model.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.page_of, model.currentPage + 1, model.pageCount), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (model.canUndo || model.canRedo) {
            IconAction(Icons.AutoMirrored.Rounded.Undo, R.string.undo, model.canUndo, onClick = model::undo)
            // On a narrow screen only what can be used now, or nothing is left for the name.
            if (model.canRedo || LocalConfiguration.current.screenWidthDp >= 480) IconAction(Icons.AutoMirrored.Rounded.Redo, R.string.redo, model.canRedo, onClick = model::redo)
        }
        if (model.isDirty) IconAction(Icons.Rounded.Save, R.string.save, tint = MaterialTheme.colorScheme.primary, onClick = onSave)
        if (model.isTable) IconAction(Icons.Rounded.TableChart, R.string.table_view, onClick = onBack)
        // With changes there are more buttons, and beside all of them a phone has no room for the name.
        val changed = model.isDirty || model.canUndo || model.canRedo
        val width = LocalConfiguration.current.screenWidthDp
        val inMenu = onOpen != null && (changed || model.isSlides) && width < 480
        val searchInMenu = changed && width < 360
        if (!searchInMenu) IconAction(Icons.Rounded.Search, R.string.search, onClick = onSearch)
        if (model.isSlides && !changed) IconAction(Icons.Rounded.Slideshow, R.string.presentation, onClick = onPresent)
        if (onOpen != null && !inMenu) IconAction(Icons.Rounded.Add, R.string.open_another, onClick = onOpen)
        Box {
            IconAction(Icons.Rounded.MoreVert, R.string.more) { menu = true }
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
                val marked = model.bookmarks.list.any { it.page == model.currentPage }
                @Composable
                fun item(label: Int, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) =
                    DropdownMenuItem({ Text(stringResource(label)) }, { menu = false; onClick() }, leadingIcon = { Icon(icon, null) }, enabled = enabled)
                if (searchInMenu) item(R.string.search, Icons.Rounded.Search) { onSearch() }
                if (inMenu) item(R.string.open_another, Icons.Rounded.Add) { onOpen() }
                item(if (marked) R.string.bookmark_remove else R.string.bookmark_add, if (marked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder) { model.bookmarks.toggle(model.currentPage) }
                HorizontalDivider()
                if (model.isPdf) item(if (model.word != null) R.string.word_save_pdf else R.string.save_as, Icons.Rounded.SaveAs) { onMenu(FileAction.SAVE_AS) }
                item(R.string.share, Icons.Rounded.Share) { onMenu(FileAction.SHARE) }
                if (model.isPdf) item(R.string.print, Icons.Rounded.Print) { onMenu(FileAction.PRINT) }
                if (model.word == null || model.isSlides || model.isText) item(R.string.export_word, Icons.Rounded.Description, model.canCopy) { onMenu(FileAction.WORD) }
                item(R.string.export_text, Icons.AutoMirrored.Rounded.Notes, model.canCopy) { onMenu(FileAction.TEXT) }
                item(R.string.export_image, Icons.Rounded.Image, model.canCopy) { onMenu(FileAction.IMAGE) }
                HorizontalDivider()
                if (model.isPdf && model.word == null) item(R.string.password, Icons.Rounded.Lock) { onMenu(FileAction.PASSWORD) }
                item(R.string.properties, Icons.Rounded.Info) { onMenu(FileAction.INFO) }
                if (model.settings.darkSide) item(R.string.ai_check, Icons.Rounded.AutoAwesome) { onMenu(FileAction.AI) }
            }
        }
    }
}

@Composable
private fun BottomBar(model: ReaderModel, onPanel: () -> Unit, onView: () -> Unit, onAnnotate: () -> Unit, onEditText: () -> Unit, onTools: () -> Unit) {
    // Large letters need more height.
    Row(Modifier.heightIn(min = PANEL_HEIGHT).height(IntrinsicSize.Min).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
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
        Label(label, tint, MaterialTheme.typography.labelSmall, Modifier.padding(start = 2.dp, end = 2.dp, top = 2.dp))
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
private fun BoxScope.PageMarker(model: ReaderModel, visible: Boolean, place: MarkerPlace, tabs: Dp, onClick: () -> Unit) {
    val vp = model.viewport
    if (model.pageCount < 2 || !vp.isReady) return
    val density = LocalDensity.current
    val name = stringResource(R.string.go_to)
    val page = stringResource(R.string.page_of, model.currentPage + 1, model.pageCount)
    val track = with(density) { vp.height - (BAR_HEIGHT * 2 + tabs + 130.dp).toPx() }
    if (track <= 0) return
    AnimatedVisibility(visible, Modifier.align(Alignment.TopEnd), fadeIn(), fadeOut()) {
        DisposableEffect(place) { onDispose { place.bounds = null } }
        // Without a touch handler of its own: see MarkerPlace.
        Box(
            Modifier.statusBarsPadding().padding(top = BAR_HEIGHT + tabs + 12.dp).offset { IntOffset(0, (track * vp.progress).toInt()) }
                .onGloballyPositioned {
                    place.bounds = it.boundsInRoot()
                    place.track = track
                }
                .semantics(mergeDescendants = true) {
                    contentDescription = page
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
internal fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
fun SystemBars(visible: Boolean, dark: Boolean? = null) {
    val view = LocalView.current
    if (dark != null) {
        val bars = (view.context as? android.app.Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        val before = remember(bars) { arrayOfNulls<Boolean>(1) }
        // Not an effect that runs once: after a rotation the theme sets the bars after that.
        SideEffect {
            if (before[0] == null) before[0] = bars?.isAppearanceLightStatusBars
            bars?.isAppearanceLightStatusBars = !dark
            bars?.isAppearanceLightNavigationBars = !dark
        }
        DisposableEffect(bars) {
            onDispose {
                before[0]?.let {
                    bars?.isAppearanceLightStatusBars = it
                    bars?.isAppearanceLightNavigationBars = it
                }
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
    "doc" -> OLD_WORD_TYPE
    in OLD_SLIDES -> OLD_SLIDES_TYPE
    in OldBook.TYPES -> OldBook.TYPE
    else -> name.substringAfterLast('.').lowercase().let { SLIDES_TYPES[it] ?: TextPages.TYPES[it] ?: XlsxBook.TYPES[it] } ?: "*/*"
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

private fun readAloud(speech: Speech, model: ReaderModel) = speech.read(model.currentPage..<model.pageCount, model.settings.speechRate, model.aloud)
