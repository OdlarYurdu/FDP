package az.odlaryurdu.fdp.ui

import android.Manifest
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.scan.Steady
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Takes photos of pages, one after the other. Each becomes a page while the next one is being photographed. */
@Composable
fun ScanCamera(app: AppModel, onGallery: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var may by remember { mutableStateOf(allowed()) }
    val exists = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var broken by remember { mutableStateOf(false) }
    // Android stops asking after two refusals. Only the settings of the system help then.
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        may = yes
        refused = !yes && activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
    }
    // Perhaps it has been allowed in the settings meanwhile.
    LifecycleResumeEffect(Unit) {
        may = allowed()
        onPauseOrDispose { }
    }
    BackHandler(onBack = onDone)
    // The camera is black behind the system bars. On its side, the bar at the edge is beside it and not over it.
    val view = LocalView.current
    val bars = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    val light = !MaterialTheme.colorScheme.isDark
    // Not an effect that runs once: after a rotation the theme sets the bars after that.
    SideEffect {
        bars?.isAppearanceLightStatusBars = false
        if (portrait) bars?.isAppearanceLightNavigationBars = false
    }
    DisposableEffect(Unit) {
        onDispose {
            bars?.isAppearanceLightStatusBars = light
            bars?.isAppearanceLightNavigationBars = light
        }
    }
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(Modifier.fillMaxSize().background(Color.Black).testTag("scan-camera")) {
            if (exists && may && !broken) Running(app, { broken = true }, onGallery, onDone)
            else Column(Modifier.align(Alignment.Center).padding(32.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(64.dp))
                Text(stringResource(if (exists && !broken) R.string.camera_why else R.string.camera_none), Modifier.padding(bottom = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                if (exists && !broken) Button({
                    if (refused) runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())) }
                    else ask.launch(Manifest.permission.CAMERA)
                }) { Text(stringResource(if (refused) R.string.open_settings else R.string.allow_camera)) }
                FilledTonalButton(onGallery) {
                    Icon(Icons.Rounded.PhotoLibrary, null, Modifier.padding(end = 8.dp))
                    Text(stringResource(R.string.gallery))
                }
            }
            if (!exists || !may || broken) Box(Modifier.statusBarsPadding().padding(4.dp)) { IconAction(Icons.Rounded.Close, R.string.close, onClick = onDone) }
        }
    }
}

/** What the camera sees at the moment. [corners] are fractions of its picture, which has the proportions [aspect]. */
private class Sight(val corners: List<PPoint>?, val aspect: Float, val state: Steady.State, val progress: Float)

