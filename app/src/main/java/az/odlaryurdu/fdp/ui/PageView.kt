package az.odlaryurdu.fdp.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.engine.AnnotInfo
import az.odlaryurdu.fdp.engine.AnnotKind
import az.odlaryurdu.fdp.engine.AnnotStyle
import az.odlaryurdu.fdp.engine.OledColors
import az.odlaryurdu.fdp.engine.PPoint
import az.odlaryurdu.fdp.engine.PQuad
import az.odlaryurdu.fdp.engine.PRect
import az.odlaryurdu.fdp.engine.arrow
import az.odlaryurdu.fdp.reader.Erasing
import az.odlaryurdu.fdp.reader.CarriedMark
import az.odlaryurdu.fdp.reader.FitMode
import az.odlaryurdu.fdp.reader.MarkPicture
import az.odlaryurdu.fdp.reader.PageBitmap
import az.odlaryurdu.fdp.reader.PageBox
import az.odlaryurdu.fdp.reader.PageRenderer
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.reader.TextTouch
import az.odlaryurdu.fdp.reader.Tool
import az.odlaryurdu.fdp.reader.Viewport
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** What the finger is drawing right now, before it becomes part of the document. */
private class LiveMark(val page: Int, val tool: Tool, val style: AnnotStyle, val points: List<PPoint>)

/**
 * Where the button with the page number is. The page takes its touches along with its own, because a swipe that
 * happens to start on the button has to turn the page all the same.
 */
class MarkerPlace {
    /** On the screen; null while the button is hidden. */
    var bounds: Rect? = null
    var page = Offset.Zero
    /** How far the button goes from the first page to the last. */
    var track = 0f

    fun contains(at: Offset, reach: Float) = bounds?.inflate(reach)?.contains(at + page) == true
}

/** The document: scrolls, zooms, and turns touches into reading or editing. */
@Composable
fun PageView(
    model: ReaderModel,
    topInset: Float,
    bottomInset: Float,
    colors: PageColors,
    onLink: (String) -> Unit,
    onTapEmpty: () -> Unit,
    marker: MarkerPlace,
    onMarker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val vp = model.viewport
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val motion = remember(model) { Motion(vp, scope, density) { model.settings.fit } }
    var live by remember(model) { mutableStateOf<LiveMark?>(null) }
    val link by rememberUpdatedState(onLink)
    val tapEmpty by rememberUpdatedState(onTapEmpty)
    val tapMarker by rememberUpdatedState(onMarker)

    LaunchedEffect(model) {
        snapshotFlow { planFor(model, motion) }.collect(model.renderer::update)
    }
    // The same pages, drawn in other colours.
    LaunchedEffect(model) { snapshotFlow { model.settings.colorMode.isDark }.collect { model.renderer.refresh() } }
    LaunchedEffect(model) {
        // A finger that only rests on the page must not keep it blurred.
        snapshotFlow { Triple(vp.ox, vp.oy, vp.scale) }.collectLatest {
            motion.resting = false
            delay(100)
            motion.resting = true
        }
    }
    LaunchedEffect(model, topInset, bottomInset) { if (vp.width > 0) vp.resize(vp.width, vp.height, topInset, bottomInset) }
    LaunchedEffect(model.scrollRequest) {
        val r = model.scrollRequest ?: return@LaunchedEffect
        motion.stop()
        motion.goTo(r.page, r.target)
        model.scrollRequest = null
    }

    LaunchedEffect(model) {
        // What is being written stays in sight above the keyboard.
        snapshotFlow { model.writing.textEdit?.takeIf { vp.cover > 0f }?.let { Triple(it.target.page, it.caretArea, vp.cover) } }.filterNotNull().distinctUntilChanged()
            .collectLatest { (page, area) -> if (vp.isReady && page < model.pageCount) motion.reveal(page, area, model.writing.textEdit?.area ?: area) }
    }

    val gestures = remember(model) {
        PageGestures(
            model, motion, marker,
            onMarker = { tapMarker() },
            onLive = { live = it },
            onLink = { link(it) },
            onTapEmpty = { tapEmpty() },
            onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
        )
    }

    val resources = LocalResources.current
    val words = pageWords(model)
    Canvas(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .testTag("page")
            .semantics { contentDescription = resources.getString(R.string.page_of, model.currentPage + 1, model.pageCount) + words.value }
            .onGloballyPositioned { marker.page = it.positionInRoot() }
            .onSizeChanged { vp.resize(it.width, it.height, topInset, bottomInset) }
            .pointerInput(model) { awaitEachGesture { with(gestures) { run() } } }
            .pointerInput(model) { scrollWheel(vp) { model.aloud.looksElsewhere = true } },
    ) {
        drawRect(colors.desk)
        if (!vp.isReady) return@Canvas
        if (vp.continuous || vp.swipe == 0f) {
            for (box in vp.visibleBoxes()) drawPage(model, colors, box, vp.toScreen(box, box.crop), live)
        } else {
            val other = motion.neighbour(vp.swipe)
            if (other == null) translateBy(vp.swipe) { for (box in vp.visibleBoxes()) drawPage(model, colors, box, vp.toScreen(box, box.crop), live) }
            else drawPageTurn(vp, other, colors) { box, r, current, cut ->
                if (current) drawPage(model, colors, box, r, live, cut) else drawPaper(model, colors, box, r, cut)
            }
        }
    }
}

/** The pages as they are seen first. Nothing can be done with them yet. */
@Composable
internal fun StillPages(model: ReaderModel, topInset: Float, bottomInset: Float, colors: PageColors) {
    val vp = model.viewport
    LaunchedEffect(model) {
        snapshotFlow {
            val boxes = vp.visibleBoxes().sortedBy { abs(it.page - model.currentPage) }
            PageRenderer.Plan(visible = boxes.map { PageRenderer.Want(it.page, model.revision(it.page), it.crop, vp.fitWidthScale * it.factor, vp.scale * it.factor, null) }, previews = model.soon(boxes.lastOrNull()?.page ?: model.currentPage))
        }.collect { if (vp.isReady) model.renderer.update(it) }
    }
    Canvas(Modifier.fillMaxSize().clipToBounds().onSizeChanged { vp.resize(it.width, it.height, topInset, bottomInset) }) {
        drawRect(colors.desk)
        for (box in vp.visibleBoxes()) drawPage(model, colors, box, vp.toScreen(box, box.crop), null)
    }
}

/** Screen readers get the words of the page, not just its number. */
@Composable
private fun pageWords(model: ReaderModel): State<String> {
    val context = LocalContext.current
    return produceState("", model) {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        snapshotFlow { model.currentPage to model.changes }.collect { (page, _) ->
            value = if (manager?.isTouchExplorationEnabled == true && model.pageCount > 0) "\n" + model.plainText(page).take(4000) else ""
        }
    }
}

