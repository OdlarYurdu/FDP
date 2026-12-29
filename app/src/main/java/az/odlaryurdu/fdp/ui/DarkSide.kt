package az.odlaryurdu.fdp.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.AiCheck
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.reader.ReaderModel
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

private val GLOW = Color(0xFFFF2D55)
private val VIOLET = Color(0xFF8A5CFF)
private val DAWN = Color(0xFFFFC46B)

/** The name of the app. Ten quick taps on it open the hidden side, or close it again. */
@Composable
fun SecretTitle(settings: Settings, onTurn: (Boolean) -> Unit) {
    val haptics = LocalHapticFeedback.current
    var taps by remember { mutableIntStateOf(0) }
    var last by remember { mutableLongStateOf(0L) }
    val turned by rememberUpdatedState(onTurn)
    val style = if (settings.darkSide) MaterialTheme.typography.titleLarge.copy(brush = Brush.horizontalGradient(listOf(VIOLET, GLOW))) else MaterialTheme.typography.titleLarge
    Text(
        "FDP",
        Modifier.pointerInput(Unit) {
            detectTapGestures {
                val now = System.currentTimeMillis()
                taps = if (now - last < 1200) taps + 1 else 1
                last = now
                if (taps in 7..9) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (taps >= 10) {
                    taps = 0
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    settings.darkSide = !settings.darkSide
                    turned(settings.darkSide)
                }
            }
        },
        fontWeight = FontWeight.Bold, style = style,
    )
}

/** Says from below that one has changed sides: a glow and sparks rise, and the letters come one after the other. */
@Composable
fun SideChange(dark: Boolean, onEnd: () -> Unit) {
    var time by remember { mutableFloatStateOf(0f) }
    val ended by rememberUpdatedState(onEnd)
    // By the clock itself: a phone without animations would end it before anybody could read it.
    LaunchedEffect(dark) {
        val from = withFrameNanos { it }
        while (time < LENGTH) withFrameNanos { time = (it - from) / 1e6f }
        ended()
    }
    // Android lays a pale veil below the three buttons, which would cut the night off above them.
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val veil = window?.isNavigationBarContrastEnforced == true
        val wasLight = bars?.isAppearanceLightNavigationBars == true
        window?.isNavigationBarContrastEnforced = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            window?.isNavigationBarContrastEnforced = veil
            bars?.isAppearanceLightNavigationBars = wasLight
        }
    }
    val words = stringResource(if (dark) R.string.dark_side else R.string.light_side)
    val sparks = remember { List(70) { Spark(Random.nextFloat(), Random.nextFloat(), 0.5f + Random.nextFloat(), 1f + Random.nextFloat() * 2.5f) } }
    val low = if (dark) GLOW else DAWN
    val high = if (dark) VIOLET else Color.White
    fun here() = FastOutSlowInEasing.transform((time / 600).coerceIn(0f, 1f)) * FastOutSlowInEasing.transform(((LENGTH - time) / 700).coerceIn(0f, 1f))
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { if (time > SURELY_SEEN) ended() } }) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = here() }) {
            val t = time / 1000
            drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.35f), 0.45f to Color.Black.copy(alpha = 0.75f), 1f to Color.Black))
            // The glow breathes.
            val r = size.width * (0.85f + 0.06f * sin(t * 3f))
            drawCircle(Brush.radialGradient(listOf(low.copy(alpha = 0.55f), high.copy(alpha = 0.2f), Color.Transparent), Offset(size.width / 2, size.height * 1.02f), r), r, Offset(size.width / 2, size.height * 1.02f))
            for (s in sparks) {
                val up = (s.start + t * 0.16f * s.speed) % 1f
                val x = s.x + 0.02f * sin((t * s.speed + s.start * 6) * 2f)
                drawCircle(if (s.speed > 1) low else high, s.size.dp.toPx() * (1 - up * 0.6f), Offset(x * size.width, size.height * (1 - up * 0.75f)), alpha = (1 - up) * 0.9f)
            }
        }
        FlowRow(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 110.dp).clearAndSetSemantics { contentDescription = words; liveRegion = LiveRegionMode.Polite },
            Arrangement.Center,
        ) {
            var at = 0
            for (word in words.split(' ')) Row(Modifier.padding(horizontal = 6.dp)) {
                for (c in word) {
                    val i = at++
                    Text(
                        "$c",
                        Modifier.graphicsLayer {
                            val p = ((time - 350 - i * 55) / 480).coerceIn(0f, 1f)
                            // A little too far, and back.
                            val rise = 1 - p
                            translationY = rise * rise * 90.dp.toPx() - sin(p * PI).toFloat() * 10.dp.toPx()
                            rotationZ = rise * if (i % 2 == 0) -24f else 24f
                            // Like a lamp that is about to go out.
                            val flicker = if (dark && p == 1f && sin(time / 90f + i * 1.7f) > 0.96f) 0.35f else 1f
                            alpha = p * flicker * here()
                        },
                        style = MaterialTheme.typography.headlineMedium.copy(brush = Brush.verticalGradient(listOf(Color.White, low)), fontWeight = FontWeight.Black, fontSize = 32.sp, letterSpacing = 1.sp, shadow = Shadow(low, blurRadius = 28f)),
                    )
                }
            }
        }
    }
}

