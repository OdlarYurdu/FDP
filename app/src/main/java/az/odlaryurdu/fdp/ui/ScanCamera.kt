package az.odlaryurdu.fdp.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaActionSound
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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.reader.Message
import az.odlaryurdu.fdp.reader.Pixels
import az.odlaryurdu.fdp.reader.ScannedPage
import az.odlaryurdu.fdp.scan.Flaw
import az.odlaryurdu.fdp.scan.Steady
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
private class Sight(val corners: List<PPoint>?, val aspect: Float, val state: Steady.State, val progress: Float, val isDark: Boolean) {
    val isFar = corners != null && Flaw.area(corners) < Flaw.SMALLEST
}

/** The photo just taken on its way to the pages. */
private class Flight(val picture: ImageBitmap)

@Composable
private fun Running(app: AppModel, onBroken: () -> Unit, onGallery: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val scan = app.maker.scan
    val s = app.settings
    val main = remember { ContextCompat.getMainExecutor(context) }
    val view = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }
    val steady = scan.steady
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setResolutionSelector(photos()).setJpegQuality(95).build() }
    val click = remember { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }
    DisposableEffect(Unit) { onDispose(click::release) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var sight by remember { mutableStateOf<Sight?>(null) }
    var shooting by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var light by remember { mutableStateOf(false) }
    var flight by remember { mutableStateOf<Flight?>(null) }
    // The page taken last, until it is ready to be shown as it will be.
    var fresh by remember { mutableStateOf<ImageBitmap?>(null) }
    // Asked for by the tip: the camera stays open for the next page.
    var again by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<Int?>(null) }
    var finderAt by remember { mutableStateOf(Rect.Zero) }
    var lastAt by remember { mutableStateOf(Rect.Zero) }
    val flash = remember { Animatable(0f) }

    // What went wrong with the last photo. Nothing is told about those of an earlier visit.
    var tip by remember { mutableStateOf<ScannedPage?>(null) }
    val before = remember { scan.checked }
    val timeouts = LocalAccessibilityManager.current
    LaunchedEffect(scan.checked) {
        val page = scan.checked ?: return@LaunchedEffect
        if (page === before || !s.scanTips || page.flaw == null || page.flaw in scan.closedTips) return@LaunchedEffect
        tip = page
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        delay(timeouts?.calculateRecommendedTimeoutMillis(TIP, containsIcons = true, containsText = true, containsControls = true) ?: TIP)
        tip = null
    }
    LaunchedEffect(said) {
        if (said == null) return@LaunchedEffect
        delay(1600)
        said = null
    }

    // A photo that is on its way would be lost.
    fun leave() { if (shooting) leaving = true else onDone() }

    fun shoot() {
        if (shooting || camera == null) return
        shooting = true
        tip = null
        // Settled now: until the photo is there the user may ask for another page to be taken again.
        val old = scan.takeRetaking()
        val stays = again
        again = false
        val number = scan.pages.indexOfFirst { it.file == old?.file }.takeIf { it >= 0 } ?: (scan.pages.size + scan.pending)
        synchronized(steady) { steady.taken() }
        val photo = scan.newPhoto()
        capture.takePicture(ImageCapture.OutputFileOptions.Builder(photo).build(), main, object : ImageCapture.OnImageSavedCallback {
            override fun onCaptureStarted() {
                // Now, and not when the photo has been written: who holds the phone wants to know when to move on.
                if (s.scanSound && context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_NORMAL) click.play(MediaActionSound.SHUTTER_CLICK)
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                view.bitmap?.asImageBitmap()?.let {
                    fresh = it
                    flight = Flight(it)
                }
                said = number + 1
            }

            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                shooting = false
                scan.taken(photo, old)
                if (leaving || old != null && !stays) onDone()
            }

            override fun onError(e: ImageCaptureException) {
                shooting = false
                flight = null
                fresh = null
                said = null
                synchronized(steady) { steady.forget() }
                if (old != null && scan.retaking == null) {
                    scan.retaking = old
                    again = stays
                }
                photo.delete()
                // Leaving the screen ends what is on its way, and that is no failure.
                if (e.imageCaptureError != ImageCapture.ERROR_CAMERA_CLOSED) app.messages.trySend(Message.of(e))
                if (leaving) onDone()
            }
        })
    }
    LaunchedEffect(flight) {
        if (flight == null) return@LaunchedEffect
        flash.snapTo(0.85f)
        flash.animateTo(0f, tween(220))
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
            synchronized(steady) { steady.rest() }
            // The finder is the same as for the photos, only that it looks once instead of thoroughly.
            analysis.setAnalyzer(worker) { image ->
                val now = System.currentTimeMillis()
                runCatching {
                    val picture = image.use { it.upright() }
                    val corners = app.ocr.scanner.finder.quick(picture)?.corners
                    val dark = Flaw.brightness(picture, corners) < Flaw.DARKEST
                    val seen = synchronized(steady) { steady.look(now, picture, corners).let { Sight(corners, picture.w.toFloat() / picture.h, it, steady.progress, dark) } }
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
    // The system puts it out with the camera.
    LifecycleStartEffect(Unit) { onStopOrDispose { light = false } }
    LaunchedEffect(light, camera) { camera?.takeIf { it.cameraInfo.hasFlashUnit() }?.cameraControl?.enableTorch(light) }
    val window = LocalView.current
    DisposableEffect(Unit) {
        window.keepScreenOn = true
        onDispose { window.keepScreenOn = false }
    }

    val top = @Composable {
        var menu by remember { mutableStateOf(false) }
        Row(Modifier.statusBarsPadding().height(BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.Rounded.Close, R.string.close, onClick = ::leave)
            // Beside the picture there is only just enough space for the word.
            val narrow = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
            if (!narrow) Spacer(Modifier.weight(0.6f))
            FilterChip(
                s.scanAuto, { s.scanAuto = !s.scanAuto }, { Text(stringResource(R.string.camera_auto), maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.weight(1f, fill = false).padding(horizontal = if (narrow) 0.dp else 4.dp), shape = CircleShape,
                leadingIcon = if (s.scanAuto) ({ Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                colors = FilterChipDefaults.filterChipColors(labelColor = Color.White),
            )
            if (camera?.cameraInfo?.hasFlashUnit() == true) IconAction(if (light) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff, R.string.camera_light) { light = !light }
            Box {
                IconAction(Icons.Rounded.MoreVert, R.string.camera_options) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.camera_sound)) }, { s.scanSound = !s.scanSound }, leadingIcon = { Checkbox(s.scanSound, null, Modifier.padding(horizontal = 12.dp)) })
                    DropdownMenuItem({ Text(stringResource(R.string.camera_tips)) }, { s.scanTips = !s.scanTips }, leadingIcon = { Checkbox(s.scanTips, null, Modifier.padding(horizontal = 12.dp)) })
                }
            }
        }
    }
    val finder = @Composable { modifier: Modifier ->
        Box(modifier.clip(RoundedCornerShape(24.dp)).onGloballyPositioned { finderAt = it.boundsInRoot() }, Alignment.Center) {
            AndroidView({ view }, Modifier.fillMaxSize().pointerInput(camera) {
                detectTapGestures { p ->
                    val point = view.meteringPointFactory.createPoint(p.x, p.y)
                    runCatching { camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).setAutoCancelDuration(4, TimeUnit.SECONDS).build()) }
                }
            })
            Outline(sight, Modifier.fillMaxSize())
            if (camera == null) CircularProgressIndicator()
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flash.value)))
            val shown = tip?.flaw
            var last by remember { mutableStateOf(Flaw.NO_PAGE) }
            if (shown != null) SideEffect { last = shown }
            AnimatedVisibility(shown != null, Modifier.align(Alignment.TopEnd).padding(10.dp), enter = slideInHorizontally { it / 2 } + fadeIn(), exit = slideOutHorizontally { it / 2 } + fadeOut()) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    ScanTip(
                        shown ?: last,
                        onRetake = {
                            scan.retaking = tip
                            again = true
                            val latest = scan.pending == 0 && !shooting && scan.pages.lastOrNull()?.file == tip?.file
                            synchronized(steady) { steady.again(latest) }
                            tip = null
                        },
                        onOff = { s.scanTips = false; tip = null },
                        // Closed once, it need not be told again today.
                        onClose = { tip?.flaw?.let(scan.closedTips::add); tip = null },
                    )
                }
            }
        }
    }
    val status = @Composable {
        val now = sight
        val number = said
        val text = when {
            camera == null -> ""
            number != null -> stringResource(R.string.camera_taken, number)
            now?.isDark == true && !light -> stringResource(R.string.camera_dark)
            now?.state == Steady.State.DONE && scan.retaking == null -> stringResource(R.string.camera_next)
            now?.isFar == true -> stringResource(R.string.camera_closer)
            now?.state == Steady.State.HOLD || now?.state == Steady.State.SHOOT -> stringResource(if (s.scanAuto) R.string.camera_hold else R.string.camera_shoot)
            else -> stringResource(R.string.camera_search)
        }
        val accent = MaterialTheme.colorScheme.primary
        Row(
            Modifier.clip(CircleShape).background(if (number != null) accent else Color.White.copy(alpha = if (text.isEmpty()) 0f else 0.12f)).padding(16.dp, 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            val on = if (number != null) MaterialTheme.colorScheme.onPrimary else Color.White
            if (number != null) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), on)
            Text(text, color = on, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
        }
    }
    val count = scan.pages.size + scan.pending
    val last = @Composable {
        val page = scan.pages.lastOrNull()
        val small by produceState<Bitmap?>(null, page, page?.let(scan::isReady)) {
            value = page?.let { withContext(Dispatchers.Default) { runCatching { scan.picture(it, 240) }.getOrNull() } }
            if (scan.pending == 0) fresh = null
        }
        val pop = remember { Animatable(1f) }
        var counted by remember { mutableIntStateOf(count) }
        LaunchedEffect(count) {
            if (count > counted) {
                // Until the photo has arrived.
                delay(FLIGHT - 80L)
                pop.snapTo(1.4f)
                pop.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow))
            }
            counted = count
        }
        val label = if (count == 0) stringResource(R.string.gallery) else "${stringResource(R.string.done)}, $count"
        val shape = RoundedCornerShape(12.dp)
        Box(Modifier.size(64.dp).onGloballyPositioned { lastAt = it.boundsInRoot() }) {
            Box(
                Modifier.align(Alignment.Center).size(56.dp).clip(shape).background(Color.White.copy(alpha = 0.14f)).border(1.5.dp, Color.White.copy(alpha = 0.6f), shape)
                    .clickable(role = Role.Button, onClick = if (count == 0) onGallery else ::leave).semantics { contentDescription = label },
                Alignment.Center,
            ) {
                val picture = fresh?.takeIf { flight == null } ?: small?.asImageBitmap()
                if (count == 0) Icon(Icons.Rounded.PhotoLibrary, null)
                else picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
            // The number stands at the corner, so that the page can be seen.
            if (count > 0) Text(
                "$count",
                Modifier.align(Alignment.TopEnd).graphicsLayer { scaleX = pop.value; scaleY = pop.value }.clip(CircleShape).background(MaterialTheme.colorScheme.primary).widthIn(min = 24.dp).padding(6.dp, 2.dp).testTag("scan-count"),
                MaterialTheme.colorScheme.onPrimary, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
            )
        }
    }
    val shutter = @Composable { Shutter(if (s.scanAuto && sight?.state == Steady.State.HOLD) sight?.progress ?: 0f else 0f, camera != null && !shooting, shooting, ::shoot) }
    val done = @Composable {
        Button(::leave, Modifier.testTag("scan-done"), enabled = count > 0 && !shooting, contentPadding = PaddingValues(horizontal = 18.dp), colors = ButtonDefaults.buttonColors(disabledContainerColor = Color.White.copy(alpha = 0.12f), disabledContentColor = Color.White.copy(alpha = 0.5f))) {
            Text(stringResource(R.string.done), maxLines = 1)
        }
    }
    // The same for the way back.
    BackHandler(shooting) { leaving = true }

    Box(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth > maxHeight) Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight().padding(8.dp), Alignment.Center) { finder(Modifier.aspectRatio(4 / 3f)) }
                Column(Modifier.navigationBarsPadding().fillMaxHeight().padding(horizontal = 12.dp).width(240.dp), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
                    top()
                    status()
                    shutter()
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        last()
                        done()
                    }
                }
            } else {
                // The picture is as large as it can be, and what is left belongs to the controls.
                val room = maxHeight - BAR_HEIGHT - WindowInsets.statusBars.asPaddingValues().calculateTopPadding() - 200.dp
                val high = minOf(maxWidth * 4 / 3, room.coerceAtLeast(120.dp))
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    top()
                    finder(Modifier.height(high).aspectRatio(3 / 4f))
                    Column(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding().padding(20.dp, 12.dp), Arrangement.SpaceEvenly, Alignment.CenterHorizontally) {
                        status()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { last() }
                            shutter()
                            Box(Modifier.weight(1f), Alignment.CenterEnd) { done() }
                        }
                    }
                }
            }
        }
        flight?.let { FlyingPage(it.picture, finderAt, lastAt) { if (flight === it) flight = null } }
    }
}

