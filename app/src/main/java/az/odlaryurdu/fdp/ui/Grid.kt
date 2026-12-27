package az.odlaryurdu.fdp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.table.Choice
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.Names
import az.odlaryurdu.fdp.table.Sheet
import az.odlaryurdu.fdp.table.SheetView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A sheet that is moved, made larger and chosen from with the fingers. */
@Composable
fun BoxScope.Grid(v: SheetView, painter: GridPainter, hits: Set<Long>, hit: Long, onOpen: (Drawing) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colours = remember(scheme) { GridColours.of(scheme) }
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    val hands = remember(v, scope) { GridHands(v, painter, scope, onOpen) { touch.performHapticFeedback(HapticFeedbackType.LongPress) } }
    LaunchedEffect(v) {
        snapshotFlow { v.wanted to v.isReady }.collect { (cell, ready) ->
            if (cell == null || !ready) return@collect
            hands.rest()
            val (dx, dy) = v.wayTo(cell.first, cell.second)
            v.wanted = null
            var done = 0f
            // From far away the last part of the way is enough to see where one arrives.
            val far = 4000f
            v.scrollBy(dx - dx.coerceIn(-far, far), dy - dy.coerceIn(-far, far))
            if (dx != 0f || dy != 0f) animate(0f, 1f, animationSpec = tween(260, easing = FastOutSlowInEasing)) { at, _ ->
                v.scrollBy(dx.coerceIn(-far, far) * (at - done), dy.coerceIn(-far, far) * (at - done))
                done = at
            }
        }
    }
    val a = v.area
    val chosen = a?.let { "$it: " + v.text(v.sheet.cell(it.top, it.left), it.top, it.left) } ?: v.sheet.name
    val ways = listOf(stringResource(R.string.cell_below) to (1 to 0), stringResource(R.string.cell_above) to (-1 to 0), stringResource(R.string.cell_right) to (0 to 1), stringResource(R.string.cell_left) to (0 to -1))
    val seen = if (v.sheet.drawings.isEmpty() || !v.isReady) emptyList() else remember(v) { derivedStateOf { v.drawingsInSight().take(10) } }.value.map { it to stringResource(R.string.drawing_open, nameOf(it)) }
    Canvas(
        // Without this the paper would be drawn over the bar above, too.
        Modifier.fillMaxSize().clipToBounds().testTag("table").onSizeChanged { v.resize(it.width.toFloat(), it.height.toFloat()) }
            .semantics {
                contentDescription = chosen
                liveRegion = LiveRegionMode.Polite
                customActions = ways.map { (name, way) -> CustomAccessibilityAction(name) { v.step(way.first, way.second); true } } + seen.map { (d, name) -> CustomAccessibilityAction(name) { onOpen(d); true } }
            }
            .pointerInput(hands) { hands.watch(this) },
    ) { if (v.isReady) drawIntoCanvas { painter.draw(it.nativeCanvas, size.width, size.height, v, colours, hits, hit) } }
    Thumb(v)
    ZoomHint(v)
}

/** Tells for a moment how large the sheet is shown. */
@Composable
private fun BoxScope.ZoomHint(v: SheetView) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(v) {
        var first = true
        snapshotFlow { v.zoom }.collect { if (first) first = false else shown = true }
    }
    LaunchedEffect(v.zoom, shown) { delay(900); shown = false }
    AnimatedVisibility(shown, Modifier.align(Alignment.Center), fadeIn(), fadeOut()) {
        Text(
            percent(v.zoom), Modifier.background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f), CircleShape).padding(horizontal = 18.dp, vertical = 8.dp),
            MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.titleMedium,
        )
    }
}

/** For long sheets: shows while one moves how far one is, and brings one anywhere. */
@Composable
private fun BoxScope.Thumb(v: SheetView) {
    var moving by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(v) {
        var last = v.y
        snapshotFlow { v.y }.collect { if (it != last) moving = true; last = it }
    }
    LaunchedEffect(v.y, held, moving) { if (!held) { delay(1500); moving = false } }
    val long = v.isReady && v.screens > 2.5f
    AnimatedVisibility(long && (moving || held), Modifier.align(Alignment.TopEnd).padding(top = 34.dp, bottom = 8.dp), fadeIn(), fadeOut()) {
        var track by remember { mutableFloatStateOf(1f) }
        Box(Modifier.fillMaxSize().onSizeChanged { track = it.height.toFloat() }) {
            Row(
                Modifier.align(Alignment.TopEnd).offset { IntOffset(0, ((track - 52.dp.toPx()) * v.progress).roundToInt()) }.height(52.dp)
                    .pointerInput(v) {
                        val way = track - 52.dp.toPx()
                        detectVerticalDragGestures({ held = true }, { held = false }, { held = false }) { change, by ->
                            change.consume()
                            if (way > 0) v.goTo(v.progress + by / way)
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (held) Text(
                    (v.rowAt(v.headHeight + v.frozenHeight + 1) + 1).toString(),
                    Modifier.padding(end = 10.dp).background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f), RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 6.dp),
                    MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.titleMedium,
                )
                // Wide enough for a finger, however thin it looks.
                Box(Modifier.width(28.dp).height(52.dp), Alignment.CenterEnd) {
                    Box(Modifier.padding(end = 3.dp).width(if (held) 9.dp else 6.dp).height(46.dp).background(if (held) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), CircleShape))
                }
            }
        }
    }
}

