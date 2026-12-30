package az.odlaryurdu.fdp.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AddAPhoto
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FilterBAndW
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.ScanMath
import az.odlaryurdu.fdp.reader.ScanSession
import az.odlaryurdu.fdp.reader.ScannedPage
import az.odlaryurdu.fdp.scan.Filter
import az.odlaryurdu.fdp.scan.Flaw
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The pages scanned so far: how each will look, and what one can do with it. */
@Composable
fun ScanScreen(app: AppModel, onClose: () -> Unit) {
    val scan = app.maker.scan
    val pages = scan.pages
    var camera by rememberSaveable { mutableStateOf(pages.isEmpty() && scan.pending == 0) }
    var cropping by rememberSaveable { mutableStateOf(false) }
    var arranging by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ScannedPage?>(null) }
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { pages.size }
    val gallery = rememberPicturePickers { uris ->
        camera = false
        scan.retaking = null
        scan.bring(uris.map { uri -> { to -> app.files.copy(uri, to) } })
    }.first
    fun closeCamera() {
        camera = false
        scan.retaking = null
        if (pages.isEmpty() && scan.pending == 0) onClose()
    }
    // A new page is the one to look at, unless one is busy with another.
    var known by rememberSaveable { mutableIntStateOf(pages.size) }
    LaunchedEffect(pages.size) {
        if (pages.size > known && !cropping && !arranging) pager.scrollToPage(pages.lastIndex)
        known = pages.size
    }
    if (camera) return ScanCamera(app, gallery, ::closeCamera)

    val current = pager.currentPage.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
    val page = pages.getOrNull(current)
    LaunchedEffect(page) { scan.watched = page }
    fun leave() { if (pages.isNotEmpty() || scan.pending > 0) leaving = true else onClose() }
    fun back() { if (cropping) cropping = false else if (arranging) arranging = false else leave() }
    BackHandler(onBack = ::back)
    val busy = app.maker.making != null

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.statusBarsPadding().height(BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = ::back)
                Text(
                    if (page == null) stringResource(R.string.scan) else stringResource(R.string.n_of_m, current + 1, pages.size),
                    Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (pages.size > 1) IconAction(Icons.Rounded.GridView, R.string.arrange, tint = if (arranging) MaterialTheme.colorScheme.primary else null) {
                    arranging = !arranging
                    cropping = false
                }
            }
        }
        val sheets = @Composable { modifier: Modifier ->
            if (page != null && arranging) ReorderGrid(pages, pages.toList(), rememberLazyGridState(), "scan-grid", modifier, scan::move, { it.file.name }) { i, p, place ->
                Column(place.clip(RoundedCornerShape(8.dp)).clickable { scope.launch { arranging = false; pager.scrollToPage(i) } }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Small(scan, p, i, 320, Modifier.fillMaxWidth().aspectRatio(0.75f))
                    Text("${i + 1}", Modifier.padding(4.dp), style = MaterialTheme.typography.labelMedium)
                }
            } else Box(modifier, Alignment.Center) {
                when {
                    page == null && scan.pending > 0 -> CircularProgressIndicator()
                    page == null -> Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.DocumentScanner, null, Modifier.size(72.dp), MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.scan_text), Modifier.padding(top = 16.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                    }
                    cropping -> CornerEditor(page) { scan.replace(current, page.copy(corners = it)) }
                    else -> HorizontalPager(pager, Modifier.fillMaxSize().testTag("scan-pages"), key = { pages.getOrNull(it)?.file?.name ?: it }) { i ->
                        val p = pages.getOrNull(i) ?: return@HorizontalPager
                        val ready = scan.isReady(p)
                        val preview by produceState<Bitmap?>(null, p, ready) { value = withContext(Dispatchers.Default) { runCatching { scan.picture(p, 1400) }.getOrNull() } ?: value }
                        Box(Modifier.fillMaxSize(), Alignment.Center) {
                            preview?.let { Image(it.asImageBitmap(), stringResource(R.string.page_n, i + 1), Modifier.padding(16.dp).aspectRatio(it.width / it.height.toFloat()).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Fit) }
                            if (!ready) Row(Modifier.align(Alignment.BottomCenter).padding(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.inverseSurface).padding(16.dp, 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), MaterialTheme.colorScheme.inversePrimary, 2.dp)
                                Text(stringResource(R.string.improving), color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
        val name = datedName(stringResource(R.string.scan))
        val controls = @Composable { modifier: Modifier ->
            Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.navigationBarsPadding().padding(16.dp, 12.dp), Arrangement.spacedBy(12.dp)) {
                    // What makes the document stays in sight where there is no height for everything.
                    if (page != null && (cropping || !arranging)) Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                        if (cropping) {
                            Text(stringResource(R.string.crop_hint), Modifier.fillMaxWidth(), MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                FilledTonalButton({ scan.replace(current, page.copy(corners = null)) }, Modifier.weight(1f).height(ACTION), enabled = page.corners != null) { Text(stringResource(R.string.whole_photo)) }
                                Button({ cropping = false }, Modifier.weight(1f).height(ACTION)) { Text(stringResource(R.string.done)) }
                            }
                        } else {
                            fun retake() {
                                scan.retaking = page
                                // It may be the page that was photographed last, and that is wanted now.
                                synchronized(scan.steady) { scan.steady.forget() }
                                camera = true
                            }
                            page.flaw?.takeIf { it != Flaw.NO_PAGE }?.let { flaw ->
                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.errorContainer).padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                                    val on = MaterialTheme.colorScheme.onErrorContainer
                                    Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp), on)
                                    Text(stringResource(flaw.title), Modifier.weight(1f), on, style = MaterialTheme.typography.bodyMedium)
                                    TextButton(::retake, enabled = !busy) { Text(stringResource(R.string.retake), color = on) }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FILTERS.forEach { (f, label, icon) ->
                                    Look(icon, label, page.filter == f, Modifier.weight(1f)) {
                                        app.settings.scanFilter = f
                                        scan.replace(current, page.copy(filter = f))
                                    }
                                }
                            }
                            AnimatedVisibility(pages.any { it.filter != page.filter }) {
                                FilledTonalButton({ scan.filterAll(page.filter) }, Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp, 8.dp)) {
                                    Icon(Icons.Rounded.DoneAll, null, Modifier.padding(end = 8.dp).size(18.dp))
                                    Text(stringResource(R.string.filter_all))
                                }
                            }
                            Row {
                                Change(Icons.Rounded.CropFree, R.string.crop, Modifier.weight(1f)) { cropping = true }
                                Change(Icons.Rounded.AutoStories, R.string.flatten_page, Modifier.weight(1f), on = page.flatten) { scan.replace(current, page.copy(flatten = !page.flatten)) }
                                Change(Icons.AutoMirrored.Rounded.RotateRight, R.string.rotate, Modifier.weight(1f)) { scan.replace(current, page.copy(turns = (page.turns + 1) % 4)) }
                                Change(Icons.Rounded.Replay, R.string.retake, Modifier.weight(1f), enabled = !busy, onClick = ::retake)
                                Change(Icons.Rounded.Delete, R.string.delete, Modifier.weight(1f), enabled = !busy) { removing = pages[current] }
                            }
                            if (pages.size > 1) {
                                val thumbs = rememberLazyListState()
                                LaunchedEffect(current) { thumbs.animateScrollToItem((current - 2).coerceAtLeast(0)) }
                                LazyRow(state = thumbs, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    itemsIndexed(pages, key = { _, p -> p.file.name }) { i, p ->
                                        val on = i == current
                                        Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { scope.launch { pager.scrollToPage(i) } }, Alignment.BottomEnd) {
                                            Small(scan, p, i, 240, Modifier.width(45.dp).height(60.dp).border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)))
                                            if (p.flaw != null && p.flaw != Flaw.NO_PAGE) Box(Modifier.padding(5.dp).size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (page != null && !cropping) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val label = stringResource(R.string.camera)
                        FilledTonalIconButton({ scan.retaking = null; camera = true }, Modifier.size(ACTION), enabled = !busy) { Icon(Icons.Rounded.AddAPhoto, label) }
                        FilledTonalIconButton(gallery, Modifier.size(ACTION), enabled = !busy) { Icon(Icons.Rounded.AddPhotoAlternate, stringResource(R.string.gallery)) }
                        Button({ app.maker.createFromScan(name) }, Modifier.weight(1f).height(ACTION), enabled = scan.pending == 0 && !busy) {
                            Icon(Icons.Rounded.PictureAsPdf, null, Modifier.padding(end = 8.dp))
                            Text(stringResource(R.string.create_pdf), maxLines = 1)
                        }
                    } else if (page == null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button({ scan.retaking = null; camera = true }, Modifier.weight(1f).height(ACTION), enabled = !busy) {
                            Icon(Icons.Rounded.PhotoCamera, null, Modifier.padding(end = 8.dp))
                            Text(stringResource(R.string.camera))
                        }
                        FilledTonalButton(gallery, Modifier.weight(1f).height(ACTION), enabled = !busy) {
                            Icon(Icons.Rounded.PhotoLibrary, null, Modifier.padding(end = 8.dp))
                            Text(stringResource(R.string.gallery))
                        }
                    }
                    if (scan.pending > 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
        // A phone on its side has no height to spare, so the controls go beside the page.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth > maxHeight && maxHeight < 480.dp) Row(Modifier.fillMaxSize()) {
                sheets(Modifier.weight(1f).fillMaxHeight())
                controls(Modifier.width(320.dp).fillMaxHeight())
            } else Column(Modifier.fillMaxSize()) {
                sheets(Modifier.weight(1f).fillMaxWidth())
                controls(Modifier.fillMaxWidth())
            }
        }
    }
    // The photo is gone for good, and the paper may not be at hand any more.
    removing?.let { page ->
        ConfirmDialog(stringResource(R.string.scan_delete), null, stringResource(R.string.delete), { removing = null }, dangerous = true) {
            pages.indexOfFirst { it.file == page.file }.takeIf { it >= 0 }?.let(scan::remove)
        }
    }
    if (leaving) ConfirmDialog(stringResource(R.string.scan_discard), null, stringResource(R.string.discard), { leaving = false }, dangerous = true) {
        app.maker.endScan()
        onClose()
    }
    MakingDialog(app)
}

@Composable
private fun Small(scan: ScanSession, page: ScannedPage, at: Int, side: Int, modifier: Modifier) {
    val picture by produceState<Bitmap?>(null, page, scan.isReady(page)) { value = withContext(small) { runCatching { scan.picture(page, side) }.getOrNull() } ?: value }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Color.White)) {
        picture?.let { Image(it.asImageBitmap(), stringResource(R.string.page_n, at + 1), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}

private val small = Dispatchers.Default.limitedParallelism(1)

private val FILTERS = listOf(
    Triple(Filter.DOCUMENT, R.string.filter_document, Icons.Rounded.AutoAwesome), Triple(Filter.BLACK_WHITE, R.string.filter_bw, Icons.Rounded.TextFields),
    Triple(Filter.GRAY, R.string.filter_gray, Icons.Rounded.FilterBAndW), Triple(Filter.ORIGINAL, R.string.filter_original, Icons.Rounded.Image),
)

private val ACTION = 52.dp

/** One of the ways a page can look. All of them fit beside each other. */
@Composable
private fun Look(icon: ImageVector, label: Int, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val back by animateColorAsState(if (on) scheme.primary else scheme.surfaceContainerHighest, label = "look")
    val front = if (on) scheme.onPrimary else scheme.onSurfaceVariant
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(back).selectable(on, role = Role.RadioButton, onClick = onClick).padding(4.dp, 10.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(22.dp), front)
        Label(label, front, MaterialTheme.typography.labelMedium)
    }
}

/** Something that can be done with the page, or that is [on] or off. */
@Composable
private fun Change(icon: ImageVector, label: Int, modifier: Modifier, on: Boolean? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val front = (if (on == true) scheme.primary else scheme.onSurface).copy(alpha = if (enabled) 1f else 0.38f)
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).then(
            if (on == null) Modifier.clickable(enabled, role = Role.Button, onClick = onClick) else Modifier.toggleable(on, enabled, Role.Switch) { onClick() },
        ).padding(vertical = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
    ) {
        Box(Modifier.clip(CircleShape).background(if (on == true) scheme.primary.copy(alpha = 0.16f) else Color.Transparent).padding(14.dp, 3.dp)) { Icon(icon, null, Modifier.size(22.dp), front) }
        Label(label, front, MaterialTheme.typography.labelSmall, Modifier.padding(horizontal = 2.dp), maxLines = 2)
    }
}

