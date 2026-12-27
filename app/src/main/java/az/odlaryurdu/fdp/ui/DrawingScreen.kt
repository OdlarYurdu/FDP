package az.odlaryurdu.fdp.ui

import android.graphics.Picture
import android.util.Log
import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.table.Box as Place
import az.odlaryurdu.fdp.table.Chart
import az.odlaryurdu.fdp.table.ChartDrawer
import az.odlaryurdu.fdp.table.Drawing
import az.odlaryurdu.fdp.table.NumberFormats
import az.odlaryurdu.fdp.table.SheetView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.min

/** What a chart or picture is called when it is talked about. */
@Composable
internal fun nameOf(d: Drawing): String {
    val kind = stringResource(if (d.parts.any { it.content is Chart }) R.string.chart else R.string.picture)
    return d.chart?.label?.ifBlank { null }?.replace('\n', ' ') ?: kind
}

/** One chart or picture of a sheet with the whole screen for itself. */
@Composable
internal fun DrawingScreen(v: SheetView, d: Drawing, fonts: GridFonts, scope: CoroutineScope, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = scheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal))) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = onClose)
                Text(nameOf(d), Modifier.weight(1f).padding(horizontal = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            }
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
            Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
                val chart = d.chart
                if (chart != null && chart.unknown == null) ChartView(chart, v.formats, fonts) else Zoomed(v, d, fonts, scope)
            }
        }
    }
}

/** A chart that is laid out for the room it has here. A finger on it reads its values. */
@Composable
internal fun ChartView(chart: Chart, formats: NumberFormats, fonts: GridFonts) {
    class Made(val picture: Picture, val drawer: ChartDrawer, val width: Float, val height: Float)
    val scheme = MaterialTheme.colorScheme
    val colours = remember(scheme) { GridColours.of(scheme) }
    var now by remember(chart) { mutableStateOf<ChartDrawer.Mark?>(null) }
    var made by remember(chart) { mutableStateOf<Made?>(null) }
    Column(Modifier.fillMaxSize().background(scheme.surfaceContainerLowest)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(8.dp), Alignment.Center) {
            // Neither a tower nor a ribbon, whatever the shape of the screen.
            val w = min(maxWidth.value, maxHeight.value * 2.4f).coerceAtLeast(1f)
            val h = min(maxHeight.value, maxWidth.value * 1.35f).coerceAtLeast(1f)
            LaunchedEffect(chart, w, h, colours, now) {
                made = withContext(Dispatchers.Default) {
                    val picture = Picture()
                    val drawer = ChartDrawer(CanvasPen(picture.beginRecording(ceil(w).toInt(), ceil(h).toInt()), fonts, 1f), chart, w, h, formats, colours.tones, now)
                    try { drawer.draw() } catch (e: Exception) { Log.w("FDP", "Cannot draw a chart", e) } finally { picture.endRecording() }
                    Made(picture, drawer, w, h)
                }
            }
            val name = chart.label.ifBlank { stringResource(R.string.chart) }
            Canvas(Modifier.size(w.dp, h.dp).clipToBounds().testTag("chart").semantics { contentDescription = name }.pointerInput(chart) {
                val reach = 48f
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun at(p: Offset) { made?.let { m -> ChartDrawer.touched(m.drawer.marks, p.x / density, p.y / density, reach)?.let { if (!it.isSame(now)) now = it } } }
                    at(down.position)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        at(change.position)
                        change.consume()
                        if (!change.pressed) break
                    }
                }
            }) {
                made?.let { m -> drawIntoCanvas {
                    val c = it.nativeCanvas
                    c.save()
                    c.scale(size.width / m.width, size.height / m.height)
                    c.drawPicture(m.picture)
                    c.restore()
                } }
            }
        }
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
        val mark = now
        val drawer = made?.drawer
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 8.dp).testTag("chart-value"), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            if (mark == null || drawer == null) {
                if (drawer == null || drawer.marks.isNotEmpty()) Text(stringResource(R.string.chart_hint), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            } else {
                val (series, place, value) = remember(mark) { drawer.say(mark) }
                drawer.colour(mark)?.let { Box(Modifier.size(12.dp).background(Color(it), CircleShape)) }
                Column(Modifier.weight(1f)) {
                    Text(place, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    if (series.isNotBlank()) Text(series, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                Text(value, fontWeight = FontWeight.SemiBold, maxLines = 1, style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

/** A picture that can be made larger with two fingers or two taps. */
@Composable
private fun Zoomed(v: SheetView, d: Drawing, fonts: GridFonts, scope: CoroutineScope) {
    val scheme = MaterialTheme.colorScheme
    val colours = remember(scheme) { GridColours.of(scheme) }
    val painter = remember(d) { DrawingPainter(fonts, scope) }
    val place = remember(d) { d.anchor.box(v.columns, v.rows).let { Place(0.0, 0.0, it.width.coerceAtLeast(1.0), it.height.coerceAtLeast(1.0)) } }
    val name = nameOf(d)
    val moves = rememberCoroutineScope()
    var zoom by remember(d) { mutableStateOf(1f) }
    var shift by remember(d) { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current.density

    /** A small picture is not blown up to the whole screen. */
    fun fit(room: IntSize) = min(min(room.width * 0.96f / place.width.toFloat(), room.height * 0.96f / place.height.toFloat()), 3f * density)
    fun held(to: Offset, room: IntSize): Offset {
        val x = ((place.width.toFloat() * fit(room) * zoom - room.width) / 2).coerceAtLeast(0f)
        val y = ((place.height.toFloat() * fit(room) * zoom - room.height) / 2).coerceAtLeast(0f)
        return Offset(to.x.coerceIn(-x, x), to.y.coerceIn(-y, y))
    }
    fun zoom(by: Float, at: Offset, room: IntSize) {
        val old = zoom
        zoom = (zoom * by).coerceIn(1f, 8f)
        val from = at - Offset(room.width / 2f, room.height / 2f)
        shift = held(from - (from - shift) * (zoom / old), room)
    }
    Canvas(
        Modifier.fillMaxSize().background(scheme.surfaceContainerLowest).clipToBounds().testTag("picture").semantics { contentDescription = name }
            .pointerInput(d) { detectTransformGestures { at, pan, by, _ -> zoom(by, at, size); shift = held(shift + pan, size) } }
            .pointerInput(d) {
                detectTapGestures(onDoubleTap = { at ->
                    val to = if (zoom > 1.2f) 1f else 3f
                    moves.launch { animate(zoom, to) { z, _ -> zoom(z / zoom, at, size) } }
                })
            },
    ) {
        val scale = fit(IntSize(size.width.toInt(), size.height.toInt())) * zoom
        val x = (size.width - place.width.toFloat() * scale) / 2 + shift.x
        val y = (size.height - place.height.toFloat() * scale) / 2 + shift.y
        drawIntoCanvas { painter.draw(it.nativeCanvas, d, v.formats, colours, x, y, place, scale) }
    }
}