private fun planFor(model: ReaderModel, motion: Motion): PageRenderer.Plan {
    val vp = model.viewport
    if (!vp.isReady) return PageRenderer.Plan()
    val moving = motion.moving && !motion.resting
    fun want(box: PageBox, visible: Boolean): PageRenderer.Want {
        val fit = vp.fitWidthScale * box.factor
        val exact = visible && !moving
        return PageRenderer.Want(box.page, model.revision(box.page), box.crop, fit, if (exact) vp.scale * box.factor else fit, if (exact) vp.visiblePart(box) else null)
    }
    val boxes = vp.visibleBoxes()
    val current = model.currentPage
    val rows = vp.layout.rows
    val first = vp.layout.rowOf(boxes.firstOrNull()?.page ?: current).index
    val last = vp.layout.rowOf(boxes.lastOrNull()?.page ?: current).index
    // Most of the work goes where the reader is heading.
    val ahead = { n: Int -> rows.getOrNull(if (motion.forward) last + n else first - n)?.boxes.orEmpty() }
    val behind = { n: Int -> rows.getOrNull(if (motion.forward) first - n else last + n)?.boxes.orEmpty() }
    return PageRenderer.Plan(
        visible = boxes.sortedBy { abs(it.page - current) }.map { want(it, true) },
        nearby = (ahead(1) + ahead(2) + behind(1) + ahead(3)).map { want(it, false) },
        previews = ((1..30).flatMap(ahead) + (1..12).flatMap(behind)).map { it.page },
        settled = !moving,
    )
}

// ---- Movement ---------------------------------------------------------------------------------

/** Sideways speed in px per second from which on a swipe turns the page, however short it was. */
private const val MIN_TURN = 900f

private object RealTime : MotionDurationScale {
    override val scaleFactor get() = 1f
}

/** Animated movement of the page. Any touch stops it. */
private class Motion(
    private val vp: Viewport, private val scope: CoroutineScope, val density: Density, private val homeFit: () -> FitMode,
) {
    private var job: Job? = null
    /** True while the view moves, by finger or on its own. */
    var moving by mutableStateOf(false)
    /** True when nothing has moved for a moment. */
    var resting by mutableStateOf(true)

    /** Direction of the last movement: towards the end of the document or back. */
    var forward by mutableStateOf(true)
        private set
    /** Speed of a running fling, so that another one in the same direction can add to it. */
    var speed = 0f
        private set

    val isAnimating get() = job?.isActive == true

    fun heading(dy: Float) {
        if (abs(dy) > 0.5f) forward = dy < 0
    }

    /** Row that a sheet is falling onto by itself. */
    private var landing: Int? = null

    fun stop() {
        job?.cancel()
        job = null
        speed = 0f
        // A sheet never stays in the air. Quick swipes in a row turn a page each.
        landing?.let(::land)
        landing = null
    }

    private fun animate(block: suspend CoroutineScope.() -> Unit) {
        stop()
        moving = true
        // With animations switched off or shortened in the phone's settings, a fling would end in one jump.
        job = scope.launch(RealTime) {
            block()
            moving = false
        }
    }

    /** Calls [step] with the seconds since the last time until [stop]. */
    fun everyFrame(step: (seconds: Float) -> Unit) = animate {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            step((now - last) / 1e9f)
            last = now
        }
    }

    fun fling(vx: Float, vy: Float) = animate {
        heading(vy)
        val decay = splineBasedDecay<Float>(density)
        coroutineScope {
            launch {
                var last = 0f
                AnimationState(0f, vx).animateDecay(decay) {
                    if (abs(vp.panBy(value - last, 0f).x) > 0.5f) cancelAnimation()
                    last = value
                }
            }
            launch {
                var last = 0f
                AnimationState(0f, vy).animateDecay(decay) {
                    speed = velocity
                    if (abs(vp.panBy(0f, value - last).y) > 0.5f) cancelAnimation()
                    last = value
                }
                speed = 0f
            }
        }
    }

    /** Row that a sideways swipe leads to, or null at the ends. */
    fun neighbour(shift: Float): Int? {
        val forward = (shift < 0) != vp.layout.rtl
        return (vp.row + if (forward) 1 else -1).takeIf { it in vp.layout.rows.indices }
    }

    private fun land(row: Int) = if (row == vp.row) vp.swipe = 0f else vp.showRow(row)

    fun finishSwipe(vx: Float, mayTurn: Boolean = true) {
        val shift = vp.swipe
        val other = neighbour(shift)
        val onward = if (shift < 0) -vx else vx
        // Pushed back with some speed, the page falls back, however far it had come.
        val turns = mayTurn && other != null && (onward > MIN_TURN || abs(shift) > vp.width * 0.3f && onward > -MIN_TURN)
        val end = if (!turns) 0f else if (shift < 0) -vp.width.toFloat() else vp.width.toFloat()
        val goal = if (turns) other!! else vp.row
        animate {
            val way = abs(end - shift) / vp.width
            Animatable(shift).animateTo(end, tween((140 + 340 * way).toInt(), easing = LinearOutSlowInEasing)) { vp.swipe = value }
            landing = null
            land(goal)
        }
        landing = goal
    }

    fun toggleZoom(x: Float, y: Float) {
        val home = vp.scaleFor(homeFit())
        val zoomedIn = vp.scale > home * 1.1f
        animate {
            Animatable(vp.scale).animateTo(if (zoomedIn) home else home * 2.4f, tween(220)) { vp.zoomTo(value, x, y) }
            if (zoomedIn) vp.applyFit(homeFit())
        }
    }

    fun reveal(page: Int, target: PRect, around: PRect) {
        val (x, y) = vp.offsetToReveal(page, target, around)
        val fromX = vp.ox
        val fromY = vp.oy
        if (abs(x - fromX) < 1f && abs(y - fromY) < 1f) return
        animate { Animatable(0f).animateTo(1f, tween(200)) { vp.moveTo(fromX + (x - fromX) * value, fromY + (y - fromY) * value) } }
    }

    suspend fun goTo(page: Int, target: PRect?) {
        if (!vp.continuous) {
            val r = vp.layout.rowOf(page).index
            if (r != vp.row) vp.showRow(r)
            if (target != null) vp.offsetFor(page, target).let { vp.moveTo(it.first, it.second) }
            return
        }
        val (x, y) = vp.offsetFor(page, target)
        heading(y - vp.oy)
        moving = true
        try {
            // Far jumps start close to the goal: gliding over hundreds of pages helps nobody.
            val far = vp.height * 2.5f
            if (abs(y - vp.oy) > far) vp.moveTo(vp.ox, y + if (y < vp.oy) vp.height * 0.6f else -vp.height * 0.6f)
            val fromX = vp.ox
            val fromY = vp.oy
            Animatable(0f).animateTo(1f, tween(260)) { vp.moveTo(fromX + (x - fromX) * value, fromY + (y - fromY) * value) }
        } finally {
            moving = false
        }
    }
}

