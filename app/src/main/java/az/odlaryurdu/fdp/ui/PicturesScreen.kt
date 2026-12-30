package az.odlaryurdu.fdp.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.Screen
import az.odlaryurdu.fdp.engine.PictureLayout
import az.odlaryurdu.fdp.reader.BY_NAME
import az.odlaryurdu.fdp.reader.Images
import az.odlaryurdu.fdp.reader.PickedPicture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Lets the user choose pictures. Returns what to call for the gallery and what for files. */
@Composable
fun rememberPicturePickers(onPicked: (List<Uri>) -> Unit): Pair<() -> Unit, () -> Unit> {
    // Without a number of its own the gallery takes as many as the system allows.
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { if (it.isNotEmpty()) onPicked(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onPicked(it) }
    return { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } to { files.launch(arrayOf("image/*")) }
}

/** How many pictures the gallery gives at a time, or null when there is no limit. */
private fun galleryLimit(): Int? =
    if (Build.VERSION.SDK_INT >= 33 || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2) MediaStore.getPickImagesMaxLimit() else null

/** Where more pictures come from. */
@Composable
fun AddPicturesSheet(onDismiss: () -> Unit, pickers: Pair<() -> Unit, () -> Unit>) = Sheet(onDismiss, stringResource(R.string.add_pictures)) {
    val limit = remember { galleryLimit() }
    ChoiceCard(Icons.Rounded.PhotoLibrary, stringResource(R.string.from_gallery), if (limit != null) stringResource(R.string.from_gallery_hint, limit) else stringResource(R.string.from_gallery_free)) {
        onDismiss()
        pickers.first()
    }
    ChoiceCard(Icons.Rounded.Folder, stringResource(R.string.from_files), stringResource(R.string.from_files_hint)) {
        onDismiss()
        pickers.second()
    }
}

/** Pictures on their way into a document: their order, and how they will look on its pages. */
@Composable
fun PicturesScreen(app: AppModel) {
    val list = app.maker.pictures
    val items = list.items
    val s = app.settings
    var chosen by rememberSaveable { mutableStateOf(emptyList<Long>()) }
    val selected = items.filter { it.id in chosen }.mapTo(HashSet()) { it.id }
    var adding by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var expected by remember { mutableStateOf<Long?>(null) }
    val pickers = rememberPicturePickers(app.maker::addPictures)
    val grid = rememberLazyGridState()
    val content = items.map { it.id }

    LaunchedEffect(items.map { it.uri to it.size }, s.pictureQuality) {
        delay(250)
        expected = app.maker.expectedSize(items, s.pictureQuality)
    }
    fun close() {
        list.change(emptyList())
        app.screen = Screen.HOME
    }
    fun leave() { if (items.size > 1) leaving = true else close() }
    BackHandler { if (selected.isNotEmpty()) chosen = emptyList() else leave() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.statusBarsPadding().height(BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected.isEmpty()) IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = ::leave)
                else IconAction(Icons.Rounded.Close, R.string.cancel) { chosen = emptyList() }
                Text(
                    if (selected.isEmpty()) stringResource(R.string.images_to_pdf) else stringResource(R.string.selected_n, selected.size),
                    Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (items.isNotEmpty()) IconAction(Icons.Rounded.SelectAll, R.string.select_all) { chosen = if (selected.size == items.size) emptyList() else content }
                if (selected.isNotEmpty()) {
                    IconAction(Icons.AutoMirrored.Rounded.RotateRight, R.string.rotate_right) { list.turn(selected) }
                    IconAction(Icons.Rounded.Delete, R.string.remove) { list.remove(selected) }
                } else {
                    Box {
                        IconAction(Icons.AutoMirrored.Rounded.Sort, R.string.sort, items.size > 1) { sorting = true }
                        DropdownMenu(sorting, { sorting = false }, shape = RoundedCornerShape(16.dp)) {
                            DropdownMenuItem({ Text(stringResource(R.string.sort_name)) }, { sorting = false; list.change(items.sortedWith(compareBy(BY_NAME) { it.name })) })
                            DropdownMenuItem({ Text(stringResource(R.string.sort_time)) }, { sorting = false; list.change(items.sortedBy { it.time }) })
                            DropdownMenuItem({ Text(stringResource(R.string.sort_reverse)) }, { sorting = false; list.change(items.reversed()) })
                        }
                    }
                    IconAction(Icons.Rounded.AddPhotoAlternate, R.string.add_pictures) { adding = true }
                }
            }
        }
        val pictures = @Composable { modifier: Modifier ->
            if (items.isEmpty()) Column(modifier.padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(72.dp), MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.pictures_empty), Modifier.padding(vertical = 16.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                Button({ adding = true }) { Text(stringResource(R.string.add_pictures)) }
            } else ReorderGrid(items, items, grid, "pictures", modifier, list::move, PickedPicture::id) { i, p, place ->
                PictureCell(i, p, p.id in selected, place) { chosen = if (p.id in chosen) chosen - p.id else chosen + p.id }
            }
        }
        val choices = @Composable { modifier: Modifier ->
            if (items.isNotEmpty()) Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp, 10.dp), Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.pictures_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Setting(R.string.quality) {
                        Segments(listOf(Images.Quality.SMALL to R.string.quality_small, Images.Quality.MEDIUM to R.string.quality_medium, Images.Quality.ORIGINAL to R.string.quality_original), s.pictureQuality) { s.pictureQuality = it }
                    }
                    Setting(R.string.page_size) {
                        Segments(listOf(PictureLayout.PICTURE to R.string.page_picture, PictureLayout.A4 to R.string.page_a4, PictureLayout.A4_BORDER to R.string.page_a4_border), s.pictureLayout) { s.pictureLayout = it }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val size = expected
                        Text(
                            if (size == null) stringResource(R.string.pictures_n, items.size) else stringResource(R.string.pictures_size, items.size, sizeText(size)),
                            Modifier.weight(1f).padding(end = 12.dp).testTag("expected"), style = MaterialTheme.typography.bodyMedium,
                        )
                        val name = datedName(stringResource(R.string.from_images))
                        Button({ app.maker.createFromPictures(name, expected) }, enabled = app.maker.making == null) {
                            Icon(Icons.Rounded.PictureAsPdf, null, Modifier.padding(end = 8.dp).size(20.dp))
                            Text(stringResource(R.string.create_pdf))
                        }
                    }
                }
            }
        }
        // A phone on its side has no height to spare, so the settings go beside the pictures.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth > maxHeight && maxHeight < 480.dp) Row(Modifier.fillMaxSize()) {
                pictures(Modifier.weight(1f).fillMaxHeight())
                if (items.isNotEmpty()) choices(Modifier.width(360.dp).fillMaxHeight())
            } else Column(Modifier.fillMaxSize()) {
                pictures(Modifier.weight(1f).fillMaxWidth())
                choices(Modifier.fillMaxWidth())
            }
        }
    }
    if (adding) AddPicturesSheet({ adding = false }, pickers)
    if (leaving) ConfirmDialog(stringResource(R.string.pictures_discard), null, stringResource(R.string.discard), { leaving = false }, dangerous = true, onConfirm = ::close)
    MakingDialog(app)
}