/** The whole photo with four corners to drag onto the corners of the paper. */
@Composable
private fun CornerEditor(page: ScannedPage, onChange: (List<PPoint>) -> Unit) {
    val picture by produceState<Bitmap?>(null, page.file) { value = withContext(Dispatchers.Default) { runCatching { Images.decode(page.file.readBytes(), 1400) }.getOrNull() } }
    val b = picture ?: return CircularProgressIndicator()
    val image = remember(b) { b.asImageBitmap() }
    val corners = remember(page.file, page.corners == null) { mutableStateListOf<PPoint>().apply { addAll(page.corners ?: Images.WHOLE) } }
    val accent = MaterialTheme.colorScheme.primary
    var held by remember { mutableIntStateOf(-1) }
    Canvas(
        Modifier.fillMaxSize().padding(28.dp).pointerInput(b, corners) {
            val k = minOf(size.width / b.width.toFloat(), size.height / b.height.toFloat())
            val w = b.width * k
            val h = b.height * k
            val x0 = (size.width - w) / 2
            val y0 = (size.height - h) / 2
            detectDragGestures(
                onDragStart = { p -> held = corners.indices.minBy { (Offset(x0 + corners[it].x * w, y0 + corners[it].y * h) - p).getDistance() } },
                onDragEnd = { held = -1; onChange(corners.toList()) },
                onDragCancel = { held = -1 },
            ) { change, d ->
                change.consume()
                if (held < 0) return@detectDragGestures
                val c = corners[held]
                val moved = PPoint((c.x + d.x / w).coerceIn(0f, 1f), (c.y + d.y / h).coerceIn(0f, 1f))
                if (ScanMath.isUsable(corners.mapIndexed { i, p -> if (i == held) moved else p })) corners[held] = moved
            }
        },
    ) {
        val k = minOf(size.width / b.width, size.height / b.height)
        val w = b.width * k
        val h = b.height * k
        val x0 = (size.width - w) / 2
        val y0 = (size.height - h) / 2
        drawImage(image, dstOffset = IntOffset(x0.toInt(), y0.toInt()), dstSize = IntSize(w.toInt(), h.toInt()))
        val p = corners.map { Offset(x0 + it.x * w, y0 + it.y * h) }
        val path = Path().apply {
            moveTo(p[0].x, p[0].y)
            p.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(path, accent.copy(alpha = 0.18f))
        drawPath(path, accent, style = Stroke(2.dp.toPx()))
        p.forEach {
            drawCircle(Color.White, 13.dp.toPx(), it)
            drawCircle(accent, 10.dp.toPx(), it)
        }
        // The finger covers the corner, so it is shown larger on the other side.
        val at = corners.getOrNull(held) ?: return@Canvas
        val r = 56.dp.toPx()
        val seen = r / 2.5f / k
        val c = Offset(if (at.x < 0.5f) size.width - r else r, r)
        val round = Path().apply { addOval(Rect(c, r)) }
        clipPath(round) {
            drawRect(Color.Black)
            translate(c.x - at.x * b.width * r / seen, c.y - at.y * b.height * r / seen) {
                drawImage(image, dstSize = IntSize((b.width * r / seen).toInt(), (b.height * r / seen).toInt()))
            }
            val x = c - p[held]
            withTransform({ translate(x.x, x.y); scale(2.5f, 2.5f, p[held]) }) { drawPath(path, accent, style = Stroke(1.dp.toPx())) }
        }
        drawPath(round, Color.White, style = Stroke(3.dp.toPx()))
    }
}
