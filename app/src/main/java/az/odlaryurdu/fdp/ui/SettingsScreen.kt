package az.odlaryurdu.fdp.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.BuildConfig
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.Screen
import az.odlaryurdu.fdp.data.ThemeMode
import az.odlaryurdu.fdp.data.Updates

const val SOURCE_URL = "https://github.com/OdlarYurdu/FDP"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: AppModel) {
    val s = app.settings
    var naming by rememberSaveable { mutableStateOf(false) }
    var theming by remember { mutableStateOf(false) }
    BackHandler { app.screen = Screen.HOME }
    Scaffold(topBar = {
        TopAppBar({ Text(stringResource(R.string.settings)) }, navigationIcon = { IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back) { app.screen = Screen.HOME } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            SheetSection(R.string.appearance)
            ActionRow(Icons.Rounded.DarkMode, stringResource(R.string.theme), stringResource(s.theme.label())) { theming = true }
            SwitchRow(R.string.dynamic_color, s.dynamicColor, { s.dynamicColor = it }, R.string.dynamic_color_hint)
            SheetSection(R.string.reading)
            SwitchRow(R.string.keep_screen_on, s.keepScreenOn, { s.keepScreenOn = it })
            SheetSection(R.string.panel_annotations)
            ActionRow(Icons.Rounded.Person, stringResource(R.string.author), s.author.ifBlank { stringResource(R.string.author_hint) }) { naming = true }
            SheetSection(R.string.about)
            SwitchRow(R.string.update_auto, s.checkUpdates, { s.checkUpdates = it }, R.string.update_auto_hint)
            ActionRow(Icons.Rounded.Update, stringResource(R.string.update_check), stringResource(if (app.updates.state == Updates.State.Checking) R.string.update_checking else R.string.update_source)) { app.updates.check(asked = true) }
            ActionRow(Icons.Rounded.Info, stringResource(R.string.about_app), BuildConfig.VERSION_NAME) { app.screen = Screen.ABOUT }
        }
    }
    if (naming) PromptDialog(stringResource(R.string.author), s.author, { naming = false }) {
        naming = false
        s.author = it.trim()
    }
    if (theming) Sheet({ theming = false }, stringResource(R.string.theme)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).selectableGroup(), Arrangement.spacedBy(10.dp)) {
            ThemeMode.entries.forEach { m -> ThemeCard(app, m, m == s.theme, Modifier.weight(1f)) { s.theme = m } }
        }
    }
}

/** The home screen in small, as it looks in one of the themes. */
@Composable
private fun ThemeCard(app: AppModel, theme: ThemeMode, on: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    val context = LocalContext.current
    val dynamic = app.settings.dynamicColor
    val looks = remember(theme, dynamic) {
        listOfNotNull(true.takeIf { theme != ThemeMode.LIGHT }, false.takeIf { theme == ThemeMode.LIGHT || theme == ThemeMode.SYSTEM }).map { dark -> schemeOf(context, app.settings, dark, theme) }
    }
    val scheme = MaterialTheme.colorScheme
    val frame by animateColorAsState(if (on) scheme.primary else scheme.outlineVariant, label = "frame")
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.clip(shape).selectable(on, role = Role.RadioButton, onClick = onSelect).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(0.62f).clip(shape).border(if (on) 2.5.dp else 1.dp, frame, shape)) {
            // What follows the system is dark on one side and light on the other.
            looks.forEachIndexed { i, look -> clipRect(left = size.width * i / looks.size, right = size.width * (i + 1) / looks.size) { smallHome(look) } }
        }
        Text(
            stringResource(theme.label()), Modifier.padding(top = 6.dp), if (on) scheme.primary else scheme.onSurface, style = MaterialTheme.typography.labelMedium,
            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 2,
        )
    }
}

private fun DrawScope.smallHome(look: ColorScheme) {
    val u = size.width / 20
    fun bar(color: Color, x: Float, y: Float, w: Float, h: Float, round: Float = 1f) = drawRoundRect(color, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(round * u))
    val card = if (look.isBlack) look.surfaceContainerHigh else look.surfaceContainer
    drawRect(look.surface)
    bar(look.onSurface, 2f, 3f, 6f, 1.6f)
    for (i in 0..2) {
        val y = 7f + i * 5f
        bar(card, 2f, y, 16f, 4.2f, 1.4f)
        bar(Color.White, 3f, y + 0.8f, 2f, 2.6f, 0.4f)
        bar(look.onSurfaceVariant, 6f, y + 1f, 9f, 0.8f, 0.4f)
        bar(look.primary, 6f, y + 2.6f, 5f, 0.6f, 0.3f)
    }
    bar(look.primaryContainer, 2f, size.height / u - 6.2f, 16f, 4.2f, 1.6f)
}

private fun ThemeMode.label() = when (this) {
    ThemeMode.SYSTEM -> R.string.theme_system
    ThemeMode.LIGHT -> R.string.theme_light
    ThemeMode.DARK -> R.string.theme_dark
    ThemeMode.OLED -> R.string.theme_oled
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(app: AppModel) {
    val context = LocalContext.current
    var notices by remember { mutableStateOf(false) }
    BackHandler { if (notices) notices = false else app.screen = Screen.SETTINGS }
    Scaffold(topBar = {
        TopAppBar({ Text(stringResource(if (notices) R.string.licenses else R.string.about_app)) }, navigationIcon = {
            IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back) { if (notices) notices = false else app.screen = Screen.SETTINGS }
        })
    }) { padding ->
        if (notices) {
            val parts = remember { context.assets.open("NOTICES.txt").bufferedReader().use { it.readText() }.split("\n\n") }
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(parts) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp) }
            }
            return@Scaffold
        }
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.ic_logo), null, Modifier.padding(top = 24.dp).size(96.dp))
            Text("FDP ${BuildConfig.VERSION_NAME}", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.about_text), Modifier.fillMaxWidth().padding(24.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            ActionRow(Icons.Rounded.Code, stringResource(R.string.source_code), SOURCE_URL) { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, SOURCE_URL.toUri())) } }
            ActionRow(Icons.Rounded.Gavel, stringResource(R.string.licenses), "AGPL-3.0") { notices = true }
        }
    }
}