@Composable
private fun Running(app: AppModel, onBroken: () -> Unit, onGallery: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val scan = app.scan
    val s = app.settings
    val main = remember { ContextCompat.getMainExecutor(context) }
    val view = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }
    val steady = remember { Steady() }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setResolutionSelector(photos()).setJpegQuality(95).build() }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var sight by remember { mutableStateOf<Sight?>(null) }
    var shooting by remember { mutableStateOf(false) }
    var light by remember { mutableStateOf(false) }
    val flash = remember { Animatable(0f) }

    fun shoot() {
        if (shooting || camera == null) return
        shooting = true
        val again = scan.retaking != null
        synchronized(steady) { steady.taken() }
        val photo = scan.newPhoto()
        capture.takePicture(ImageCapture.OutputFileOptions.Builder(photo).build(), main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                shooting = false
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                scope.launch {
                    flash.snapTo(0.7f)
                    flash.animateTo(0f, tween(250))
                }
                scan.taken(photo)
                if (again) onDone()
            }

            override fun onError(e: ImageCaptureException) {
                shooting = false
                synchronized(steady) { steady.forget() }
                photo.delete()
                // Leaving the screen ends what is on its way, and that is no failure.
                if (e.imageCaptureError != ImageCapture.ERROR_CAMERA_CLOSED) app.messages.trySend(Message(R.string.msg_failed, e.message.orEmpty()))
            }
        })
    }

    LaunchedEffect(owner) {
        val worker = Executors.newSingleThreadExecutor()
        var provider: ProcessCameraProvider? = null
        val preview = Preview.Builder().setResolutionSelector(FOUR_TO_THREE).build().also { it.surfaceProvider = view.surfaceProvider }
        val analysis = ImageAnalysis.Builder().setResolutionSelector(FOUR_TO_THREE).setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        try {
            val p = ProcessCameraProvider.awaitInstance(context).also { provider = it }
            val which = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).first(p::hasCamera)
            // The finder is the same as for the photos, only that it looks once instead of thoroughly.
            analysis.setAnalyzer(worker) { image ->
                val now = System.currentTimeMillis()
                runCatching {
                    val picture = image.use { it.upright() }
                    val corners = app.ocr.scanner.finder.quick(picture)?.corners
                    val seen = synchronized(steady) { steady.look(now, picture, corners).let { Sight(corners, picture.w.toFloat() / picture.h, it, steady.progress) } }
                    main.execute {
                        sight = seen
                        if (seen.state == Steady.State.SHOOT && s.scanAuto) shoot()
                    }
                }
            }
            p.unbindAll()
            camera = p.bindToLifecycle(owner, which, preview, capture, analysis)
            kotlinx.coroutines.awaitCancellation()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            onBroken()
        } finally {
            camera = null
            analysis.clearAnalyzer()
            provider?.unbind(preview, capture, analysis)
            worker.shutdown()
        }
    }
    LaunchedEffect(light, camera) { camera?.takeIf { it.cameraInfo.hasFlashUnit() }?.cameraControl?.enableTorch(light) }
    val window = LocalView.current
    DisposableEffect(Unit) {
        window.keepScreenOn = true
        onDispose { window.keepScreenOn = false }
    }

    val top = @Composable {
        Row(Modifier.statusBarsPadding().fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.Rounded.Close, R.string.close, onClick = onDone)
            Spacer(Modifier.weight(1f))
            FilterChip(
                s.scanAuto, { s.scanAuto = !s.scanAuto }, { Text(stringResource(R.string.camera_auto)) }, Modifier.padding(horizontal = 8.dp),
                colors = FilterChipDefaults.filterChipColors(labelColor = Color.White),
            )
            if (camera?.cameraInfo?.hasFlashUnit() == true) IconAction(if (light) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff, R.string.camera_light) { light = !light }
        }
    }
    val finder = @Composable { modifier: Modifier ->
        Box(modifier, Alignment.Center) {
            AndroidView({ view }, Modifier.fillMaxSize().pointerInput(camera) {
                detectTapGestures { p ->
                    val point = view.meteringPointFactory.createPoint(p.x, p.y)
                    runCatching { camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).setAutoCancelDuration(4, TimeUnit.SECONDS).build()) }
                }
            })
            Outline(sight, Modifier.fillMaxSize())
            if (camera == null) CircularProgressIndicator()
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flash.value)))
            if (camera != null) Text(
                stringResource(
                    when (sight?.state) {
                        Steady.State.HOLD, Steady.State.SHOOT -> if (s.scanAuto) R.string.camera_hold else R.string.camera_shoot
                        Steady.State.DONE -> R.string.camera_next
                        else -> R.string.camera_search
                    },
                ),
                Modifier.align(Alignment.BottomCenter).padding(16.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(16.dp, 8.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
    val last = @Composable {
        val count = scan.pages.size + scan.pending
        val page = scan.pages.lastOrNull()
        val small by produceState<Bitmap?>(null, page, page?.let(scan::isReady)) {
            value = page?.let { withContext(Dispatchers.Default) { runCatching { scan.picture(it, 240) }.getOrNull() } }
        }
        val label = if (count == 0) stringResource(R.string.gallery) else "${stringResource(R.string.done)}, $count"
        val shape = RoundedCornerShape(10.dp)
        Box(
            Modifier.size(56.dp).clip(shape).background(Color.White.copy(alpha = 0.14f)).border(1.dp, Color.White.copy(alpha = 0.5f), shape)
                .clickable(role = Role.Button, onClick = if (count == 0) onGallery else onDone).semantics { contentDescription = label },
            Alignment.Center,
        ) {
            if (count == 0) Icon(Icons.Rounded.PhotoLibrary, null) else {
                small?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Text("$count", Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primary).padding(8.dp, 2.dp).testTag("scan-count"), MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    val shutter = @Composable { Shutter(if (s.scanAuto && sight?.state == Steady.State.HOLD) sight?.progress ?: 0f else 0f, camera != null && !shooting, ::shoot) }
    val done = @Composable {
        // Not while a photo is on its way: it would be lost.
        val can = !shooting && scan.pages.size + scan.pending > 0
        TextButton(onDone, Modifier.testTag("scan-done"), enabled = can) { Text(stringResource(R.string.done), color = if (can) Color.White else Color.Gray) }
    }
    // The same for the way back.
    BackHandler(shooting) { }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) Row(Modifier.fillMaxSize()) {
            finder(Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.navigationBarsPadding().fillMaxHeight().padding(horizontal = 12.dp).weight(0.32f), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
                top()
                shutter()
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    last()
                    done()
                }
            }
        } else Column(Modifier.fillMaxSize()) {
            top()
            finder(Modifier.weight(1f).fillMaxWidth())
            Row(Modifier.navigationBarsPadding().fillMaxWidth().padding(20.dp, 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { last() }
                shutter()
                Box(Modifier.weight(1f), Alignment.CenterEnd) { done() }
            }
        }
    }
}

@Composable
private fun Shutter(progress: Float, enabled: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val name = stringResource(R.string.camera_shoot)
    Canvas(Modifier.size(76.dp).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = name }) {
        val ring = 4.dp.toPx()
        drawCircle(Color.White.copy(alpha = if (enabled) 1f else 0.4f), size.minDimension / 2 - ring * 2)
        drawCircle(Color.White.copy(alpha = 0.6f), size.minDimension / 2 - ring / 2, style = Stroke(ring / 2))
        if (progress > 0f) drawArc(accent, -90f, 360f * progress, false, Offset(ring / 2, ring / 2), androidx.compose.ui.geometry.Size(size.width - ring, size.height - ring), style = Stroke(ring))
    }
}

/** The found sheet on top of the picture. */
@Composable
private fun Outline(sight: Sight?, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val corners = sight?.corners ?: return@Canvas
        val w = minOf(size.width, size.height * sight.aspect)
        val h = w / sight.aspect
        val p = corners.map { Offset((size.width - w) / 2 + it.x * w, (size.height - h) / 2 + it.y * h) }
        val path = Path().apply {
            moveTo(p[0].x, p[0].y)
            p.drop(1).forEach { lineTo(it.x, it.y) }
            close()
        }
        drawPath(path, accent.copy(alpha = 0.22f))
        drawPath(path, accent, style = Stroke(3.dp.toPx()))
    }
}

private val FOUR_TO_THREE = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)).build()

/** As sharp as possible, and with the same proportions as the picture on the screen. */
private fun photos() = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO))
    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build()

/** The picture as one sees it, about 640 px high. */
private fun ImageProxy.upright(): Pixels {
    val plane = planes[0]
    val step = (maxOf(width, height) / 640).coerceAtLeast(1)
    val w = width / step
    val h = height / step
    val turns = imageInfo.rotationDegrees / 90
    val outW = if (turns % 2 == 0) w else h
    val outH = if (turns % 2 == 0) h else w
    val out = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * step * plane.rowStride + x * step * plane.pixelStride
        val c = (0xff shl 24) or ((plane.buffer[i].toInt() and 0xff) shl 16) or ((plane.buffer[i + 1].toInt() and 0xff) shl 8) or (plane.buffer[i + 2].toInt() and 0xff)
        val to = when (turns) {
            1 -> x * outW + (h - 1 - y)
            2 -> (h - 1 - y) * outW + (w - 1 - x)
            3 -> (w - 1 - x) * outW + y
            else -> y * outW + x
        }
        out[to] = c
    }
    return Pixels(outW, outH, out)
}
