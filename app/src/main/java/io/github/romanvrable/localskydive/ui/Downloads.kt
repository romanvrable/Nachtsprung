package io.github.romanvrable.localskydive.ui

import android.Manifest
import android.net.ConnectivityManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.assistant.DownloadPhase
import io.github.romanvrable.localskydive.assistant.ModelDownloads
import io.github.romanvrable.localskydive.assistant.ModelKind

@Composable
internal fun SectionCard(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            content()
        }
    }
}

@Composable
internal fun rememberInstalled(kind: ModelKind): Boolean {
    val context = LocalContext.current
    val downloads by ModelDownloads.state.collectAsState()
    return remember(kind, downloads.getValue(kind).phase) { kind.isInstalled(context) }
}

/** One download: size, progress, time left and what to do when it stops. */
@Composable
internal fun DownloadRow(kind: ModelKind) {
    val context = LocalContext.current
    val downloads by ModelDownloads.state.collectAsState()
    val state = downloads.getValue(kind)
    val installed = rememberInstalled(kind)
    var confirmMetered by rememberSaveable { mutableStateOf(false) }
    var allowMetered by rememberSaveable { mutableStateOf(false) }

    // The download runs with or without the permission; it only hides the notification.
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { ModelDownloads.start(context, kind, allowMetered) }
    fun start(metered: Boolean) {
        allowMetered = metered
        if (Build.VERSION.SDK_INT >= 33) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ModelDownloads.start(context, kind, metered)
        }
    }

    Text(
        "${stringResource(kind.title)} · ${formatBytes(kind.totalBytes)}",
        style = MaterialTheme.typography.titleSmall,
    )
    if (installed) {
        Text(stringResource(R.string.download_installed))
        return
    }
    if (state.downloadedBytes > 0) {
        LinearProgressIndicator(
            progress = { state.downloadedBytes.toFloat() / kind.totalBytes },
            modifier = Modifier.fillMaxWidth(),
        )
        val percent = (state.downloadedBytes * 100 / kind.totalBytes).toInt()
        val eta = state.etaSeconds?.let { stringResource(R.string.download_eta, formatDuration(it)) }
        Text(
            listOfNotNull(
                stringResource(
                    R.string.download_amount,
                    formatBytes(state.downloadedBytes),
                    formatBytes(kind.totalBytes),
                    percent,
                ),
                eta,
            ).joinToString(" · "),
        )
    }
    if (state.message.isNotBlank()) {
        Text(
            state.message,
            color = if (state.phase == DownloadPhase.FAILED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
    if (state.active) {
        if (state.phase == DownloadPhase.QUEUED) Text(stringResource(R.string.download_waiting))
        OutlinedButton(onClick = { ModelDownloads.pause(context, kind) }) {
            Text(stringResource(R.string.download_pause))
        }
    } else {
        Button(
            onClick = {
                val network = context.getSystemService(ConnectivityManager::class.java)
                if (network.isActiveNetworkMetered) confirmMetered = true else start(false)
            },
        ) {
            Text(
                stringResource(
                    when (state.phase) {
                        DownloadPhase.PAUSED -> R.string.download_resume
                        DownloadPhase.FAILED -> R.string.download_retry
                        else -> R.string.download_start
                    },
                ),
            )
        }
    }
    if (confirmMetered) {
        AlertDialog(
            onDismissRequest = { confirmMetered = false },
            title = { Text(stringResource(R.string.metered_title)) },
            text = { Text(stringResource(R.string.metered_text, formatBytes(kind.totalBytes))) },
            confirmButton = {
                TextButton(onClick = { confirmMetered = false; start(true) }) {
                    Text(stringResource(R.string.metered_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmMetered = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}
