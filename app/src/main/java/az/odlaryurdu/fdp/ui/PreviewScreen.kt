package az.odlaryurdu.fdp.ui

import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import az.odlaryurdu.fdp.AppModel
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.reader.DocLayout
import az.odlaryurdu.fdp.word.Preview

/** A Word document or presentation that can be read already, while the tools for it are still being prepared. */
@Composable
fun PreviewScreen(app: AppModel, preview: Preview) = MaterialTheme(readingScheme(app.settings)) {
    val colors = pageColors(app.settings.colorMode, app.settings.comfort)
    val filter = app.settings.colorMode.matrix(app.settings.comfort)?.let { m -> Paint().apply { colorFilter = ColorMatrixColorFilter(m.values) } }
    FirstScreen(preview.title, stringResource(R.string.busy_pages), isBusy = true, colors, preview.cancel, Modifier.testTag("preview")) {
        val page = preview.page
        // It stands where the reader will put it a moment later.
        val below = Modifier.statusBarsPadding().padding(top = BAR_HEIGHT)
        if (page == null) preview.first?.let { first ->
            Image(
                first, null, below.padding(maxWidth * (DocLayout.MARGIN / (DocLayout.WIDTH + 2 * DocLayout.MARGIN))).fillMaxWidth(), contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter,
                colorFilter = app.settings.colorMode.filter(app.settings.comfort),
            )
        } else key(page) {
            // Turning the phone makes the screen anew, and the same page comes back to it.
            AndroidView({ page.apply { (parent as? ViewGroup)?.removeView(this) } }, below.navigationBarsPadding().fillMaxSize()) {
                it.setLayerType(if (filter == null) View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE, filter)
            }
        }
    }
}
