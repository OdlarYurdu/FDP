package az.odlaryurdu.fdp.ui

import android.app.Activity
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import az.odlaryurdu.fdp.data.Settings
import az.odlaryurdu.fdp.data.ThemeMode
import az.odlaryurdu.fdp.reader.ColorMode

private val Light = lightColorScheme(
    primary = Color(0xFF1F5FA8), onPrimary = Color.White, primaryContainer = Color(0xFFD5E3FF), onPrimaryContainer = Color(0xFF001B3C),
    secondary = Color(0xFF545F71), onSecondary = Color.White, secondaryContainer = Color(0xFFD8E3F8), onSecondaryContainer = Color(0xFF111C2B),
    tertiary = Color(0xFF8A5100), onTertiary = Color.White, tertiaryContainer = Color(0xFFFFDDB8), onTertiaryContainer = Color(0xFF2C1600),
    error = Color(0xFFBA1A1A), onError = Color.White, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF8F9FD), onBackground = Color(0xFF191C20), surface = Color(0xFFF8F9FD), onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFDFE2EB), onSurfaceVariant = Color(0xFF43474E), outline = Color(0xFF73777F), outlineVariant = Color(0xFFC3C6CF),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF2F3F8), surfaceContainer = Color(0xFFECEDF3),
    surfaceContainerHigh = Color(0xFFE6E8ED), surfaceContainerHighest = Color(0xFFE1E2E8),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA6C8FF), onPrimary = Color(0xFF003060), primaryContainer = Color(0xFF004787), onPrimaryContainer = Color(0xFFD5E3FF),
    secondary = Color(0xFFBCC7DB), onSecondary = Color(0xFF263141), secondaryContainer = Color(0xFF3C4758), onSecondaryContainer = Color(0xFFD8E3F8),
    tertiary = Color(0xFFFFB95F), onTertiary = Color(0xFF492900), tertiaryContainer = Color(0xFF693C00), onTertiaryContainer = Color(0xFFFFDDB8),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF111418), onBackground = Color(0xFFE1E2E8), surface = Color(0xFF111418), onSurface = Color(0xFFE1E2E8),
    surfaceVariant = Color(0xFF43474E), onSurfaceVariant = Color(0xFFC3C6CF), outline = Color(0xFF8D9199), outlineVariant = Color(0xFF43474E),
    surfaceContainerLowest = Color(0xFF0B0E13), surfaceContainerLow = Color(0xFF191C20), surfaceContainer = Color(0xFF1D2024),
    surfaceContainerHigh = Color(0xFF272A2F), surfaceContainerHighest = Color(0xFF32353A),
)

private fun ColorScheme.onBlack() = copy(
    background = Color.Black, surface = Color.Black, surfaceDim = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainer = Color.Black,
    surfaceContainerLow = Color(0xFF0B0C0E), surfaceContainerHigh = Color(0xFF17191C), surfaceContainerHighest = Color(0xFF212327),
)

val ColorScheme.isBlack get() = surface == Color.Black

@Composable
fun FdpTheme(settings: Settings, content: @Composable () -> Unit) {
    val dark = when (settings.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.OLED -> true
    }
    val context = LocalContext.current
    val scheme = when {
        settings.dynamicColor -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }.let { if (settings.theme == ThemeMode.OLED) it.onBlack() else it }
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

/** Colours of the page area. */
class PageColors(
    val mode: ColorMode, val desk: Color, val shadow: Color, val accent: Color,
    val selection: Color, val hit: Color, val currentHit: Color, val field: Color,
)

@Composable
fun pageColors(mode: ColorMode): PageColors {
    val scheme = MaterialTheme.colorScheme
    return remember(mode, scheme) {
        PageColors(
            mode = mode,
            desk = if (mode == ColorMode.BLACK || scheme.isBlack) Color.Black else if (mode.isDark) Color(0xFF08090B) else scheme.surfaceContainerHighest,
            shadow = if (mode.isDark) Color(0xFF2B2E33) else Color(0x26000000),
            accent = if (mode.isDark) Color(0xFF8AB4F8) else Color(0xFF1F6FD6),
            selection = Color(0x553D7EFF),
            hit = Color(0x66FFD600),
            currentHit = Color(0x99FF8F00),
            field = Color(0x223D7EFF),
        )
    }
}
