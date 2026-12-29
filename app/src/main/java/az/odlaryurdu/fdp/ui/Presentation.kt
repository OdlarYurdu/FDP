package az.odlaryurdu.fdp.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.NavigateBefore
import androidx.compose.material.icons.rounded.NavigateNext
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.office.Turn
import az.odlaryurdu.fdp.reader.ReaderModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** A slide on the screen: one whose pieces can move, or the page of a PDF. */
private class Scene(val page: Int, val slide: SlideShow.Slide?, val picture: Bitmap?) {
    /** How often one has tapped for the next thing on it. */
    var step by mutableIntStateOf(0)
    /** Milliseconds since then. */
    var clock by mutableFloatStateOf(0f)
    val width get() = slide?.width ?: picture!!.width
    val height get() = slide?.height ?: picture!!.height
    val last get() = slide?.steps?.lastIndex ?: 0

    fun draw(canvas: Canvas) {
        if (slide != null) slide.draw(canvas, step, clock) else picture?.let { canvas.drawBitmap(it, 0f, 0f, null) }
    }
}

/** A page of a PDF comes softly. */
private val SOFT = Turn(Turn.Kind.FADE, length = 250)

private const val ENDED = -1

private fun Rect.shareOf(p: Offset) = Offset((p.x - left) / width, (p.y - top) / height)

