package az.odlaryurdu.fdp.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** A photographed page before it goes into the document. The picture itself waits in a file. */
data class ScannedPage(val file: File, val corners: List<PPoint>, val filter: Images.Filter = Images.Filter.DOCUMENT, val turns: Int = 0) {
    fun render(maxSide: Int): Bitmap {
        val source = Images.decode(file.readBytes(), maxSide)
        val flat = Images.enhance(Images.straighten(source, corners), filter)
        if (turns % 4 == 0) return flat
        return Bitmap.createBitmap(flat, 0, 0, flat.width, flat.height, android.graphics.Matrix().apply { postRotate(90f * turns) }, true)
    }
}

@Composable
fun ScanScreen(app: AppModel, onClose: () -> Unit) {
    val pages = app.scan
    var current by rememberSaveable { mutableIntStateOf(0) }
    var cropping by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun add(sources: List<Uri>) = scope.launch {
        working = true
        for (uri in sources) {
            val page = withContext(Dispatchers.IO) {
                runCatching {
                    val file = app.files.newWorkFile("scan.jpg")
                    val picture = Images.decode(app.files.readBytes(uri))
                    file.writeBytes(Images.encode(picture))
                    ScannedPage(file, Images.findPaper(picture))
                }.getOrNull()
            }
            if (page == null) app.messages.trySend(Message(R.string.msg_bad_image)) else {
                pages += page
                current = pages.lastIndex
            }
        }
        working = false
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val shot = app.pendingPhoto
        app.pendingPhoto = null
        if (taken && shot != null) add(listOf(shot))
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { if (it.isNotEmpty()) add(it) }
    fun shoot() {
        val uri = app.files.shareUri(app.files.shareFile("photo.jpg"))
        app.pendingPhoto = uri
        runCatching { camera.launch(uri) }.onFailure { app.messages.trySend(Message(R.string.msg_no_app)) }
    }

    BackHandler { if (cropping) cropping = false else if (pages.isNotEmpty()) leaving = true else onClose() }
    val page = pages.getOrNull(current)

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.statusBarsPadding().height(BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back) { if (pages.isNotEmpty()) leaving = true else onClose() }
                Text(stringResource(R.string.scan), Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge)
                if (pages.isNotEmpty()) {
                    val name = stringResource(R.string.scan) + " " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")) + ".pdf"
                    Button({
                        working = true
                        scope.launch {
                            val list = pages.toList()
                            val pictures = withContext(Dispatchers.Default) { runCatching { list.map { Images.encode(it.render(2600)) } }.getOrNull() }
                            working = false
                            if (pictures == null) return@launch app.messages.trySend(Message(R.string.msg_bad_image)).let { }
                            app.clearScan()
                            app.createFromPictures(name, pictures)
                        }
                    }, enabled = !working) { Text(stringResource(R.string.create_pdf)) }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            when {
                page == null -> Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.DocumentScanner, null, Modifier.size(72.dp), MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.scan_text), Modifier.padding(top = 16.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                }
                cropping -> CornerEditor(page) { pages[current] = page.copy(corners = it) }
                else -> {
                    val preview by produceState<Bitmap?>(null, page) { value = withContext(Dispatchers.Default) { runCatching { page.render(1400) }.getOrNull() } }
                    preview?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().padding(16.dp), contentScale = ContentScale.Fit) }
                }
            }
            if (working) CircularProgressIndicator()
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.navigationBarsPadding().fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                if (page != null) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        FilterChip(cropping, { cropping = !cropping }, { Text(stringResource(R.string.crop)) }, leadingIcon = { Icon(Icons.Rounded.CropFree, null, Modifier.size(18.dp)) })
                        FILTERS.forEach { (f, name) -> FilterChip(page.filter == f, { pages[current] = page.copy(filter = f) }, { Text(stringResource(name)) }) }
                        IconAction(Icons.AutoMirrored.Rounded.RotateRight, R.string.rotate_right) { pages[current] = page.copy(turns = (page.turns + 1) % 4) }
                        IconAction(Icons.Rounded.Delete, R.string.delete) {
                            page.file.delete()
                            pages.removeAt(current)
                            current = current.coerceAtMost(pages.lastIndex).coerceAtLeast(0)
                            cropping = false
                        }
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                        pages.forEachIndexed { i, p ->
                            val small by produceState<Bitmap?>(null, p) { value = withContext(Dispatchers.Default) { runCatching { p.render(240) }.getOrNull() } }
                            val shape = RoundedCornerShape(6.dp)
                            Box(
                                Modifier.width(54.dp).height(72.dp).clip(shape).background(Color.White)
                                    .border(if (i == current) 3.dp else 1.dp, if (i == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
                                    .clickable { current = i; cropping = false },
                            ) { small?.let { Image(it.asImageBitmap(), stringResource(R.string.page_n, i + 1), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
                    Button(::shoot, Modifier.weight(1f), enabled = !working) {
                        Icon(Icons.Rounded.PhotoCamera, null, Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.camera))
                    }
                    FilledTonalButton({ gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.weight(1f), enabled = !working) {
                        Icon(Icons.Rounded.PhotoLibrary, null, Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.gallery))
                    }
                }
            }
        }
    }
    if (leaving) ConfirmDialog(stringResource(R.string.scan_discard), null, stringResource(R.string.discard), { leaving = false }, dangerous = true) {
        app.clearScan()
        onClose()
    }
}

private val FILTERS = listOf(
    Images.Filter.DOCUMENT to R.string.filter_document, Images.Filter.BLACK_WHITE to R.string.filter_bw,
    Images.Filter.GRAY to R.string.filter_gray, Images.Filter.ORIGINAL to R.string.filter_original,
)

/** The whole photo with four corners to drag onto the corners of the paper. */
@Composable
private fun CornerEditor(page: ScannedPage, onChange: (List<PPoint>) -> Unit) {
    val picture by produceState<Bitmap?>(null, page.file) { value = withContext(Dispatchers.Default) { runCatching { Images.decode(page.file.readBytes(), 1400) }.getOrNull() } }
    val b = picture ?: return CircularProgressIndicator()
    val image = remember(b) { b.asImageBitmap() }
    val corners = remember(page.file) { mutableStateListOf<PPoint>().apply { addAll(page.corners) } }
    val accent = MaterialTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxSize().padding(28.dp).pointerInput(b) {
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
                corners[held] = PPoint((c.x + d.x / w).coerceIn(0f, 1f), (c.y + d.y / h).coerceIn(0f, 1f))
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
