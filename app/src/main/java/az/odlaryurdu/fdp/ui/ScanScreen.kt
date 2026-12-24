package az.odlaryurdu.fdp.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The pages scanned so far: how each will look, and what one can do with it. */
@Composable
fun ScanScreen(app: AppModel, onClose: () -> Unit) {
    val scan = app.scan
    val pages = scan.pages
    var camera by rememberSaveable { mutableStateOf(pages.isEmpty() && scan.pending == 0) }
    var cropping by rememberSaveable { mutableStateOf(false) }
    var arranging by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { pages.size }
    val gallery = rememberPicturePickers { uris ->
        camera = false
        scan.retaking = null
        scan.add(uris.map { uri -> { app.files.readBytes(uri) } })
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
    val busy = app.making != null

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
                val name = datedName(stringResource(R.string.scan))
                if (page != null) Button({ app.createFromScan(name) }, enabled = scan.pending == 0 && !busy) { Text(stringResource(R.string.create_pdf)) }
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
                            preview?.let { Image(it.asImageBitmap(), stringResource(R.string.page_n, i + 1), Modifier.fillMaxSize().padding(16.dp), contentScale = ContentScale.Fit) }
                            if (!ready) Row(Modifier.align(Alignment.BottomCenter).padding(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.inverseSurface).padding(16.dp, 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), MaterialTheme.colorScheme.inversePrimary, 2.dp)
                                Text(stringResource(R.string.improving), color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
        val controls = @Composable { modifier: Modifier ->
            Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                    if (page != null && !arranging) {
                        if (page.blurred) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                            Icon(Icons.Rounded.BlurOn, null, tint = MaterialTheme.colorScheme.error)
                            Text(stringResource(R.string.scan_blurred), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton({
                                scan.retaking = page
                                camera = true
                            }) { Text(stringResource(R.string.retake)) }
                        }
                        val looks = rememberScrollState()
                        val differ = pages.any { it.filter != page.filter }
                        // On a narrow screen the last button would not be seen.
                        LaunchedEffect(differ, cropping) { if (differ && !cropping) snapshotFlow { looks.maxValue }.collect { if (it != Int.MAX_VALUE) looks.animateScrollTo(it) } }
                        Row(Modifier.fillMaxWidth().horizontalScroll(looks).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            if (cropping) {
                                Button({ cropping = false }) { Text(stringResource(R.string.done)) }
                                FilledTonalButton({ scan.replace(current, page.copy(corners = null)) }, enabled = page.corners != null) { Text(stringResource(R.string.whole_photo)) }
                            } else {
                                FILTERS.forEach { (f, name) ->
                                    FilterChip(page.filter == f, {
                                        app.settings.scanFilter = f
                                        scan.replace(current, page.copy(filter = f))
                                    }, { Text(stringResource(name)) })
                                }
                                if (differ) AssistChip({ scan.filterAll(page.filter) }, { Text(stringResource(R.string.filter_all)) }, leadingIcon = { Icon(Icons.Rounded.DoneAll, null, Modifier.size(18.dp)) })
                            }
                        }
                        if (!cropping) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            AssistChip({ cropping = true }, { Text(stringResource(R.string.crop)) }, leadingIcon = { Icon(Icons.Rounded.CropFree, null, Modifier.size(18.dp)) })
                            FilterChip(page.flatten, { scan.replace(current, page.copy(flatten = !page.flatten)) }, { Text(stringResource(R.string.flatten_page)) })
                            IconAction(Icons.AutoMirrored.Rounded.RotateRight, R.string.rotate_right) { scan.replace(current, page.copy(turns = (page.turns + 1) % 4)) }
                            IconAction(Icons.Rounded.Delete, R.string.delete, enabled = !busy) { scan.remove(current) }
                        }
                        if (!cropping && pages.size > 1) {
                            val thumbs = rememberLazyListState()
                            LaunchedEffect(current) { thumbs.animateScrollToItem((current - 2).coerceAtLeast(0)) }
                            LazyRow(state = thumbs, contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(pages, key = { _, p -> p.file.name }) { i, p ->
                                    val on = i == current
                                    Small(
                                        scan, p, i, 240,
                                        Modifier.width(48.dp).height(64.dp).border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                                            .clickable { scope.launch { pager.scrollToPage(i) } },
                                    )
                                }
                            }
                        }
                    }
                    if (!cropping) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
                        Button({ scan.retaking = null; camera = true }, Modifier.weight(1f), enabled = !busy) {
                            Icon(Icons.Rounded.PhotoCamera, null, Modifier.padding(end = 8.dp))
                            Text(stringResource(R.string.camera))
                        }
                        FilledTonalButton(gallery, Modifier.weight(1f), enabled = !busy) {
                            Icon(Icons.Rounded.PhotoLibrary, null, Modifier.padding(end = 8.dp))
                            Text(stringResource(R.string.gallery))
                        }
                    }
                    if (scan.pending > 0) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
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
    if (leaving) ConfirmDialog(stringResource(R.string.scan_discard), null, stringResource(R.string.discard), { leaving = false }, dangerous = true) {
        app.endScan()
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
    Filter.DOCUMENT to R.string.filter_document, Filter.BLACK_WHITE to R.string.filter_bw,
    Filter.GRAY to R.string.filter_gray, Filter.ORIGINAL to R.string.filter_original,
)

/** The whole photo with four corners to drag onto the corners of the paper. */
@Composable
private fun CornerEditor(page: ScannedPage, onChange: (List<PPoint>) -> Unit) {
    val picture by produceState<Bitmap?>(null, page.file) { value = withContext(Dispatchers.Default) { runCatching { Images.decode(page.file.readBytes(), 1400) }.getOrNull() } }
    val b = picture ?: return CircularProgressIndicator()
    val image = remember(b) { b.asImageBitmap() }
    val corners = remember(page.file, page.corners == null) { mutableStateListOf<PPoint>().apply { addAll(page.corners ?: Images.WHOLE) } }
    val accent = MaterialTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxSize().padding(28.dp).pointerInput(b, corners) {
            val k = minOf(size.width / b.width.toFloat(), size.height / b.height.toFloat())
            val w = b.width * k
            val h = b.height * k
            val x0 = (size.width - w) / 2
            val y0 = (size.height - h) / 2
            var held = -1
            detectDragGestures(
                onDragStart = { p -> held = corners.indices.minBy { (Offset(x0 + corners[it].x * w, y0 + corners[it].y * h) - p).getDistance() } },
                onDragEnd = { onChange(corners.toList()) },
            ) { change, d ->
                change.consume()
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
    }
}
