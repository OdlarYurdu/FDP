package az.odlaryurdu.fdp.ui

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.data.ThemeMode
import az.odlaryurdu.fdp.reader.ColorMode

private val Light = lightColorScheme(
    primary = Color(0xFF5A3DE0), onPrimary = Color.White, primaryContainer = Color(0xFFE5DEFF), onPrimaryContainer = Color(0xFF1A0063),
    secondary = Color(0xFF5D5A78), onSecondary = Color.White, secondaryContainer = Color(0xFFE3DFFF), onSecondaryContainer = Color(0xFF1A1832),
    tertiary = Color(0xFF9A2DB5), onTertiary = Color.White, tertiaryContainer = Color(0xFFFAD7FF), onTertiaryContainer = Color(0xFF330043),
    error = Color(0xFFBA1A1A), onError = Color.White, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFAF8FF), onBackground = Color(0xFF1B1B21), surface = Color(0xFFFAF8FF), onSurface = Color(0xFF1B1B21),
    surfaceVariant = Color(0xFFE4E1EC), onSurfaceVariant = Color(0xFF47464F), outline = Color(0xFF777680), outlineVariant = Color(0xFFC8C5D0),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF4F2FA), surfaceContainer = Color(0xFFEFECF5),
    surfaceContainerHigh = Color(0xFFE9E7EF), surfaceContainerHighest = Color(0xFFE3E1E9),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFBFB2FF), onPrimary = Color(0xFF2B0B96), primaryContainer = Color(0xFF4527C4), onPrimaryContainer = Color(0xFFE5DEFF),
    secondary = Color(0xFFC6C2E4), onSecondary = Color(0xFF2F2D48), secondaryContainer = Color(0xFF454360), onSecondaryContainer = Color(0xFFE3DFFF),
    tertiary = Color(0xFFF0B0FF), onTertiary = Color(0xFF53006B), tertiaryContainer = Color(0xFF771394), onTertiaryContainer = Color(0xFFFAD7FF),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF131318), onBackground = Color(0xFFE4E1E9), surface = Color(0xFF131318), onSurface = Color(0xFFE4E1E9),
    surfaceVariant = Color(0xFF47464F), onSurfaceVariant = Color(0xFFC8C5D0), outline = Color(0xFF928F9A), outlineVariant = Color(0xFF47464F),
    surfaceContainerLowest = Color(0xFF0E0E13), surfaceContainerLow = Color(0xFF1B1B21), surfaceContainer = Color(0xFF1F1F25),
    surfaceContainerHigh = Color(0xFF2A292F), surfaceContainerHighest = Color(0xFF35343A),
)

private fun ColorScheme.onBlack() = copy(
    background = Color.Black, surface = Color.Black, surfaceDim = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainer = Color.Black,
    surfaceContainerLow = Color(0xFF0C0B10), surfaceContainerHigh = Color(0xFF18171E), surfaceContainerHighest = Color(0xFF23212B),
)

val ColorScheme.isBlack get() = surface == Color.Black

val ColorScheme.isDark get() = surface.luminance() < 0.4f

fun schemeOf(context: Context, settings: Settings, dark: Boolean, theme: ThemeMode = settings.theme): ColorScheme = when {
    settings.dynamicColor -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    dark -> Dark
    else -> Light
}.let { if (theme == ThemeMode.OLED) it.onBlack() else it }

@Composable
fun FdpTheme(settings: Settings, content: @Composable () -> Unit) {
    val dark = when (settings.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.OLED -> true
    }
    val context = LocalContext.current
    val scheme = remember(context, settings.theme, settings.dynamicColor, dark) { schemeOf(context, settings, dark) }
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(scheme, content = content)
}

/** The same colours in the light of the eye comfort mode, so that bars and sheets give no more blue light than the page. */
fun ColorScheme.warmed(comfort: Float): ColorScheme {
    val light = ColorMode.warmth(comfort)
    fun Color.warm() = Color(red * light.red, green * light.green, blue * light.blue, alpha)
    return copy(
        primary = primary.warm(), onPrimary = onPrimary.warm(), primaryContainer = primaryContainer.warm(), onPrimaryContainer = onPrimaryContainer.warm(),
        secondary = secondary.warm(), onSecondary = onSecondary.warm(), secondaryContainer = secondaryContainer.warm(), onSecondaryContainer = onSecondaryContainer.warm(),
        tertiary = tertiary.warm(), onTertiary = onTertiary.warm(), tertiaryContainer = tertiaryContainer.warm(), onTertiaryContainer = onTertiaryContainer.warm(),
        background = background.warm(), onBackground = onBackground.warm(), surface = surface.warm(), onSurface = onSurface.warm(),
        surfaceVariant = surfaceVariant.warm(), onSurfaceVariant = onSurfaceVariant.warm(), inverseSurface = inverseSurface.warm(), inverseOnSurface = inverseOnSurface.warm(),
        outline = outline.warm(), outlineVariant = outlineVariant.warm(), surfaceBright = surfaceBright.warm(), surfaceDim = surfaceDim.warm(),
        surfaceContainerLowest = surfaceContainerLowest.warm(), surfaceContainerLow = surfaceContainerLow.warm(), surfaceContainer = surfaceContainer.warm(),
        surfaceContainerHigh = surfaceContainerHigh.warm(), surfaceContainerHighest = surfaceContainerHighest.warm(),
        // Red hardly stands out from yellow, so it gets darker, and in dark colours lighter.
        error = lerp(error, onErrorContainer, comfort).warm(),
    )
}

/** The colours around a page: warm next to a warm one, and dark next to a dark one, where white bars would dazzle. */
@Composable
fun readingScheme(settings: Settings): ColorScheme {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val mode = settings.colorMode
    val comfort = if (mode == ColorMode.COMFORT) settings.comfort else 0f
    return remember(scheme, mode, comfort) {
        if (mode == ColorMode.COMFORT) scheme.warmed(comfort) else if (mode.isDark) (if (scheme.isDark) scheme else schemeOf(context, settings, dark = true)).onBlack() else scheme
    }
}

/** Colours of the page area. */
class PageColors(
    val mode: ColorMode, val paper: Color, val filter: ColorFilter?, val desk: Color, val shadow: Color, val accent: Color,
    val selection: Color, val hit: Color, val currentHit: Color, val field: Color,
    /** What is read aloud, and the word in it. */
    val sentence: Color, val word: Color,
)

@Composable
fun pageColors(mode: ColorMode, comfort: Float): PageColors {
    val scheme = MaterialTheme.colorScheme
    return remember(mode, comfort, scheme) {
        PageColors(
            mode = mode,
            paper = mode.paper(comfort),
            filter = mode.filter(comfort),
            desk = if (mode.isDark || scheme.isBlack) Color.Black else scheme.surfaceContainerHighest,
            shadow = if (mode.isDark) Color(0xFF2B2E33) else Color(0x26000000),
            accent = if (mode.isDark) Color(0xFFB3A4FF) else Color(0xFF6A46F0),
            selection = Color(0x556E4DFF),
            hit = Color(0x66FFD600),
            currentHit = Color(0x99FF8F00),
            field = Color(0x226E4DFF),
            sentence = if (mode.isDark) Color(0x666E4DFF) else Color(0x336E4DFF),
            word = if (mode.isDark) Color(0x998F75FF) else Color(0x666E4DFF),
        )
    }
}