/** The photo stands still for a moment and then goes to the other pages, so that everybody sees that it has been taken. */
@Composable
private fun FlyingPage(picture: ImageBitmap, from: Rect, to: Rect, onArrived: () -> Unit) {
    val way = remember(picture) { Animatable(0f) }
    LaunchedEffect(picture) {
        way.animateTo(1f, tween(FLIGHT - 140, 140, FastOutSlowInEasing))
        onArrived()
    }
    Canvas(Modifier.fillMaxSize()) {
        val t = way.value
        val end = to.deflate(4.dp.toPx())
        val now = Rect(lerp(from.topLeft, end.topLeft, t), lerp(from.bottomRight, end.bottomRight, t))
        if (now.width < 1f || now.height < 1f) return@Canvas
        val k = maxOf(now.width / picture.width, now.height / picture.height)
        val cut = Size(now.width / k, now.height / k)
        val shape = Path().apply { addRoundRect(RoundRect(now, CornerRadius((24 - 12 * t).dp.toPx()))) }
        clipPath(shape) {
            drawImage(
                picture, IntOffset(((picture.width - cut.width) / 2).toInt(), ((picture.height - cut.height) / 2).toInt()), IntSize(cut.width.toInt(), cut.height.toInt()),
                IntOffset(now.left.toInt(), now.top.toInt()), IntSize(now.width.toInt(), now.height.toInt()),
            )
        }
        drawPath(shape, Color.White, style = Stroke(3.dp.toPx()))
    }
}

/** How long the page is on its way, in milliseconds. */
private const val FLIGHT = 560

/** How long a tip stays if nobody closes it, in milliseconds. */
private const val TIP = 10_000L

@Composable
private fun Shutter(progress: Float, enabled: Boolean, pressed: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val name = stringResource(R.string.camera_shoot)
    val inner by animateFloatAsState(if (pressed) 0.72f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), label = "shutter")
    Canvas(Modifier.size(80.dp).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = name }) {
        val ring = 5.dp.toPx()
        drawCircle(Color.White.copy(alpha = if (enabled || pressed) 1f else 0.4f), (size.minDimension / 2 - ring * 2) * inner)
        drawCircle(Color.White.copy(alpha = 0.6f), size.minDimension / 2 - ring / 2, style = Stroke(ring / 2))
        if (progress > 0f) drawArc(accent, -90f, 360f * progress, false, Offset(ring / 2, ring / 2), Size(size.width - ring, size.height - ring), style = Stroke(ring, cap = StrokeCap.Round))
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