private suspend fun PointerInputScope.scrollWheel(vp: Viewport, moved: () -> Unit) = awaitPointerEventScope {
    while (true) {
        val e = awaitPointerEvent()
        if (e.type != PointerEventType.Scroll) continue
        val c = e.changes.first()
        val step = 64.dp.toPx()
        if (e.keyboardModifiers.isCtrlPressed) vp.zoomBy(if (c.scrollDelta.y < 0) 1.15f else 1 / 1.15f, c.position.x, c.position.y)
        else vp.panBy(-c.scrollDelta.x * step, -c.scrollDelta.y * step)
        moved()
        c.consume()
    }
}

// ---- Touch ------------------------------------------------------------------------------------

private class PageGestures(
    private val model: ReaderModel,
    private val motion: Motion,
    private val marker: MarkerPlace,
    private val onMarker: () -> Unit,
    private val onLive: (LiveMark?) -> Unit,
    private val onLink: (String) -> Unit,
    private val onTapEmpty: () -> Unit,
    private val onLongPress: () -> Unit,
) {
    private val vp = model.viewport

    suspend fun AwaitPointerEventScope.run() {
        val down = awaitFirstDown(requireUnconsumed = false)
        val wasMoving = motion.moving
        val speed = motion.speed
        motion.stop()
        motion.moving = true
        try {
            if (down.type == PointerType.Stylus) model.hasPen = true
            val handled = markerTouch(down, speed) || selectionHandle(down) || annotHandle(down) || drawing(down)
            if (!handled) panOrTap(down, wasMoving, speed)
        } finally {
            if (!motion.isAnimating) motion.moving = false
        }
    }

    /** On the button with the page number: up and down goes through the pages, sideways turns the page as anywhere. */
    private suspend fun AwaitPointerEventScope.markerTouch(down: PointerInputChange, speed: Float): Boolean {
        if (!marker.contains(down.position, MARKER_REACH.toPx())) return false
        val slop = viewConfiguration.touchSlop
        val tracker = VelocityTracker().apply { addPointerInputChange(down) }
        val last = model.pageCount - 1
        val start = marker.track * model.currentPage / last.coerceAtLeast(1)
        var drags = false
        while (true) {
            val e = awaitPointerEvent()
            if (!drags && e.changes.count { it.pressed } > 1) {
                transform(e)
                return true
            }
            val c = e.changes.firstOrNull { it.id == down.id } ?: return true
            if (c.isTakenAway) return true
            tracker.addPointerInputChange(c)
            c.consume()
            val moved = c.position - down.position
            if (!c.pressed) {
                if (!drags) onMarker()
                return true
            }
            if (!drags && moved.getDistance() > slop) {
                if (abs(moved.x) > abs(moved.y)) {
                    move(down, tracker, moved, speed)
                    return true
                }
                drags = true
            }
            if (drags && marker.track > 0) {
                val page = ((start + moved.y) / marker.track * last).roundToInt().coerceIn(0, last)
                model.aloud.looksElsewhere = true
                if (page != model.currentPage) vp.restore(vp.position().copy(page = page, fraction = 0f))
            }
        }
    }

    // Moves the ends of a text selection.
    private suspend fun AwaitPointerEventScope.selectionHandle(down: PointerInputChange): Boolean {
        val s = model.letters.selection ?: return false
        val box = vp.visibleBoxes().firstOrNull { it.page == s.page } ?: return false
        val (startAt, endAt) = handlePoints(vp, box, s.quads)
        val knob = HANDLE.toPx()
        val dStart = down.position.distanceTo(startAt + Offset(-knob * 0.7f, knob))
        val dEnd = down.position.distanceTo(endAt + Offset(knob * 0.7f, knob))
        if (minOf(dStart, dEnd) > HANDLE_REACH.toPx()) return false
        // Beside the handle the next word may be meant: that one is selected when the finger stays, and the handle moves with the finger.
        if (minOf(dStart, dEnd) > knob * 1.6f) when (touch(down)) {
            Touch.LIFTED -> return true.also { tapped(down) }
            Touch.GONE -> return true
            Touch.HELD -> if (longPress(down)) return true
            Touch.MOVED -> Unit
        }
        val movesEnd = dEnd <= dStart
        // What is moved is the middle of the letter above the handle, as far from the finger as it was.
        val letter = if (movesEnd) s.quads.last().let { vp.toScreen(box, middle(it.ur, it.lr)) } else s.quads.first().let { vp.toScreen(box, middle(it.ul, it.ll)) }
        val grip = Offset(letter.x, letter.y) - down.position
        drag(down) { c ->
            model.letters.moveSelection(s.page, if (movesEnd) s.range.first else s.range.last, vp.toPage(box, c.position.x + grip.x, c.position.y + grip.y))
        }
        zoom()
        return true
    }

    private enum class Touch { LIFTED, MOVED, HELD, GONE }

    /** Waits until it is known what the finger that came [down] does. */
    private suspend fun AwaitPointerEventScope.touch(down: PointerInputChange): Touch {
        var deadline = currentTime() + viewConfiguration.longPressTimeoutMillis
        var waited = false
        while (true) {
            val e = try {
                withTimeout((deadline - currentTime()).coerceAtLeast(1)) { awaitPointerEvent() }
            } catch (_: PointerEventTimeoutCancellationException) {
                if (waited) return Touch.HELD
                // See panOrTap.
                waited = true
                deadline = currentTime() + BUSY
                continue
            }
            if (e.changes.count { it.pressed } > 1) return Touch.MOVED
            val c = e.changes.firstOrNull { it.id == down.id }
            when {
                c == null || c.isTakenAway -> return Touch.GONE
                !c.pressed -> return Touch.LIFTED
                (c.position - down.position).getDistance() > viewConfiguration.touchSlop -> return Touch.MOVED
            }
        }
    }

    // Moves or resizes the selected annotation. It can be carried to any page: at the edges of the screen the pages move on.
    private suspend fun AwaitPointerEventScope.annotHandle(down: PointerInputChange): Boolean {
        val a = model.marks.selectedAnnot ?: return false
        if (!a.canMove || !model.canAnnotate) return false
        val box = vp.visibleBoxes().firstOrNull { it.page == a.id.page } ?: return false
        val r = vp.toScreen(box, a.rect)
        val reach = HANDLE_REACH.toPx()
        val corner = if (a.canResize) {
            corners(r).withIndex().minBy { down.position.distanceTo(it.value) }.takeIf { down.position.distanceTo(it.value) < reach }?.index
        } else {
            null
        }
        if (corner == null && !r.inset(-8.dp.toPx()).contains(PPoint(down.position.x, down.position.y))) return false
        val keepRatio = a.kind == AnnotKind.STAMP
        val middle = Offset(r.centerX, r.centerY) - down.position
        var finger = down.position
        var picture: MarkPicture? = null
        var goal: Pair<Int, PRect>? = null
        fun follow() {
            goal = if (corner == null) placeAt(finger + middle, a) else a.id.page to resized(a.rect, corner, (finger - down.position) / (vp.scale * box.factor), keepRatio)
            goal?.let { (page, rect) -> model.marks.carried = CarriedMark(page, rect, picture) }
        }
        val edges = Edges(down.position)
        var moved: Boolean? = null
        try {
            moved = drag(down) { c ->
                finger = c.position
                if (goal == null) {
                    model.marks.lift(a, vp.scale * box.factor) {
                        picture = it
                        // It can come when the mark lies in its new place already.
                        model.marks.carried?.let { now -> if (now.picture == null) model.marks.carried = CarriedMark(now.page, now.rect, it, now.revision) }
                    }
                    if (corner == null) motion.everyFrame { seconds -> if (edges.push(finger, seconds)) follow() }
                }
                follow()
            }
        } finally {
            motion.stop()
            if (moved != true) model.marks.carried = null
        }
        val (page, rect) = goal ?: (null to null)
        if (moved == true && page != null && rect != null) model.marks.moveSelected(page, rect)
        // A tap on the selected annotation deselects it.
        else if (moved == false) model.marks.deselect()
        zoom()
        return true
    }

    /** The page nearest to [middle] on the screen, and the place there for the mark [a]. */
    private fun placeAt(middle: Offset, a: AnnotInfo): Pair<Int, PRect>? {
        fun away(box: PageBox): Float {
            val r = vp.toScreen(box, box.crop)
            return hypot(maxOf(r.x0 - middle.x, middle.x - r.x1, 0f), maxOf(r.y0 - middle.y, middle.y - r.y1, 0f))
        }
        val box = vp.visibleBoxes().minByOrNull(::away) ?: return null
        // On a smaller page it has to become smaller too.
        val sheet = model.pageSizes.getOrNull(box.page) ?: box.crop
        val k = if (box.page == a.id.page) 1f else minOf(1f, sheet.width / max(a.rect.width, 1f), sheet.height / max(a.rect.height, 1f))
        val at = vp.toPage(box, middle.x, middle.y)
        val w = a.rect.width * k
        val h = a.rect.height * k
        val place = PRect(at.x - w / 2, at.y - h / 2, at.x + w / 2, at.y + h / 2)
        val room = listOf(box.crop, sheet).firstOrNull { w <= it.width && h <= it.height }
        return box.page to if (room != null) place.coerceInside(room) else place
    }

    /** Moves the pages on while a finger with a mark, first at [start], is held at an edge of the screen. */
    private inner class Edges(private val start: Offset) {
        private var free = false
        private var held = 0f

        /** Returns whether something moved. */
        fun push(finger: Offset, seconds: Float): Boolean {
            val zone = EDGE * motion.density.density
            // From -1 to 1. A mark that was at the edge to begin with moves nothing until the finger goes further there.
            fun pull(at: Float, from: Float, low: Float, high: Float): Float {
                val depth = if (at < low + zone) (low + zone - at) / zone else if (at > high - zone) (high - zone - at) / zone else return 0f
                val onward = (from - at) * depth > 0 && abs(from - at) > zone / 4
                return if (free || onward) depth.coerceIn(-1f, 1f) else 0f
            }
            val x = pull(finger.x, start.x, 0f, vp.width.toFloat()).let { if (vp.continuous || abs(it) > 0.3f) it else 0f }
            val y = pull(finger.y, start.y, vp.upper, vp.lower)
            if (finger.x in zone..vp.width - zone && finger.y in vp.upper + zone..vp.lower - zone) free = true
            if (x == 0f) held = 0f
            if (x == 0f && y == 0f) return false
            val step = EDGE_SPEED * motion.density.density * seconds
            val rest = vp.panBy(x * step, y * step)
            // Where nothing is left to the side, a sheet is turned.
            if (vp.continuous || x == 0f || abs(rest.x) < abs(x * step) / 2) return true
            held += seconds
            if (held < TURN_AFTER) return true
            held = 0f
            motion.neighbour(x)?.let(vp::showRow)
            return true
        }
    }

    private fun resized(r: PRect, corner: Int, d: Offset, keepRatio: Boolean): PRect {
        val min = 12f
        val left = corner == 0 || corner == 3
        val top = corner == 0 || corner == 1
        var w = max(min, r.width + if (left) -d.x else d.x)
        var h = max(min, r.height + if (top) -d.y else d.y)
        if (keepRatio) {
            val k = max(w / r.width, h / r.height)
            w = r.width * k
            h = r.height * k
        }
        val x0 = if (left) r.x1 - w else r.x0
        val y0 = if (top) r.y1 - h else r.y0
        return PRect(x0, y0, x0 + w, y0 + h)
    }

    /** Returns true when a drawing tool took the gesture. Two fingers still move the page. */
    private suspend fun AwaitPointerEventScope.drawing(down: PointerInputChange): Boolean {
        val tool = if (model.marks.erases) Tool.ERASER else model.marks.tool
        val draws = tool == Tool.INK || tool == Tool.ERASER || tool.marksText || tool.dragsShape
        if (!draws || model.hasPen && down.type == PointerType.Touch) return false
        val (box, start) = vp.pageAt(down.position.x, down.position.y) ?: return false
        val page = box.page
        val style = model.settings.style(tool)
        val points = arrayListOf(start)
        val minStep = 0.8f / (vp.scale * box.factor) * density
        val radius = (if (model.settings.eraseWhole) ERASER_RADIUS else model.settings.eraserSize.dp).toPx() / (vp.scale * box.factor)
        val eraser = if (tool == Tool.ERASER) Erasing(model, page, radius) else null
        var erased = 0
        val slop = viewConfiguration.touchSlop
        var far = false
        fun touch() = TextTouch(
            start, points.last(),
            // Further away from any text an area is blacked out. The other tools have nothing else to do than to look for text.
            if (tool == Tool.REDACT) BESIDE.toPx() / (vp.scale * box.factor) else Float.MAX_VALUE, STRAY.toPx() / (vp.scale * box.factor),
            // A pen is exact enough for a part of a word, and so is a finger when the page is enlarged.
            if (down.type == PointerType.Stylus) 0f else EXACT.toPx() / (vp.scale * box.factor),
        )

        while (true) {
            val e = awaitPointerEvent()
            if (e.changes.count { it.pressed } > 1) {
                onLive(null)
                model.letters.clearSelection()
                transform(e)
                return true
            }
            val c = e.changes.firstOrNull { it.id == down.id } ?: break
            if (c.isTakenAway) {
                onLive(null)
                model.letters.clearSelection()
                return true
            }
            if ((c.position - down.position).getDistance() > slop) far = true
            fun add(at: Offset) {
                val p = clip(vp.toPage(box, at.x, at.y), box.crop)
                when {
                    tool == Tool.INK || tool == Tool.ERASER -> if (points.last().distanceTo(p) >= minStep) {
                        points += p
                    }
                    points.size == 1 -> points += p
                    else -> points[1] = p
                }
            }
            c.historical.forEach { add(it.position) }
            add(c.position)
            c.consume()
            if (tool.marksText && far) model.letters.selectAlong(page, touch())
            // Two fingers that are about to zoom rub nothing out.
            if (eraser != null && (far || !c.pressed) && erased < points.size) {
                eraser.along(points.drop(erased))
                erased = points.size
            }
            if (!tool.marksText || tool == Tool.REDACT && far && model.letters.selection == null) {
                onLive(if (eraser != null) LiveMark(page, tool, AnnotStyle(width = radius * 2), points.takeLast(1)) else LiveMark(page, tool, style, points.toList()))
            }
            if (!c.pressed) break
        }
        when {
            tool == Tool.INK -> model.marks.addInk(page, if (points.size == 1) listOf(start, PPoint(start.x + 0.1f, start.y)) else points)
            tool == Tool.ERASER -> Unit
            tool.marksText -> if (far) model.marks.markText(page, touch()) else model.marks.markWord(page, start, WORD_REACH.toPx() / (vp.scale * box.factor))
            far -> model.marks.addShape(page, start, points.last())
        }
        onLive(null)
        return true
    }

    private suspend fun AwaitPointerEventScope.panOrTap(down: PointerInputChange, wasMoving: Boolean, speed: Float) {
        vp.pageAt(down.position.x, down.position.y)?.let { (box, _) -> model.letters.touched(box.page) }
        val slop = viewConfiguration.touchSlop
        val tracker = VelocityTracker().apply { addPointerInputChange(down) }
        var moved = Offset.Zero
        // Counted from when the touch is heard of: on a busy phone that can be late, and a swipe would be over before it began.
        val since = currentTime()
        var deadline = since + viewConfiguration.longPressTimeoutMillis
        var waited = false
        var held = false
        var room = slop
        // Until the finger moves it may still become a tap or a long press.
        while (true) {
            val e = if (held) awaitPointerEvent() else try {
                withTimeout((deadline - currentTime()).coerceAtLeast(1)) { awaitPointerEvent() }
            } catch (_: PointerEventTimeoutCancellationException) {
                if (!waited) {
                    // If the phone was busy the finger may have moved long ago, and that is only about to arrive.
                    waited = true
                    deadline = currentTime() + BUSY
                } else {
                    if (longPress(down)) return
                    // With nothing to select there, the finger can still move the page.
                    held = true
                    vp.pageAt(down.position.x, down.position.y)?.let { (box, _) -> model.letters.tellOfPicture(box.page) }
                }
                continue
            }
            if (e.changes.count { it.pressed } > 1) return transform(e)
            val c = e.changes.firstOrNull { it.id == down.id } ?: return
            tracker.addPointerInputChange(c)
            // A finger that has rested is about to select something. Pressing down it always moves a little, and that must not end it.
            val rests = !held && c.uptimeMillis - down.uptimeMillis > RESTS && currentTime() - since > RESTS
            room = if (rests && tracker.calculateVelocity().let { hypot(it.x, it.y) } < MIN_FLICK.toPx()) slop * 2 else slop
            moved = c.position - down.position
            if (!c.pressed) {
                // A touch that stops the scrolling is not meant as a tap.
                if (!wasMoving && !held && !c.isTakenAway) tapped(down)
                return
            }
            if (moved.getDistance() > room) break
        }
        move(down, tracker, moved, speed, room, maySelect = moved.getDistance() <= SLIP.toPx())
    }

    /**
     * Follows a finger that has begun to move the page.
     * @param maySelect whether it may only have slipped when it came down: if it rests then, it is on a word all the same
     */
    private suspend fun AwaitPointerEventScope.move(
        down: PointerInputChange, tracker: VelocityTracker, moved: Offset, speed: Float, room: Float = viewConfiguration.touchSlop, maySelect: Boolean = false,
    ) {
        // The way the finger went unnoticed is left out, or the page would start with a jump.
        pan(moved * (1 - room / moved.getDistance()), down.position.y)
        var rest = down.position + moved
        var deadline = currentTime() + viewConfiguration.longPressTimeoutMillis
        var waited = false
        var slips = maySelect
        while (true) {
            val e = if (!slips) awaitPointerEvent() else try {
                withTimeout((deadline - currentTime()).coerceAtLeast(1)) { awaitPointerEvent() }
            } catch (_: PointerEventTimeoutCancellationException) {
                if (!waited) {
                    // Drawing the next page can keep a slow phone busy for longer than that, while the finger went on.
                    waited = true
                    deadline = currentTime() + BUSY
                    continue
                }
                slips = false
                vp.swipe = 0f
                if (longPress(down, rest)) return
                continue
            }
            if (e.changes.count { it.pressed } > 1) {
                vp.swipe = 0f
                return transform(e)
            }
            val c = e.changes.firstOrNull { it.id == down.id } ?: break
            if (c.isTakenAway) {
                if (vp.swipe != 0f) motion.finishSwipe(0f, mayTurn = false)
                return
            }
            tracker.addPointerInputChange(c)
            if (!c.pressed) break
            if ((c.position - down.position).getDistance() > SLIP.toPx()) slips = false
            if ((c.position - rest).getDistance() > viewConfiguration.touchSlop / 2) {
                rest = c.position
                deadline = currentTime() + viewConfiguration.longPressTimeoutMillis
                waited = false
            }
            pan(c.positionChange(), c.position.y)
            c.consume()
        }
        val v = tracker.calculateVelocity()
        if (vp.swipe != 0f) return motion.finishSwipe(v.x)
        if (hypot(v.x, v.y) < MIN_FLICK.toPx() / 6) return
        // Repeated flicks in one direction get faster and faster, as everywhere on Android.
        val more = if (speed * v.y > 0 && abs(v.y) > MIN_FLICK.toPx()) speed else 0f
        motion.fling(v.x, (v.y + more).coerceIn(-MAX_SPEED.toPx(), MAX_SPEED.toPx()))
    }

    /** @param y height of the finger on the screen */
    private fun pan(d: Offset, y: Float) {
        motion.heading(d.y)
        model.aloud.looksElsewhere = true
        if (vp.continuous) {
            vp.panBy(d.x, d.y)
            return
        }
        vp.pull = ((y / vp.height - 0.5f) * 2.6f).coerceIn(-1f, 1f)
        if (vp.swipe != 0f) {
            // Before the first and after the last page there is only a little give.
            val next = vp.swipe + if (motion.neighbour(vp.swipe) != null) d.x else d.x * 0.3f
            vp.swipe = if (next * vp.swipe <= 0f) 0f else next
            return
        }
        val rest = vp.panBy(d.x, d.y)
        // Only a mostly sideways movement turns the page.
        if (abs(d.x) > abs(d.y) && rest.x != 0f) vp.swipe = if (motion.neighbour(rest.x) != null) rest.x else rest.x * 0.3f
    }

    private suspend fun AwaitPointerEventScope.transform(first: PointerEvent) {
        var e = first
        model.aloud.looksElsewhere = true
        while (e.changes.any { it.pressed }) {
            val zoom = e.calculateZoom()
            val pan = e.calculatePan()
            val c = e.calculateCentroid(useCurrent = true)
            if (c != Offset.Unspecified) {
                if (zoom != 1f) vp.zoomBy(zoom, c.x, c.y)
                vp.panBy(pan.x, pan.y)
            }
            e.changes.forEach { it.consume() }
            e = awaitPointerEvent()
        }
    }

    /** Selects the word at [on]. Returns false when there is nothing to select; the touch then goes on. */
    private suspend fun AwaitPointerEventScope.longPress(down: PointerInputChange, on: Offset = down.position): Boolean {
        val (box, at) = vp.pageAt(on.x, on.y) ?: return false
        if (!model.canCopy && !model.canAnnotate) return false
        val px = vp.scale * box.factor
        if (!model.letters.selectWord(box.page, at, HOLD_REACH.toPx() / px, onLongPress)) return false
        val now = currentEvent.changes.firstOrNull { it.id == down.id }?.position ?: on
        // Moving on without lifting extends the selection.
        var extends = false
        drag(down) { c ->
            if (!extends && (c.position - now).getDistance() < viewConfiguration.touchSlop) return@drag
            extends = true
            model.letters.extendSelection(box.page, vp.toPage(box, c.position.x, c.position.y), STRAY.toPx() / px)
        }
        zoom()
        return true
    }

    /** Two fingers zoom the page, whatever the first of them has held until now. */
    private suspend fun AwaitPointerEventScope.zoom() {
        if (currentEvent.changes.count { it.pressed } > 1) transform(currentEvent)
    }

    private suspend fun AwaitPointerEventScope.waitForUp() {
        while (awaitPointerEvent().changes.any { it.pressed }) Unit
    }

    /** Follows one finger until it lifts. Returns whether it moved noticeably, or null when the touch was taken away or a second finger came. */
    private suspend fun AwaitPointerEventScope.drag(down: PointerInputChange, onMove: AwaitPointerEventScope.(PointerInputChange) -> Unit): Boolean? {
        var moved = false
        while (true) {
            val e = awaitPointerEvent()
            if (e.changes.count { it.pressed } > 1) return null
            val c = e.changes.firstOrNull { it.id == down.id } ?: return moved
            if (c.isTakenAway) return null
            if (!moved && (c.position - down.position).getDistance() > viewConfiguration.touchSlop / 2) moved = true
            if (!c.pressed) return moved
            if (moved) onMove(c)
            c.consume()
        }
    }

    private suspend fun AwaitPointerEventScope.tapped(down: PointerInputChange) {
        val hit = vp.pageAt(down.position.x, down.position.y)
        val tool = model.marks.tool
        if (model.marks.erases) return
        if (tool != Tool.VIEW && hit != null) {
            val (box, at) = hit
            when (tool) {
                Tool.POLYGON -> model.marks.addPolygonPoint(box.page, at)
                Tool.NOTE, Tool.TEXT -> model.marks.newText = box.page to at
                Tool.STAMP -> model.marks.addStamp(box.page, at)
                Tool.EDIT_TEXT -> model.writing.editTextAt(box.page, at)
                else -> Unit
            }
            return
        }
        val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown(requireUnconsumed = false) }
        if (second != null && second.position.distanceTo(down.position) < 48.dp.toPx()) {
            // Whoever tries again at once and holds the finger wants the word, not another zoom.
            when (touch(second)) {
                Touch.LIFTED -> Unit
                Touch.GONE -> return
                Touch.HELD -> if (longPress(second)) return else waitForUp()
                Touch.MOVED -> waitForUp()
            }
            motion.toggleZoom(down.position.x, down.position.y)
            return
        }
        when {
            hit != null -> hit.let { (box, at) -> model.tap(box.page, at, TAP_REACH.toPx() / (vp.scale * box.factor), onLink, onTapEmpty) }
            model.letters.selection != null -> model.letters.clearSelection()
            else -> onTapEmpty()
        }
        // Another finger that came soon after, but elsewhere, begins something of its own.
        if (second != null) panOrTap(second, wasMoving = false, speed = 0f)
    }

    private fun clip(p: PPoint, r: PRect) = PPoint(p.x.coerceIn(r.x0, r.x1), p.y.coerceIn(r.y0, r.y1))
    private fun currentTime() = android.os.SystemClock.uptimeMillis()

    private companion object {
        /** How much longer to wait for movements that a busy phone still holds (ms). */
        const val BUSY = 64L
        val MARKER_REACH = 6.dp
        val HANDLE_REACH = 26.dp
        /** How far from a finger a word may be that it means. */
        val WORD_REACH = 20.dp
        /** The same for one that is held down, where nothing else can be meant. */
        val HOLD_REACH = 32.dp
        /** How far beside text a finger may begin to black it out. */
        val BESIDE = 12.dp
        /** How far a finger may leave its line of text without selecting others. */
        val STRAY = 6.dp
        /** Height of letters that a finger can hit one by one. */
        val EXACT = 28.dp
        /** After this time without moving a finger is taken for one that rests (ms). */
        const val RESTS = 150L
        /** So far a finger may slip and still select the word it comes to rest on. */
        val SLIP = 24.dp
        val TAP_REACH = 10.dp
        val ERASER_RADIUS = 10.dp
        /** Per second. */
        val MIN_FLICK = 300.dp
        val MAX_SPEED = 9000.dp
        /** Width of the edges where the pages move on under something that is carried (dp), and how fast at most (dp per second). */
        const val EDGE = 64f
        const val EDGE_SPEED = 900f
        /** Seconds at the side until the sheet is turned. */
        const val TURN_AFTER = 0.7f
    }
}