/** Understands what fingers on a sheet mean. */
internal class GridHands(private val v: SheetView, private val painter: GridPainter, private val scope: CoroutineScope, private val open: (Drawing) -> Unit, private val buzz: () -> Unit) {
    private var flying: Job? = null

    private enum class Grasp { START, END, WIDTH, NOTHING }

    fun rest() { flying?.cancel() }

    suspend fun watch(input: PointerInputScope) = coroutineScope {
        input.awaitEachGesture {
            val down = awaitFirstDown()
            val flew = flying?.isActive == true
            rest()
            when (val grasp = graspAt(down.position)) {
                Grasp.WIDTH -> width(down)
                // Cells are small: who only touches a dot means the cell that is there.
                Grasp.START, Grasp.END -> if (!extend(this@coroutineScope, down.id, down.position, grasp == Grasp.START)) tap(down.position)
                Grasp.NOTHING -> touch(this@coroutineScope, down, flew)
            }
        }
    }

    private fun graspAt(at: Offset): Grasp {
        val reach = 18 * v.density
        fun near(p: Pair<Float, Float>?) = if (p == null || p.first < v.headWidth - 1 || p.second < v.headHeight - 1) Float.MAX_VALUE else hypot(p.first - at.x, p.second - at.y)
        val grip = v.grip()
        if (grip != null && at.y < v.headHeight * 1.3f && abs(at.x - grip) < reach) return Grasp.WIDTH
        val start = near(v.startHandle())
        val end = near(v.endHandle())
        return if (minOf(start, end) > reach) Grasp.NOTHING else if (end <= start) Grasp.END else Grasp.START
    }

