package az.odlaryurdu.fdp.ui

import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.reader.DocLayout
import az.odlaryurdu.fdp.word.Preview

/** A Word document or presentation that can be read already, while the tools for it are still being prepared. */
@Composable
fun PreviewScreen(app: AppModel, preview: Preview) {
    BackHandler(onBack = preview.cancel)
    val colors = pageColors(app.settings.colorMode, app.settings.comfort)
    val filter = app.settings.colorMode.matrix(app.settings.comfort)?.let { m -> Paint().apply { colorFilter = ColorMatrixColorFilter(m.values) } }
    Column(Modifier.fillMaxSize().background(colors.desk).testTag("preview")) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 3.dp) {
            Column(Modifier.statusBarsPadding()) {
                Row(Modifier.height(BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, onClick = preview.cancel)
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(preview.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.busy_pages), maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
            val page = preview.page
            // It stands where the reader will put it a moment later.
            if (page == null) preview.first?.let { first ->
                BoxWithConstraints { Image(first, null, Modifier.padding(top = maxWidth * (DocLayout.MARGIN / DocLayout.WIDTH)).fillMaxWidth(), contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter, colorFilter = app.settings.colorMode.filter(app.settings.comfort)) }
            } else key(page) {
                // Turning the phone makes the screen anew, and the same page comes back to it.
                AndroidView({ page.apply { (parent as? ViewGroup)?.removeView(this) } }, Modifier.fillMaxSize()) { it.setLayerType(if (filter == null) View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE, filter) }
            }
        }
    }
}
