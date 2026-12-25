package az.odlaryurdu.fdp.ui

import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.scan.Flaw
import kotlin.math.sin

@get:StringRes
val Flaw.title
    get() = when (this) {
        Flaw.NO_PAGE -> R.string.tip_no_page
        Flaw.BLURRED -> R.string.tip_blurred
        Flaw.DARK -> R.string.tip_dark
        Flaw.CUT -> R.string.tip_cut
        Flaw.SLANTED -> R.string.tip_slanted
        Flaw.FAR -> R.string.tip_far
    }

@get:StringRes
private val Flaw.how
    get() = when (this) {
        Flaw.NO_PAGE -> R.string.tip_no_page_how
        Flaw.BLURRED -> R.string.tip_blurred_how
        Flaw.DARK -> R.string.tip_dark_how
        Flaw.CUT -> R.string.tip_cut_how
        Flaw.SLANTED -> R.string.tip_slanted_how
        Flaw.FAR -> R.string.tip_far_how
    }

/** A small card that shows how the last photo could have been taken better. */
@Composable
fun ScanTip(flaw: Flaw, onRetake: () -> Unit, onOff: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.widthIn(max = 264.dp).testTag("scan-tip").semantics { liveRegion = LiveRegionMode.Polite }, RoundedCornerShape(20.dp), MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 12.dp, bottom = 4.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Lesson(flaw, Modifier.padding(top = 12.dp).size(84.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp, top = 12.dp)) { Text(stringResource(flaw.title), style = MaterialTheme.typography.titleSmall) }
                IconAction(Icons.Rounded.Close, R.string.close, onClick = onClose)
            }
            Text(stringResource(flaw.how), Modifier.padding(top = 8.dp, end = 12.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Column(Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(0.dp)) {
                FilledTonalButton(onRetake, Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.retake)) }
                TextButton(onOff, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.tips_off)) }
            }
        }
    }
}

/** First what went wrong, then how it is right, over and over. */
@Composable
private fun Lesson(flaw: Flaw, modifier: Modifier) {
    val time by rememberInfiniteTransition(label = "lesson").animateFloat(0f, 1f, infiniteRepeatable(tween(3200, easing = LinearEasing)), label = "time")
    val scheme = MaterialTheme.colorScheme
    Canvas(modifier.clip(RoundedCornerShape(14.dp)).background(scheme.surfaceContainerLowest)) { drawLesson(flaw, time, scheme.error, scheme.primary, scheme.onPrimary) }
}

private fun step(time: Float, from: Float, to: Float) = ((time - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

private fun DrawScope.drawLesson(flaw: Flaw, time: Float, wrong: Color, right: Color, onRight: Color) {
    val s = size.minDimension
    val good = step(time, 0.35f, 0.58f)
    val bad = 1 - good
    var at = center
    var scale = 1f
    var far = 1f
    when (flaw) {
        Flaw.NO_PAGE -> at += Offset(s * bad, 0f)
        Flaw.CUT -> at += Offset(s * 0.2f * bad, s * 0.38f * bad)
        Flaw.FAR -> scale = 1 - 0.6f * bad
        Flaw.SLANTED -> far = 1 - 0.55f * bad
        Flaw.BLURRED, Flaw.DARK -> Unit
    }
    if (flaw == Flaw.NO_PAGE) {
        // A cup, as seen from above.
        val cup = center - Offset(s * good, 0f)
        drawCircle(Color(0xFF9AA0AC), s * 0.2f, cup)
        drawCircle(Color(0xFF5B4636), s * 0.14f, cup)
        drawArc(Color(0xFF9AA0AC), -60f, 120f, false, cup + Offset(s * 0.1f, -s * 0.09f), Size(s * 0.2f, s * 0.18f), style = Stroke(s * 0.05f))
    }
    if (flaw == Flaw.BLURRED && bad > 0.02f) {
        val shake = s * 0.07f * sin(time * 90f) * bad
        for (i in -1..1) drawPage(at + Offset(shake + i * s * 0.05f * bad, i * s * 0.02f * bad), scale, far, 0.45f)
    } else drawPage(at, scale, far, 1f)
    if (flaw == Flaw.DARK) drawRect(Color.Black.copy(alpha = 0.74f * bad))

    // What the camera takes.
    val color = lerp(wrong, right, good)
    val x0 = s * 0.13f
    val y0 = s * 0.08f
    val arm = s * 0.14f
    for (sx in listOf(1f, -1f)) for (sy in listOf(1f, -1f)) {
        val corner = Offset(if (sx > 0) x0 else s - x0, if (sy > 0) y0 else s - y0)
        drawPath(
            Path().apply {
                moveTo(corner.x + sx * arm, corner.y)
                lineTo(corner.x, corner.y)
                lineTo(corner.x, corner.y + sy * arm)
            },
            color, style = Stroke(s * 0.035f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
    val done = step(time, 0.6f, 0.68f)
    if (done > 0f) {
        val c = Offset(s * 0.8f, s * 0.8f)
        drawCircle(right, s * 0.14f * done, c)
        drawPath(
            Path().apply {
                moveTo(c.x - s * 0.06f * done, c.y)
                lineTo(c.x - s * 0.015f * done, c.y + s * 0.045f * done)
                lineTo(c.x + s * 0.065f * done, c.y - s * 0.045f * done)
            },
            onRight, style = Stroke(s * 0.032f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** A sheet with some lines on it. [far] is the length of its upper edge as a share of the lower one. */
private fun DrawScope.drawPage(at: Offset, scale: Float, far: Float, alpha: Float) {
    val s = size.minDimension
    val w = s * 0.5f * scale
    val h = s * 0.66f * scale * (0.6f + 0.4f * far)
    fun p(u: Float, v: Float): Offset {
        val half = w / 2 * (far + (1 - far) * v)
        return Offset(at.x + (u * 2 - 1) * half, at.y + (v - 0.5f) * h)
    }
    drawPath(
        Path().apply {
            p(0f, 0f).let { moveTo(it.x, it.y) }
            listOf(p(1f, 0f), p(1f, 1f), p(0f, 1f)).forEach { lineTo(it.x, it.y) }
            close()
        },
        Color(0xFFF4F2FA).copy(alpha = alpha),
    )
    for (i in 0..4) drawLine(Color(0xFF6B6880).copy(alpha = alpha), p(0.14f, 0.16f + i * 0.16f), p(if (i == 4) 0.55f else 0.86f, 0.16f + i * 0.16f), s * 0.028f * scale, StrokeCap.Round)
}