@Composable
private fun Setting(label: Int, content: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    @Composable
    fun name(modifier: Modifier) = Text(stringResource(label), modifier, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    // Beside its name there would not be enough space for the choices.
    if (maxWidth < 360.dp || LocalDensity.current.fontScale > 1.15f) Column {
        name(Modifier.padding(bottom = 4.dp))
        content()
    } else Row(verticalAlignment = Alignment.CenterVertically) {
        name(Modifier.weight(0.3f))
        Box(Modifier.weight(0.7f)) { content() }
    }
}

/** A name for a document that is made of pictures, so that many of them can be told apart. */
fun datedName(what: String): String = what + " " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")) + ".pdf"

@Composable
private fun PictureCell(at: Int, p: PickedPicture, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    val context = LocalContext.current
    val picture by produceState(small[p.uri], p.uri) {
        if (value == null) value = withContext(thumbs) { runCatching { thumbnail(ImageDecoder.createSource(context.contentResolver, p.uri)) } }.also { small.put(p.uri, it) }
    }
    val broken = picture?.isFailure == true
    val label = stringResource(R.string.picture_n, at + 1) + if (broken) ", " + stringResource(R.string.picture_broken) else ""
    Column(modifier.clip(shape).clickable(onClick = onClick).semantics(mergeDescendants = true) { contentDescription = label; selected = on }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.8f).clip(shape).background(scheme.surfaceContainerHigh).border(if (on) 3.dp else 1.dp, if (on) scheme.primary else scheme.outlineVariant, shape), Alignment.Center) {
            picture?.getOrNull()?.let { Image(it, null, Modifier.fillMaxSize().padding(4.dp).graphicsLayer {
                rotationZ = 90f * p.turns
                // Lying on its side it is as wide as it was high.
                if (p.turns % 2 != 0) { scaleX = 0.8f; scaleY = 0.8f }
            }, contentScale = ContentScale.Fit) }
            if (broken) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.BrokenImage, null, tint = scheme.error)
                Text(stringResource(R.string.picture_broken), color = scheme.error, style = MaterialTheme.typography.labelSmall)
            }
            if (on) Icon(Icons.Rounded.CheckCircle, null, Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp), scheme.primary)
        }
        Text("${at + 1}", Modifier.padding(4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

/** Small pictures that have been shown. A few at a time are read, so that scrolling through hundreds stays smooth. */
private val small = LruCache<Uri, Result<ImageBitmap>>(150)

internal fun forgetPictures() = small.evictAll()

private val thumbs = Dispatchers.IO.limitedParallelism(3)

private fun thumbnail(source: ImageDecoder.Source): ImageBitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    decoder.setOnPartialImageListener { true }
    val k = 320f / maxOf(info.size.width, info.size.height)
    if (k < 1f) decoder.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
}.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }.asImageBitmap()

/** Shows how far a new document is. The screen stays on: the system stops apps that are not seen. */
@Composable
fun MakingDialog(app: AppModel) {
    val m = app.maker.making ?: return
    val view = LocalView.current
    DisposableEffect(m) {
        val before = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = before }
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.making_pdf)) },
        text = {
            Column {
                LinearProgressIndicator({ m.done.toFloat() / m.total }, Modifier.fillMaxWidth())
                Text(stringResource(R.string.n_of_m, m.done, m.total), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(m.cancel) { Text(stringResource(R.string.cancel)) } },
    )
}
