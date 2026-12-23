package az.odlaryurdu.fdp.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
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
    var naming by remember { mutableStateOf(false) }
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
        ThemeMode.entries.forEach { m ->
            androidx.compose.material3.ListItem(
                headlineContent = { Text(stringResource(m.label())) },
                leadingContent = { androidx.compose.material3.RadioButton(m == s.theme, null) },
                modifier = Modifier.selectable(m == s.theme, role = Role.RadioButton) { s.theme = m; theming = false }.padding(horizontal = 8.dp),
                colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            )
        }
    }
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