/** The system took the touch for itself, as for the gesture that goes back: the finger did not lift, and nothing was meant for the page. */
private val PointerInputChange.isTakenAway get() = !pressed && isConsumed

private fun Offset.distanceTo(o: Offset) = hypot(x - o.x, y - o.y)

private fun corners(r: PRect) = listOf(Offset(r.x0, r.y0), Offset(r.x1, r.y0), Offset(r.x1, r.y1), Offset(r.x0, r.y1))

private fun middle(a: PPoint, b: PPoint) = PPoint((a.x + b.x) / 2, (a.y + b.y) / 2)

private val HANDLE = 9.dp

/** Below the first and the last selected letter. */
private fun handlePoints(vp: Viewport, box: PageBox, quads: List<PQuad>): Pair<Offset, Offset> {
    val a = vp.toScreen(box, quads.first().ll)
    val b = vp.toScreen(box, quads.last().lr)
    return Offset(a.x, a.y) to Offset(b.x, b.y)
}

// ---- Drawing ----------------------------------------------------------------------------------

private inline fun DrawScope.translateBy(dx: Float, block: DrawScope.() -> Unit) {
    drawContext.transform.translate(dx, 0f)
    block()
    drawContext.transform.translate(-dx, 0f)
}

/** Draws only inside the given area, unless the caller has taken care of that. */
private inline fun DrawScope.within(cut: Boolean, x0: Float, y0: Float, x1: Float, y1: Float, block: DrawScope.() -> Unit) {
    if (cut) clipRect(x0, y0, x1, y1) { block() } else block()
}

