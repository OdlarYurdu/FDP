package az.odlaryurdu.fdp.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.reader.ReaderModel
import kotlin.math.abs

/** Full-screen slides. Drawings made here are never stored in the document. */
@Composable
fun Presentation(model: ReaderModel, onClose: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(model.currentPage) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var bar by remember { mutableStateOf(true) }
    var pen by remember { mutableStateOf(false) }
    // Strokes per page, as fractions of the screen so that they survive rotation.
    val drawings = remember { mutableStateMapOf<Int, List<List<Offset>>>() }
    val view = LocalView.current
    fun turn(step: Int) {
        page = (page + step).coerceIn(0, model.pageCount - 1)
    }
    fun close() {
        if (page != model.currentPage) model.goTo(page, jump = false)
        onClose()
    }
    BackHandler { close() }
    SystemBars(false)
    DisposableEffect(Unit) {
        val before = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = before }
    }

    val slide by produceState<Pair<Int, Bitmap>?>(null, page, size) {
        if (size != IntSize.Zero) model.slide(page, size.width, size.height)?.let { value = page to it }
    }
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
                if (pen) detectDragGestures(onDragStart = { p ->
                    drawings[page] = drawings[page].orEmpty() + listOf(listOf(Offset(p.x / this.size.width, p.y / this.size.height)))
                }) { change, _ ->
                    change.consume()
                    val all = drawings[page].orEmpty()
                    val p = Offset(change.position.x / this.size.width, change.position.y / this.size.height)
                    if (all.isNotEmpty()) drawings[page] = all.dropLast(1) + listOf(all.last() + p)
                } else {
                    var moved = 0f
                    detectHorizontalDragGestures(onDragStart = { moved = 0f }, onDragEnd = { if (abs(moved) > 60.dp.toPx()) turn(if (moved < 0) 1 else -1) }) { _, d -> moved += d }
                }
            },
    ) {
        Crossfade(slide, label = "slide") { s ->
            Canvas(Modifier.fillMaxSize()) {
                val b = s?.second ?: return@Canvas
                drawImage(b.asImageBitmap(), dstOffset = IntOffset(((this.size.width - b.width) / 2).toInt(), ((this.size.height - b.height) / 2).toInt()))
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            drawings[page].orEmpty().forEach { stroke ->
                val path = Path()
                stroke.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x * this.size.width, p.y * this.size.height) else path.lineTo(p.x * this.size.width, p.y * this.size.height) }
                drawPath(path, Color(0xFFFF3D3D), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        AnimatedVisibility(bar || pen, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(12.dp)) {
            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)) {
                Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.Rounded.NavigateBefore, R.string.previous, page > 0) { turn(-1) }
                    Text("${page + 1} / ${model.pageCount}", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelLarge)
                    IconAction(Icons.Rounded.NavigateNext, R.string.next, page < model.pageCount - 1) { turn(1) }
                    IconAction(Icons.Rounded.Draw, R.string.tool_ink, tint = if (pen) MaterialTheme.colorScheme.error else null) { pen = !pen }
                    IconAction(Icons.Rounded.DeleteSweep, R.string.clear, drawings[page]?.isNotEmpty() == true) { drawings.remove(page) }
                    IconAction(Icons.Rounded.Close, R.string.close, onClick = ::close)
                }
            }
        }
    }
}
