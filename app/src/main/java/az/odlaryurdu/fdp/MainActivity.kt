package az.odlaryurdu.fdp

import android.content.ComponentCallbacks2
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import az.odlaryurdu.fdp.data.Names
import az.odlaryurdu.fdp.reader.ReaderModel
import az.odlaryurdu.fdp.ui.AboutScreen
import az.odlaryurdu.fdp.ui.BAR_HEIGHT
import az.odlaryurdu.fdp.ui.FdpTheme
import az.odlaryurdu.fdp.ui.HomeScreen
import az.odlaryurdu.fdp.ui.PicturesScreen
import az.odlaryurdu.fdp.ui.PreviewScreen
import az.odlaryurdu.fdp.ui.ReaderScreen
import az.odlaryurdu.fdp.ui.ScanScreen
import az.odlaryurdu.fdp.ui.SettingsScreen
import az.odlaryurdu.fdp.ui.SlidesScreen
import az.odlaryurdu.fdp.ui.UpdateDialog
import az.odlaryurdu.fdp.ui.WordScreen
import az.odlaryurdu.fdp.ui.sideInsetsPadding
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    private val app: AppModel by viewModels()

    /** Asks for 90 or 120 frames a second where the screen can do that: some phones give 60 otherwise. */
    private fun smoothDisplay() {
        val screen = display ?: return
        val now = screen.mode
        val best = screen.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }.maxOfOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply { preferredRefreshRate = best }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        az.odlaryurdu.fdp.Steps.at("activity")
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        smoothDisplay()
        // After a rotation the document is still open; the intent must not open it again.
        app.begin(comesBack = savedInstanceState != null, scanning = savedInstanceState?.getBoolean(SCANNING) == true)
        if (savedInstanceState == null) handle(intent)
        // Started with a document, FDP shows that at once and not its list first, unless it takes too long.
        val patience = SystemClock.uptimeMillis() + 900
        splash.setKeepOnScreenCondition { (app.opening && app.preview?.isSeen != true || app.reader?.phase == ReaderModel.Phase.Loading) && SystemClock.uptimeMillis() < patience }
        // Nobody sees the list behind that, and putting it up takes time that the document needs.
        var isListWanted by mutableStateOf(savedInstanceState != null || !app.opening)
        setContent {
            // Android writes the time until then to its log ("Fully drawn"), where speed.sh and everyone else can read it.
            ReportDrawnWhen { app.isSeen }
            LaunchedEffect(Unit) {
                snapshotFlow { app.isSeen }.first { it }
                withFrameNanos { }
                app.settle()
            }
            LaunchedEffect(Unit) {
                withTimeoutOrNull(patience - SystemClock.uptimeMillis()) { snapshotFlow { app.opening }.first { !it } }
                isListWanted = true
            }
            LaunchedEffect(Unit) { az.odlaryurdu.fdp.Steps.at("composed"); androidx.compose.runtime.withFrameNanos { }; az.odlaryurdu.fdp.Steps.at("frame"); snapshotFlow { app.isSeen }.first { it }; az.odlaryurdu.fdp.Steps.at("seen") }
            FdpTheme(app.settings) {
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(Unit) {
                    while (true) {
                        val m = snapshotFlow { app.told.firstOrNull() }.filterNotNull().first()
                        snackbar.showSnackbar(getString(m.text, *m.args))
                        app.told.remove(m)
                    }
                }
                val scheme = MaterialTheme.colorScheme
                // Also seen beside the content in landscape, where it continues the bars.
                val background = if (app.screen == Screen.READER || app.screen == Screen.WORD || app.screen == Screen.SLIDES || app.screen == Screen.SCAN) scheme.surfaceContainer else scheme.surface
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = background) {
                    // The reader does this itself, because a presentation covers the whole screen.
                    // Every screen comes in softly. The editor is a view of its own, which does not like that.
                    val shown = remember(app.screen) { Animatable(if (app.screen == Screen.WORD || app.screen == Screen.SLIDES) 1f else 0f) }
                    LaunchedEffect(shown) { shown.animateTo(1f, tween(300, easing = LinearOutSlowInEasing)) }
                    // What opens comes nearer, and home is what one steps back to.
                    val from = if (app.screen == Screen.HOME) 1.04f else 0.94f
                    val soft = Modifier.graphicsLayer {
                        alpha = (shown.value * 1.6f).coerceAtMost(1f)
                        scaleX = from + (1f - from) * shown.value
                        scaleY = scaleX
                    }
                    Box(if (app.screen == Screen.READER) soft else soft.sideInsetsPadding()) {
                        when (app.screen) {
                            Screen.HOME -> if (isListWanted) HomeScreen(app)
                            Screen.READER -> app.reader?.let { key(it) { ReaderScreen(app, it) } }
                            Screen.WORD -> app.word?.let { key(it) { WordScreen(app, it) } }
                            Screen.SLIDES -> app.slides?.let { key(it) { SlidesScreen(app, it) } }
                            Screen.SETTINGS -> SettingsScreen(app)
                            Screen.ABOUT -> AboutScreen(app)
                            Screen.PICTURES -> PicturesScreen(app)
                            Screen.SCAN -> ScanScreen(app) { app.screen = Screen.HOME }
                        }
                        app.preview?.let { if (it.isSeen) PreviewScreen(app, it) }
                        if (app.recovered != null) RecoveryDialog(app) else UpdateDialog(app.updates)
                        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).imePadding().navigationBarsPadding().padding(bottom = BAR_HEIGHT + 8.dp))
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(SCANNING, app.screen == Screen.SCAN)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.type?.startsWith("image/") == true && (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE)) {
            val pictures = if (intent.action == Intent.ACTION_SEND) listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            else IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            return app.addPictures(pictures.filterNotNull().filter { isForeign(it, packageName) })
        }
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null && isForeign(uri, packageName)) app.open(uri, nameIn(intent))
    }

    /** Some apps tell the name of a document in the message that brings it, though not where it belongs. */
    private fun nameIn(intent: Intent): String? = runCatching {
        val extras = intent.extras
        (listOf(Intent.EXTRA_TITLE, Intent.EXTRA_SUBJECT, Intent.EXTRA_TEXT) + extras?.keySet().orEmpty()).asSequence()
            .mapNotNull { extras?.getCharSequence(it)?.toString() }.plus(intent.clipData?.description?.label?.toString().orEmpty())
            .map { it.trim().substringAfterLast('/') }.firstOrNull { it.length in 5..200 && '\n' !in it && Names.extension(it) != null && !Names.saysNothing(it) }
    }.getOrNull()

    override fun onStart() {
        super.onStart()
        app.updates.inFront = true
        // What was given up in the background is needed again.
        app.reader?.renderer?.refresh()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Merely leaving the screen is no reason: the user may be back in a moment.
        if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && level >= LITTLE_MEMORY) app.spareMemory()
    }

    override fun onResume() {
        super.onResume()
        app.updates.isActive = true
    }

    override fun onPause() {
        super.onPause()
        app.updates.isActive = false
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) app.updates.inFront = false
        if (!isChangingConfigurations) app.onBackground()
    }

    private companion object {
        const val SCANNING = "scanning"

        /** TRIM_MEMORY_RUNNING_LOW: from here on Android begins to end apps. Since Android 14 only apps in the background are told. */
        const val LITTLE_MEMORY = 10
    }
}

/**
 * Another app must not make this one open its own private files. Android takes "0@name" for "name",
 * so what comes before the @ does not count.
 */
internal fun isForeign(uri: Uri, packageName: String) =
    uri.scheme == "content" && uri.authority?.substringAfterLast('@').let { it != null && !it.startsWith(packageName) }

/** Offered on any screen: the app may have been started to open another document. */
@Composable
private fun RecoveryDialog(app: AppModel) {
    val r = app.recovered ?: return
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.recover_title)) },
        text = { Text(stringResource(R.string.recover_text, r.title)) },
        confirmButton = { TextButton(app::restoreRecovered) { Text(stringResource(R.string.recover)) } },
        dismissButton = { TextButton(app::discardRecovered) { Text(stringResource(R.string.discard), color = MaterialTheme.colorScheme.error) } },
    )
}