private fun DrawScope.drawPaper(model: ReaderModel, colors: PageColors, box: PageBox, r: PRect, cut: Boolean = true) {
    val edge = 1.dp.toPx()
    // Whole pixels: edges stay equally sharp at every step, and cutting along them costs nothing.
    val x0 = r.x0.roundToInt().toFloat()
    val y0 = r.y0.roundToInt().toFloat()
    val x1 = r.x1.roundToInt().toFloat()
    val y1 = r.y1.roundToInt().toFloat()
    drawRect(colors.shadow, Offset(x0 - edge, y0 - edge), Size(x1 - x0 + 2 * edge, y1 - y0 + 3 * edge))
    drawRect(colors.paper, Offset(x0, y0), Size(x1 - x0, y1 - y0))
    fun image(b: PageBitmap) {
        val kx = r.width / box.crop.width
        val left = r.x0 + (b.area.x0 - box.crop.x0) * kx
        val top = r.y0 + (b.area.y0 - box.crop.y0) * kx
        val at = IntOffset(left.roundToInt(), top.roundToInt())
        val size = IntSize((b.image.width / b.scale * kx).roundToInt(), (b.image.height / b.scale * kx).roundToInt())
        drawImage(
            b.image, dstOffset = at, dstSize = size, colorFilter = colors.filter,
            filterQuality = if (size.width == b.image.width) FilterQuality.None else FilterQuality.Medium,
        )
    }
    within(cut, x0, y0, x1, y1) {
        val base = model.renderer.base[box.page]
        val isGood = base?.oled == colors.mode.isDark
        if (base != null) image(base)
        if (!isGood) {
            model.renderer.previewCount
            val full = model.pageSizes.getOrNull(box.page)
            val preview = model.renderer.cachedThumbnail(box.page)
            if (full != null && preview != null) {
                val k = r.width / box.crop.width
                drawImage(
                    preview, dstOffset = IntOffset((r.x0 - box.crop.x0 * k).roundToInt(), (r.y0 - box.crop.y0 * k).roundToInt()),
                    dstSize = IntSize((full.width * k).roundToInt(), (full.height * k).roundToInt()), colorFilter = colors.filter,
                )
            }
        }
        model.renderer.detail[box.page]?.takeIf { it.oled == colors.mode.isDark }?.let(::image)
    }
}

