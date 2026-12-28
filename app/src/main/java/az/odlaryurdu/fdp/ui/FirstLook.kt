package az.odlaryurdu.fdp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.reader.ReaderModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A document that has just been opened, before anything can be done with it. All that belongs to reading takes a phone longer
 * to put up than the page itself, so the page is there first, where it is going to stay.
 * @param onSeen called when it is on the screen
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FirstLook(model: ReaderModel, onBack: () -> Unit, onSeen: () -> Unit) {
    LaunchedEffect(model) {
        // A page that takes long is waited for with everything else in place.
        withTimeoutOrNull(PATIENCE) { snapshotFlow { model.renderer.base.isNotEmpty() }.first { it } }
        repeat(2) { withFrameNanos { } }
        onSeen()
    }
    val colors = pageColors(model.settings.colorMode, model.settings.comfort)
    val density = LocalDensity.current
    FirstScreen(model.title, stringResource(R.string.page_of, model.currentPage + 1, model.pageCount), isBusy = false, colors, onBack, Modifier.testTag("first")) {
        val top = with(density) { WindowInsets.statusBarsIgnoringVisibility.getTop(this) + BAR_HEIGHT.toPx() }
        val bottom = with(density) { WindowInsets.navigationBarsIgnoringVisibility.getBottom(this) + BAR_HEIGHT.toPx() }
        StillPages(model, top, bottom, colors)
    }
}

/** What is seen of a document before one can read it: its pages, and a bar like the one that comes in its place. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FirstScreen(
    title: String, below: String, isBusy: Boolean, colors: PageColors, onBack: () -> Unit, modifier: Modifier = Modifier, pages: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    BackHandler(onBack = onBack)
    SystemBars(true, MaterialTheme.colorScheme.isDark)
    val sides = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
    BoxWithConstraints(modifier.fillMaxSize().background(colors.desk).windowInsetsPadding(sides)) {
        pages()
        Shade(Modifier.align(Alignment.TopCenter))
        Panel(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp).widthIn(max = 720.dp)) {
            Column {
                Row(Modifier.heightIn(min = PANEL_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = onBack)
                    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(below, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

private const val PATIENCE = 600L