    private suspend fun AwaitPointerEventScope.touch(drags: CoroutineScope, down: PointerInputChange, flew: Boolean) {
        val speed = VelocityTracker()
        speed.addPointerInputChange(down)
        val slop = viewConfiguration.touchSlop
        var gone = Offset.Zero
        val began = try {
            withTimeout(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.size > 1) return@withTimeout true
                    val change = event.changes.first()
                    speed.addPointerInputChange(change)
                    if (change.changedToUp()) {
                        change.consume()
                        // The touch that stops a sheet in its flight is meant for nothing else.
                        if (!flew) tap(change.position)
                        return@withTimeout false
                    }
                    gone = change.position - down.position
                    if (gone.getDistance() > slop) return@withTimeout true
                }
                @Suppress("UNREACHABLE_CODE") false
            }
        } catch (_: PointerEventTimeoutCancellationException) {
            null
        }
        if (began == false) return
        if (began == null) {
            buzz()
            hold(down.position)
            extend(drags, down.id, down.position, false)
            return
        }
        move(speed, gone)
    }

    private fun tap(at: Offset) {
        val inRows = at.x < v.headWidth
        val inColumns = at.y < v.headHeight
        val row = v.rowAt(at.y)
        val column = v.columnAt(at.x)
        when {
            inRows && inColumns -> v.choice = Choice(0, 0, kind = Choice.Kind.ALL)
            inRows -> v.choice = Choice(row, 0, kind = Choice.Kind.ROWS)
            inColumns -> v.choice = Choice(0, column, kind = Choice.Kind.COLUMNS)
            else -> {
                v.drawingAt(at.x, at.y)?.let { return open(it) }
                v.choose(row, column)
                v.wanted = row to column
            }
        }
    }

    /** What a finger that rests begins to choose. */
    private fun hold(at: Offset) {
        if (at.x < v.headWidth || at.y < v.headHeight) tap(at) else v.choose(v.rowAt(at.y), v.columnAt(at.x))
    }

    /** Moves the sheet, and with two fingers makes it larger or smaller. */
    private suspend fun AwaitPointerEventScope.move(speed: VelocityTracker, gone: Offset) {
        // A hand that goes nearly straight means to go straight.
        var lockX = abs(gone.y) > 2.5f * abs(gone.x)
        var lockY = abs(gone.x) > 2.5f * abs(gone.y)
        var fingers = 1
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            if (pressed > 1) {
                fingers = 2
                lockX = false
                lockY = false
                speed.resetTracking()
                val centre = event.calculateCentroid(useCurrent = true)
                val pan = event.calculatePan()
                v.scrollBy(-pan.x, -pan.y)
                if (centre != Offset.Unspecified) v.zoomBy(event.calculateZoom(), centre.x, centre.y)
            } else {
                val change = event.changes.first()
                speed.addPointerInputChange(change)
                val pan = event.calculatePan()
                if (pressed == 1) v.scrollBy(if (lockX) 0f else -pan.x, if (lockY) 0f else -pan.y)
            }
            event.changes.forEach { if (it.positionChanged()) it.consume() }
            if (pressed == 0) break
        }
        // Fingers never leave at the same moment, and the last one is not meant to throw the sheet.
        if (fingers > 1) return
        val most = viewConfiguration.maximumFlingVelocity
        val velocity = speed.calculateVelocity(androidx.compose.ui.unit.Velocity(most, most))
        val decay = splineBasedDecay<Float>(androidx.compose.ui.unit.Density(v.density))
        flying = scope.launch {
            if (!lockX && abs(velocity.x) > 80) launch { fly(-velocity.x, decay) { v.scrollBy(it, 0f).first } }
            if (!lockY && abs(velocity.y) > 80) launch { fly(-velocity.y, decay) { v.scrollBy(0f, it).second } }
        }
    }

    private suspend fun fly(velocity: Float, decay: androidx.compose.animation.core.DecayAnimationSpec<Float>, by: (Float) -> Boolean) {
        var last = 0f
        AnimationState(0f, velocity).animateDecay(decay) {
            val step = value - last
            last = value
            if (step != 0f && !by(step)) cancelAnimation()
        }
    }

    /** Chooses from one cell to another one. At an edge the sheet moves on by itself. Returns whether the finger went anywhere. */
    private suspend fun AwaitPointerEventScope.extend(drags: CoroutineScope, id: PointerId, from: Offset, isStart: Boolean): Boolean {
        var finger = from
        val old = v.choice ?: return false
        val area = v.area ?: return false
        // The corner that stays.
        val fixed = if (old.kind != Choice.Kind.CELLS) old else if (isStart) Choice(area.bottom, area.right) else Choice(area.top, area.left)
        var moved = false
        fun follow() {
            val row = v.rowAt(finger.y.coerceAtLeast(v.headHeight))
            val column = v.columnAt(finger.x.coerceAtLeast(v.headWidth))
            v.choice = fixed.copy(toRow = row, toColumn = column)
        }
        val edge = 36 * v.density
        fun push(at: Float, low: Float, high: Float) = if (at < low + edge) (at - low - edge).coerceAtLeast(-edge) / 3 else if (at > high - edge) (at - high + edge).coerceAtMost(edge) / 3 else 0f
        val going = drags.launch {
            while (true) {
                withFrameNanos { }
                if (!moved) continue
                val dx = if (fixed.kind == Choice.Kind.ROWS) 0f else push(finger.x, v.headWidth, size.width.toFloat())
                val dy = if (fixed.kind == Choice.Kind.COLUMNS) 0f else push(finger.y, v.headHeight, size.height.toFloat())
                if (dx != 0f || dy != 0f) { v.scrollBy(dx, dy); follow() }
            }
        }
        v.isChoosing = true
        try {
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: break
                if (change.positionChanged()) {
                    finger = change.position
                    if (moved || (finger - from).getDistance() > viewConfiguration.touchSlop / 2) {
                        moved = true
                        if (fixed.kind != Choice.Kind.ALL) follow()
                    }
                }
                change.consume()
                if (!change.pressed) break
            }
        } finally {
            v.isChoosing = false
            going.cancel()
        }
        return moved
    }

    /** The grip of a column: drawn it changes the width, and touched it fits it to what is in the column. */
    private suspend fun AwaitPointerEventScope.width(down: PointerInputChange) {
        val area = v.area ?: return
        val before = v.columns.size(area.right)
        var moved = false
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            val by = change.position.x - down.position.x
            if (moved || abs(by) > viewConfiguration.touchSlop) {
                moved = true
                for (c in area.left..area.right) if (!v.columns.isHidden(c)) v.widen(c, before + by / v.scale)
            }
            change.consume()
            if (!change.pressed) break
        }
        if (!moved) fit()
    }

    fun fit() = v.area?.let { a -> for (c in a.left..a.right.coerceAtMost(a.left + 100)) if (!v.columns.isHidden(c)) v.widen(c, painter.widthFor(v, c)) }
}

internal fun hitKeys(hits: List<az.odlaryurdu.fdp.table.TableModel.Hit>, tab: Int): Set<Long> = hits.filter { it.tab == tab }.mapTo(HashSet()) { Sheet.key(it.row, it.column) }

internal fun nameOfColumns(left: Int, right: Int) = Names.column(left) + if (left == right) "" else ":" + Names.column(right)
