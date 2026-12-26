package io.github.romanvrable.localskydive.ui

import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.AgentRunStore

/** Task entry and live progress for phone control. */
@Composable
internal fun PhoneControlContent(
    available: Boolean,
    serviceEnabled: Boolean,
    modelReady: Boolean,
    task: String,
    onTaskChange: (String) -> Unit,
    transcript: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    Text(stringResource(R.string.control_title), style = MaterialTheme.typography.titleMedium)
    if (!available) {
        Text(stringResource(R.string.control_picker_edition))
        return
    }
    val run by AgentRunStore.state.collectAsState()
    Text(stringResource(R.string.control_help))
    if (!serviceEnabled) Text(stringResource(R.string.control_needs_accessibility))
    if (!modelReady) Text(stringResource(R.string.control_needs_model))
    OutlinedTextField(
        value = task,
        onValueChange = { onTaskChange(it.take(500)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.control_task_label)) },
        enabled = !run.running,
    )
    if (transcript.isNotBlank()) {
        OutlinedButton(onClick = { onTaskChange(transcript.take(500)) }, enabled = !run.running) {
            Text(stringResource(R.string.control_use_transcript))
        }
    }
    if (run.running) {
        OutlinedButton(onClick = onStop) { Text(stringResource(R.string.agent_stop)) }
    } else {
        Button(onClick = onStart, enabled = serviceEnabled && modelReady && task.isNotBlank()) {
            Text(stringResource(R.string.control_start))
        }
    }
    if (run.status.isNotBlank()) Text(run.status, style = MaterialTheme.typography.bodyLarge)
    run.steps.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
}
