package az.odlaryurdu.fdp.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import az.odlaryurdu.fdp.BuildConfig
import az.odlaryurdu.fdp.R
import az.odlaryurdu.fdp.data.Updates

/** Tells about a new version and shows how far its download is. */
@Composable
fun UpdateDialog(updates: Updates) {
    when (val s = updates.state) {
        is Updates.State.Offered -> AlertDialog(
            onDismissRequest = updates::postpone,
            icon = { Icon(Icons.Rounded.Update, null) },
            title = { Text(stringResource(R.string.update_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val size = Formatter.formatShortFileSize(LocalContext.current, s.release.size)
                    Text(stringResource(R.string.update_text, s.release.version, BuildConfig.VERSION_NAME, size))
                    if (s.release.notes.isNotEmpty()) {
                        Text(s.release.notes, Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { Button(updates::install) { Text(stringResource(R.string.update_now)) } },
            dismissButton = { TextButton(updates::postpone) { Text(stringResource(R.string.update_later)) } },
        )
        is Updates.State.Loading -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.update_loading, s.release.version)) },
            text = { LinearProgressIndicator({ s.progress }, Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(updates::cancel) { Text(stringResource(R.string.cancel)) } },
        )
        else -> Unit
    }
}