private fun DrawScope.drawPage(model: ReaderModel, colors: PageColors, box: PageBox, r: PRect, live: LiveMark?, cut: Boolean = true) {
    val vp = model.viewport
    drawPaper(model, colors, box, r, cut)
    val page = box.page
    fun at(p: PPoint) = vp.toScreen(box, p).let { Offset(it.x, it.y) }
    fun fill(q: PQuad, color: Color, blend: BlendMode = BlendMode.SrcOver) {
        val path = Path().apply {
            moveTo(at(q.ul).x, at(q.ul).y)
            lineTo(at(q.ur).x, at(q.ur).y)
            lineTo(at(q.lr).x, at(q.lr).y)
            lineTo(at(q.ll).x, at(q.ll).y)
            close()
        }
        drawPath(path, color, blendMode = blend)
    }
    val px = vp.scale * box.factor

    within(cut, r.x0, r.y0, r.x1, r.y1) {
        if (model.canFill && model.marks.tool == Tool.VIEW) {
            model.pageInfo[page]?.fields?.filter { !it.readOnly }?.forEach { f ->
                val b = vp.toScreen(box, f.rect)
                drawRoundRect(colors.field, Offset(b.x0, b.y0), Size(b.width, b.height), CornerRadius(2.dp.toPx()))
            }
        }
        model.finder.search.let { s ->
            if (s.hits.isNotEmpty()) for ((i, hit) in s.on(page)) hit.quads.forEach { fill(it, if (i == s.current) colors.currentHit else colors.hit, BlendMode.SrcOver) }
        }
        model.aloud.spoken?.takeIf { it.page == page && it.revision == model.revision(page) }?.let { s ->
            /** One shape for all lines, or they would be darker where they touch. */
            fun shape(quads: List<PQuad>) = Path().apply {
                for (q in quads) vp.toScreen(box, q.bounds.inset(-1.5f)).let { addRoundRect(RoundRect(it.x0, it.y0, it.x1, it.y1, CornerRadius(3.dp.toPx()))) }
            }
            drawPath(shape(s.sentence), colors.sentence)
            if (s.word.isNotEmpty()) drawPath(shape(s.word), colors.word)
        }
        for (m in model.marks.pending) if (m.page == page) drawMark(m.tool, m.style, m.points, m.quads, px, colors, ::at, ::fill)
        if (live != null && live.page == page) drawMark(live.tool, live.style, live.points, emptyList(), px, colors, ::at, ::fill)
        model.marks.polygon?.takeIf { it.first == page }?.second?.let { points ->
            drawMark(Tool.POLYGON, model.settings.style(Tool.POLYGON), points, emptyList(), px, colors, ::at, ::fill, closed = false)
            points.forEach { drawCircle(colors.accent, 5.dp.toPx(), at(it)) }
        }
        model.letters.selection?.takeIf { it.page == page }?.quads?.forEach { fill(it, colors.selection) }
        model.writing.textEdit?.takeIf { it.target.page == page }?.let { t ->
            val b = vp.toScreen(box, t.area.inset(-3f))
            drawRoundRect(colors.accent, Offset(b.x0, b.y0), Size(b.width, b.height), CornerRadius(3.dp.toPx()), Stroke(1.5.dp.toPx()))
        }
    }
    model.letters.selection?.takeIf { it.page == page && !model.marks.tool.marksText }?.let { s ->
        val (a, b) = handlePoints(vp, box, s.quads)
        drawHandle(a, -1, colors.accent)
        drawHandle(b, 1, colors.accent)
    }
    val carried = model.marks.carried
    if (carried != null && carried.page == page) carried.picture?.let { p ->
        val kx = if (p.rect.width > 0.01f) carried.rect.width / p.rect.width else 1f
        val ky = if (p.rect.height > 0.01f) carried.rect.height / p.rect.height else 1f
        val x = carried.rect.x0 + (p.area.x0 - p.rect.x0) * kx
        val y = carried.rect.y0 + (p.area.y0 - p.rect.y0) * ky
        val b = vp.toScreen(box, PRect(x, y, x + p.area.width * kx, y + p.area.height * ky))
        drawImage(
            p.image, dstOffset = IntOffset(b.x0.roundToInt(), b.y0.roundToInt()),
            dstSize = IntSize(b.width.roundToInt().coerceAtLeast(1), b.height.roundToInt().coerceAtLeast(1)), colorFilter = colors.filter,
        )
    }
    model.marks.selectedAnnot?.takeIf { (carried?.page ?: it.id.page) == page }?.let { drawSelected(it, vp.toScreen(box, carried?.rect ?: it.rect), colors) }
}