/** Full-screen slides, with what moves on those of a presentation. Drawings made here are never stored in the document. */
@Composable
fun Presentation(model: ReaderModel, onClose: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(model.currentPage) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var bar by remember { mutableStateOf(true) }
    var pen by remember { mutableStateOf(false) }
    val drawings = model.slideDrawings
    val view = LocalView.current
    // Pages that were changed here are only in the PDF.
    val show = remember(model) { model.word?.takeIf { model.isSlides && !model.isDirty && !model.canUndo }?.let { SlideShow(view.context.applicationContext, it) } }
    /** The step at which the slide [page] is to be shown when it comes, or [ENDED] for its last one. */
    var first by rememberSaveable { mutableIntStateOf(0) }
    var scene by remember { mutableStateOf<Scene?>(null) }
    /** What was there before, as one has left it, and how much of the new slide has come. */
    var gone by remember { mutableStateOf<Scene?>(null) }
    var come by remember { mutableFloatStateOf(1f) }
    fun turn(by: Int) {
        val here = scene?.takeIf { it.page == page }
        if (here != null && here.step + by in 0..here.last) {
            here.step += by
            here.clock = if (by > 0) 0f else Float.MAX_VALUE
            first = here.step
        } else {
            val to = (page + by).coerceIn(0, model.pageCount - 1)
            if (to == page) return
            page = to
            // Going back one sees a slide as one has left it.
            first = if (by > 0) 0 else ENDED
        }
    }
    fun close() {
        if (page != model.currentPage) model.goTo(page, jump = false)
        drawings.clear()
        onClose()
    }
    BackHandler { close() }
    SystemBars(false)
    DisposableEffect(Unit) {
        val before = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = before }
    }

    if (show != null) {
        val activity = view.context as? Activity
        DisposableEffect(activity) {
            // Slides are wide, and a phone that does not turn by itself would show them small.
            val wide = model.pageSizes.firstOrNull()?.let { it.width > it.height } == true
            if (wide) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            onDispose { if (wide && activity?.isChangingConfigurations == false) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        }
        LaunchedEffect(show) { try { awaitCancellation() } finally { withContext(NonCancellable) { show.close() } } }
        LaunchedEffect(bar, page, first, pen) {
            delay(3000)
            bar = false
        }
    }
    LaunchedEffect(page, size) {
        if (size == IntSize.Zero) return@LaunchedEffect
        val slide = show?.slide(page, size.width, size.height)
        val new = Scene(page, slide, if (slide == null) model.slide(page, size.width, size.height) ?: return@LaunchedEffect else null)
        val old = scene
        new.step = if (first == ENDED) new.last else first.coerceAtMost(new.last)
        if (first == ENDED || old?.page == page) new.clock = Float.MAX_VALUE
        val turn = if (old == null || old.page == page) null else if (slide == null) SOFT else slide.turn.takeIf { page > old.page }
        gone = if (turn != null && turn.length > 0) old else null
        come = if (gone == null) 1f else 0f
        scene = new
        if (gone != null) {
            val from = withFrameNanos { it }
            while (come < 1) withFrameNanos { come = ((it - from) / 1e6f / turn!!.length).coerceAtMost(1f) }
            gone = null
        }
        // The next one is ready then when it is wanted.
        if (page + 1 < model.pageCount) show?.slide(page + 1, size.width, size.height)
    }
    LaunchedEffect(scene, scene?.step, gone == null) {
        val s = scene ?: return@LaunchedEffect
        val slide = s.slide ?: return@LaunchedEffect
        if (gone != null) return@LaunchedEffect
        val length = slide.length(s.step).toFloat()
        val goesOn = slide.goesOn(s.step)
        val before = s.clock.coerceAtMost(length)
        val from = withFrameNanos { it }
        while (s.clock < length || goesOn) withFrameNanos { s.clock = before + (it - from) / 1e6f }
    }
    scene?.slide?.let { s ->
        DisposableEffect(s) {
            s.play(true)
            onDispose { s.play(false) }
        }
    }
    /** Where the slide is on the screen. What is drawn belongs to it and not to the screen, which may be turned. */
    fun place(): Rect? = scene?.takeIf { it.page == page }?.let { b -> Rect(Offset((size.width - b.width) / 2f, (size.height - b.height) / 2f), Size(b.width.toFloat(), b.height.toFloat())) }
    val description = stringResource(R.string.page_of, page + 1, model.pageCount)
    Box(
        Modifier.fillMaxSize().background(Color.Black).onSizeChanged { size = it }.semantics { contentDescription = description }
            .pointerInput(pen) {
                if (!pen) detectTapGestures { p ->
                    when {
                        p.x < this.size.width * 0.3f -> turn(-1)
                        p.x > this.size.width * 0.7f -> turn(1)
                        else -> bar = !bar
                    }
                }
            }
            .pointerInput(pen) {
                if (pen) {
                    var draws = false
                    detectDragGestures(onDragStart = { p ->
                        val r = place()
                        draws = r != null
                        if (r != null) drawings[page] = drawings[page].orEmpty() + listOf(listOf(r.shareOf(p)))
                    }) { change, _ ->
                        change.consume()
                        val all = drawings[page].orEmpty()
                        val r = place()
                        if (draws && r != null && all.isNotEmpty()) drawings[page] = all.dropLast(1) + listOf(all.last() + r.shareOf(change.position))
                    }
                } else {
                    var moved = 0f
                    detectHorizontalDragGestures(onDragStart = { moved = 0f }, onDragEnd = { if (abs(moved) > 60.dp.toPx()) turn(if (moved < 0) 1 else -1) }) { _, d -> moved += d }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val s = scene ?: return@Canvas
            s.slide?.frame
            val canvas = drawContext.canvas.nativeCanvas
            translate(((this.size.width - s.width) / 2).toInt().toFloat(), ((this.size.height - s.height) / 2).toInt().toFloat()) {
                val old = gone
                if (old == null) s.draw(canvas) else SlideShow.turn(canvas, s.slide?.turn ?: SOFT, come, s.width.toFloat(), s.height.toFloat(), old::draw, s::draw)
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val r = place() ?: return@Canvas
            drawings[page].orEmpty().forEach { stroke ->
                val path = Path()
                stroke.map { Offset(r.left + it.x * r.width, r.top + it.y * r.height) }.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
                drawPath(path, Color(0xFFFF3D3D), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        AnimatedVisibility(bar || pen, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(12.dp)) {
            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)) {
                Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.Rounded.NavigateBefore, R.string.previous, page > 0 || (scene?.step ?: 0) > 0) { turn(-1) }
                    Text("${page + 1} / ${model.pageCount}", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelLarge)
                    IconAction(Icons.Rounded.NavigateNext, R.string.next, page < model.pageCount - 1 || scene?.let { it.step < it.last } == true) { turn(1) }
                    IconAction(Icons.Rounded.Draw, R.string.tool_ink, tint = if (pen) MaterialTheme.colorScheme.error else null) { pen = !pen }
                    IconAction(Icons.Rounded.DeleteSweep, R.string.clear, drawings[page]?.isNotEmpty() == true) { drawings.remove(page) }
                    IconAction(Icons.Rounded.Close, R.string.close, onClick = ::close)
                }
            }
        }
    }
}