private class Spark(val x: Float, val start: Float, val speed: Float, val size: Float)
private const val LENGTH = 4200f
/** Whoever taps fast taps more than ten times, and that must not end it before it is seen. */
private const val SURELY_SEEN = 1500f

/** Tells, for fun, whether an AI has made the document. */
@Composable
fun AiCheckSheet(model: ReaderModel, onDismiss: () -> Unit) {
    val result by produceState<AiCheck.Result?>(null, model) { value = model.checkAi() }
    val shown = remember { Animatable(0f) }
    var sweep by remember { mutableFloatStateOf(0f) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(model) {
        val from = withFrameNanos { it }
        // It looks for a moment even when it knows at once.
        while (result == null || sweep < 360) withFrameNanos { sweep = (it - from) / 1e6f * 0.4f }
        shown.animateTo(result!!.percent / 100f, tween(1100, easing = FastOutSlowInEasing))
        ready = true
    }
    Sheet(onDismiss, stringResource(R.string.ai_check)) {
        val r = result
        val scheme = MaterialTheme.colorScheme
        val level = r?.let { if (it.isThin) 4 else if (it.percent >= 75) 0 else if (it.percent >= 45) 1 else if (it.percent >= 20) 2 else 3 }
        val colour = when (level) { 0 -> GLOW; 1 -> Color(0xFFFF9F45); 3 -> Color(0xFF35C98B); else -> VIOLET }
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            Box(Modifier.padding(top = 8.dp).size(168.dp), Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val wide = 14.dp.toPx()
                    val place = Offset(wide / 2, wide / 2)
                    val size = Size(size.width - wide, size.height - wide)
                    drawArc(scheme.surfaceContainerHighest, 135f, 270f, false, place, size, style = Stroke(wide, cap = StrokeCap.Round))
                    if (shown.value > 0) drawArc(Brush.sweepGradient(listOf(VIOLET, colour, colour, VIOLET)), 135f, 270f * shown.value, false, place, size, style = Stroke(wide, cap = StrokeCap.Round))
                    else drawArc(VIOLET, sweep % 360 + 135, 60f, false, place, size, style = Stroke(wide, cap = StrokeCap.Round))
                }
                if (level != 4 && shown.value > 0) Text("${(shown.value * 100).toInt()}%", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                else Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(44.dp), VIOLET)
            }
            Text(
                stringResource(if (!ready) R.string.ai_looking else when (level) { 0 -> R.string.ai_yes; 1 -> R.string.ai_helped; 2 -> R.string.ai_unclear; 3 -> R.string.ai_no; else -> R.string.ai_thin }),
                Modifier.testTag("verdict"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            if (ready && r != null) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                for (f in r.found) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (f.share < 0) Icons.Rounded.Person else Icons.Rounded.AutoAwesome, null, Modifier.size(20.dp), if (f.share < 0) Color(0xFF35C98B) else colour)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(stringResource(f.sign.label), style = MaterialTheme.typography.bodyMedium)
                        if (f.detail.isNotBlank()) Text(f.detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
                if (r.found.isEmpty()) Text(stringResource(R.string.ai_nothing), Modifier.fillMaxWidth(), scheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.ai_note), Modifier.padding(vertical = 8.dp).alpha(if (ready) 1f else 0f), scheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val AiCheck.Sign.label
    get() = when (this) {
        AiCheck.Sign.LEFTOVER -> R.string.ai_leftover
        AiCheck.Sign.NAMED -> R.string.ai_named
        AiCheck.Sign.CHAT -> R.string.ai_chat
        AiCheck.Sign.PICTURE -> R.string.ai_picture
        AiCheck.Sign.CODE -> R.string.ai_code
        AiCheck.Sign.NAMES -> R.string.ai_names
        AiCheck.Sign.MARKDOWN -> R.string.ai_markdown
        AiCheck.Sign.HIDDEN -> R.string.ai_hidden
        AiCheck.Sign.DASHES -> R.string.ai_dashes
        AiCheck.Sign.PHRASES -> R.string.ai_phrases
        AiCheck.Sign.EVEN -> R.string.ai_even
        AiCheck.Sign.WORKED_ON -> R.string.ai_worked_on
    }