private fun DrawScope.drawHandle(tip: Offset, side: Int, color: Color) {
    val r = HANDLE.toPx()
    drawCircle(color, r, Offset(tip.x + side * r * 0.7f, tip.y + r))
    drawRect(color, Offset(if (side > 0) tip.x else tip.x - r * 0.7f, tip.y), Size(r * 0.7f, r))
}

private fun DrawScope.drawSelected(a: AnnotInfo, r: PRect, colors: PageColors) {
    val pad = 3.dp.toPx()
    val box = Rect(r.x0 - pad, r.y0 - pad, r.x1 + pad, r.y1 + pad)
    drawRect(
        colors.accent, box.topLeft, box.size,
        style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
    )
    if (a.canResize) corners(r).forEach {
        drawCircle(Color.White, 7.dp.toPx(), it)
        drawCircle(colors.accent, 5.dp.toPx(), it)
    }
}

/** Shows a mark the way the document will show it. */
private fun DrawScope.drawMark(
    tool: Tool, style: AnnotStyle, points: List<PPoint>, quads: List<PQuad>, px: Float, colors: PageColors,
    at: (PPoint) -> Offset, fill: (PQuad, Color, BlendMode) -> Unit, closed: Boolean = true,
) {
    val oled = colors.mode.isDark
    fun shown(rgb: Int, onBlack: (Int) -> Int) = Color((if (oled) onBlack(rgb) else rgb) or OPAQUE).copy(alpha = style.opacity)
    val color = shown(style.color) { if (tool == Tool.HIGHLIGHT) OledColors.area(it, isPaper = false) else OledColors.line(it) }
    val stroke = Stroke((style.width * px).coerceAtLeast(1f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val inside = style.fillColor?.let { rgb -> shown(rgb) { OledColors.area(it, isPaper = false) } }
    when (tool) {
        Tool.HIGHLIGHT -> quads.forEach { fill(it, color, if (oled) BlendMode.Screen else BlendMode.Multiply) }
        Tool.UNDERLINE, Tool.SQUIGGLY, Tool.STRIKEOUT -> quads.forEach { q ->
            val v = if (tool == Tool.STRIKEOUT) 0.55f else 0.95f
            fun on(top: PPoint, bottom: PPoint) = at(PPoint(top.x + (bottom.x - top.x) * v, top.y + (bottom.y - top.y) * v))
            drawLine(color, on(q.ul, q.ll), on(q.ur, q.lr), (1f * px).coerceAtLeast(1f))
        }
        Tool.REDACT -> {
            quads.forEach { fill(it, Color.Red.copy(alpha = 0.3f), BlendMode.SrcOver) }
            if (points.size == 2) box(at(points[0]), at(points[1])).let { drawRect(Color.Red, it.topLeft, it.size, style = Stroke(1.5.dp.toPx())) }
        }
        Tool.INK, Tool.POLYGON -> if (points.isNotEmpty()) {
            val path = Path()
            points.forEachIndexed { i, p -> at(p).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
            if (tool == Tool.POLYGON && closed) path.close()
            if (tool == Tool.POLYGON && closed && inside != null) drawPath(path, inside)
            drawPath(path, color, style = stroke)
        }
        Tool.ERASER -> {
            drawCircle(Color.Gray.copy(alpha = 0.2f), stroke.width / 2, at(points.last()))
            drawCircle(Color.Gray, stroke.width / 2, at(points.last()), style = Stroke(1.5.dp.toPx()))
        }
        Tool.LINE, Tool.ARROW -> if (points.size == 2) {
            if (tool == Tool.LINE) drawLine(color, at(points[0]), at(points[1]), stroke.width, StrokeCap.Round)
            else drawPath(Path().apply { arrow(points[0], points[1], style.width).map(at).forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }, color)
        }
        Tool.RECTANGLE, Tool.ELLIPSE -> if (points.size == 2) {
            val r = box(at(points[0]), at(points[1]))
            if (tool == Tool.RECTANGLE) {
                if (inside != null) drawRect(inside, r.topLeft, r.size)
                drawRect(color, r.topLeft, r.size, style = stroke)
            } else {
                if (inside != null) drawOval(inside, r.topLeft, r.size)
                drawOval(color, r.topLeft, r.size, style = stroke)
            }
        }
        Tool.AREA -> if (points.size == 2) {
            val r = box(at(points[0]), at(points[1]))
            drawRect(Color(0x336E4DFF), r.topLeft, r.size)
            drawRect(Color(0xFF6E4DFF), r.topLeft, r.size, style = Stroke(1.5.dp.toPx()))
        }
        else -> Unit
    }
}

private const val OPAQUE = 0xFF shl 24

private fun box(a: Offset, b: Offset) = Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
