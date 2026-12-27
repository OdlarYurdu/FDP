package az.odlaryurdu.fdp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import az.odlaryurdu.fdp.R
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.hypot

private class InkPoint(val x: Float, val y: Float, val width: Float)

private val INKS = listOf(Color(0xFF0D2B6B) to R.string.color_blue, Color(0xFF111111) to R.string.color_black, Color(0xFF9B1C1C) to R.string.color_red)

/** The strokes one after the other, each with the number of its points before them. */
private val STROKES = Saver<SnapshotStateList<List<InkPoint>>, FloatArray>(
    { all -> all.flatMap { s -> listOf(s.size.toFloat()) + s.flatMap { listOf(it.x, it.y, it.width) } }.toFloatArray() },
    { n ->
        mutableStateListOf<List<InkPoint>>().apply {
            var i = 0
            while (i < n.size) {
                val first = i + 1
                val size = n[i].toInt()
                add(List(size) { InkPoint(n[first + it * 3], n[first + it * 3 + 1], n[first + it * 3 + 2]) })
                i = first + size * 3
            }
        }
    },
)

/** Draw a signature, or take the one drawn last time. It stays in the app's private storage. */
@Composable
fun SignatureSheet(onDismiss: () -> Unit, onDone: (ByteArray) -> Unit) = Sheet(onDismiss, stringResource(R.string.signature)) {
    val context = LocalContext.current
    val store = remember { File(context.filesDir, "signature.png") }
    var saved by remember { mutableStateOf(store.takeIf { it.exists() }?.readBytes()) }
    // Who turns the phone wants more space for the signature, and not to begin again.
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    val ink = INKS[chosen].first
    val strokes = rememberSaveable(saver = STROKES) { mutableStateListOf() }

    saved?.let { png ->
        SheetSection(R.string.signature_saved)
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            val image = remember(png) { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() }
            Box(
                Modifier.weight(1f).height(84.dp).clip(RoundedCornerShape(12.dp)).background(Color.White)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).clickable { onDone(png) }.padding(8.dp),
                Alignment.Center,
            ) { image?.let { Image(it, stringResource(R.string.signature_saved), contentScale = ContentScale.Fit) } }
            IconAction(Icons.Rounded.Delete, R.string.delete) { store.delete(); saved = null }
        }
    }
    SheetSection(R.string.signature_draw)
    Canvas(
        Modifier.padding(horizontal = 24.dp).fillMaxWidth().height(200.dp).clip(RoundedCornerShape(16.dp)).background(Color.White)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp)).testTag("signature-pad")
            .pointerInput(Unit) {
                val base = 2.6.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    var last = InkPoint(down.position.x, down.position.y, base)
                    var time = down.uptimeMillis
                    strokes += listOf(last)
                    val index = strokes.lastIndex
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        fun add(p: Offset, t: Long) {
                            // Another finger may have tapped "Clear" meanwhile.
                            val stroke = strokes.getOrNull(index) ?: return
                            val d = hypot(p.x - last.x, p.y - last.y)
                            if (d < 1.5f) return
                            // Quick strokes get thinner, like with a real pen.
                            val speed = d / (t - time).coerceAtLeast(1) / density
                            val goal = base * (1.25f - 0.28f * speed).coerceIn(0.45f, 1.25f)
                            last = InkPoint(p.x, p.y, last.width * 0.75f + goal * 0.25f)
                            time = t
                            strokes[index] = stroke + last
                        }
                        c.historical.forEach { add(it.position, it.uptimeMillis) }
                        add(c.position, c.uptimeMillis)
                        if (!c.pressed) break
                    }
                }
            },
    ) {
        drawLine(Color(0x33000000), Offset(24.dp.toPx(), size.height * 0.78f), Offset(size.width - 24.dp.toPx(), size.height * 0.78f), 1.dp.toPx())
        strokes.forEach { s ->
            if (s.size == 1) drawCircle(ink, s[0].width, Offset(s[0].x, s[0].y))
            s.zipWithNext { a, b -> drawLine(ink, Offset(a.x, a.y), Offset(b.x, b.y), b.width, StrokeCap.Round) }
        }
    }
    Row(Modifier.fillMaxWidth().padding(24.dp, 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        INKS.forEachIndexed { i, (c, name) -> Dot(c, stringResource(name), i == chosen) { chosen = i } }
        Box(Modifier.weight(1f))
        TextButton({ strokes.clear() }, enabled = strokes.isNotEmpty()) { Text(stringResource(R.string.clear)) }
    }
    Button({
        val png = toPng(strokes, ink.toArgb())
        // Without room for it the signature is only not there the next time.
        runCatching { store.writeBytes(png) }.onFailure { store.delete() }
        onDone(png)
    }, Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 12.dp).heightIn(min = 48.dp), enabled = strokes.isNotEmpty()) { Text(stringResource(R.string.place)) }
}

/** The strokes on a transparent background, cropped, at three times the screen size for printing. */
private fun toPng(strokes: List<List<InkPoint>>, color: Int): ByteArray {
    val all = strokes.flatten()
    val pad = all.maxOf { it.width } + 2
    val x0 = all.minOf { it.x } - pad
    val y0 = all.minOf { it.y } - pad
    val w = all.maxOf { it.x } + pad - x0
    val h = all.maxOf { it.y } + pad - y0
    val k = minOf(3f, 2400f / maxOf(w, h))
    val bitmap = createBitmap((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1))
    val canvas = android.graphics.Canvas(bitmap)
    canvas.scale(k, k)
    canvas.translate(-x0, -y0)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeCap = Paint.Cap.ROUND
    }
    strokes.forEach { s ->
        if (s.size == 1) canvas.drawCircle(s[0].x, s[0].y, s[0].width, paint)
        s.zipWithNext { a, b ->
            paint.strokeWidth = b.width
            canvas.drawLine(a.x, a.y, b.x, b.y, paint)
        }
    }
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
}
