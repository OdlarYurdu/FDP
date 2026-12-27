package az.odlaryurdu.fdp.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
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
import androidx.core.net.toUri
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
                // All of it moves: held sideways there is no height for a part that moves by itself.
                Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                    val size = Formatter.formatShortFileSize(LocalContext.current, s.release.size)
                    Text(stringResource(R.string.update_text, s.release.version, BuildConfig.VERSION_NAME, size))
                    if (s.release.notes.isNotEmpty()) {
                        Text(s.release.notes, style = MaterialTheme.typography.bodySmall)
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
        Updates.State.Installing -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.update_installing)) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(updates::cancel) { Text(stringResource(R.string.cancel)) } },
        )
        Updates.State.Stopped -> {
            val context = LocalContext.current
            val samsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
            AlertDialog(
                onDismissRequest = updates::cancel,
                icon = { Icon(Icons.Rounded.Update, null) },
                title = { Text(stringResource(R.string.update_stopped)) },
                text = {
                    Text(
                        stringResource(if (samsung) R.string.update_stopped_samsung else R.string.update_stopped_text),
                        Modifier.verticalScroll(rememberScrollState()),
                    )
                },
                confirmButton = { Button({ updates.cancel(); openSettings(context, samsung) }) { Text(stringResource(R.string.update_open_settings)) } },
                dismissButton = { TextButton(updates::cancel) { Text(stringResource(R.string.close)) } },
            )
        }
        else -> Unit
    }
}

/** Opens the place where the installation can be allowed: Samsung's Auto Blocker is part of the security settings. */
private fun openSettings(context: Context, samsung: Boolean) {
    val place = if (samsung) Intent(Settings.ACTION_SECURITY_SETTINGS)
    else Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
    runCatching { context.startActivity(place) }.onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}
