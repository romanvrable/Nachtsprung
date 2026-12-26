package io.github.romanvrable.localskydive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.AgentRunState
import io.github.romanvrable.localskydive.assistant.ModelKind
import io.github.romanvrable.localskydive.vision.preloadModel

private const val MAX_TASK = 500

/** A text field with a mic. Spoken words go straight into the field. */
@Composable
internal fun PromptField(
    text: String,
    onTextChange: (String) -> Unit,
    label: String,
    voice: VoiceInput,
    enabled: Boolean = true,
) {
    var offerVoice by rememberSaveable { mutableStateOf(false) }
    val voiceInstalled = rememberInstalled(ModelKind.VOICE)
    val mine = voice.owner == label
    val recording = mine && voice.recording
    // Words arrive later; append them to what the field holds by then.
    val latest by rememberUpdatedState(text)
    val context = LocalContext.current
    OutlinedTextField(
        value = text,
        onValueChange = { onTextChange(it.take(MAX_TASK)) },
        // Someone about to type a request should not then wait for the model to load.
        modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) preloadModel(context) },
        label = { Text(label) },
        enabled = enabled,
        trailingIcon = {
            IconButton(
                onClick = {
                    if (!voiceInstalled) {
                        offerVoice = !offerVoice
                    } else {
                        voice.toggle(label) { spoken ->
                            onTextChange("$latest $spoken".trim().take(MAX_TASK))
                        }
                    }
                },
                enabled = enabled && (!voice.busy || recording),
            ) {
                Icon(
                    painterResource(if (recording) R.drawable.ic_stop else R.drawable.ic_mic),
                    contentDescription = stringResource(
                        if (recording) R.string.voice_stop else R.string.voice_start,
                    ),
                )
            }
        },
    )
    if (recording) Text(stringResource(R.string.voice_recording))
    if (mine && voice.transcribing) Text(stringResource(R.string.voice_transcribing))
    if (mine && voice.error.isNotBlank()) Text(voice.error, color = MaterialTheme.colorScheme.error)
    if (offerVoice && !voiceInstalled) {
        Text(stringResource(R.string.voice_needs_download))
        DownloadRow(ModelKind.VOICE)
    }
}

/** The one place to say what the phone should do. */
@Composable
internal fun TaskComposer(
    task: String,
    onTaskChange: (String) -> Unit,
    voice: VoiceInput,
    ready: Boolean,
    error: String,
    onStart: () -> Unit,
) {
    PromptField(task, onTaskChange, stringResource(R.string.task_label), voice)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Examples only fill the field; nothing runs until Start.
        stringArrayResource(R.array.task_examples).forEach { example ->
            SuggestionChip(onClick = { onTaskChange(example) }, label = { Text(example) })
        }
    }
    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    Button(onClick = onStart, enabled = ready && task.isNotBlank() && !voice.busy) {
        Text(stringResource(R.string.task_start))
    }
    Text(stringResource(R.string.task_help), style = MaterialTheme.typography.bodySmall)
}

/** The task that is running now. */
@Composable
internal fun RunningTask(run: AgentRunState, onStop: () -> Unit) {
    val progress = run.steps.fold(RunProgress().status(run.status)) { all, line -> all.stepLine(line) }
    if (progress.step > 0) {
        Text(stringResource(R.string.hud_step_short, progress.step))
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    Text(progress.activity, style = MaterialTheme.typography.bodyLarge)
    run.steps.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    OutlinedButton(onClick = onStop) { Text(stringResource(R.string.agent_stop)) }
}

@Composable
internal fun HistoryEntry(record: RunRecord, onTryAgain: (() -> Unit)?) {
    var showSteps by rememberSaveable(record.finishedAt) { mutableStateOf(false) }
    Text(record.task, style = MaterialTheme.typography.titleSmall)
    SelectionContainer { Text(record.result) }
    if (showSteps) {
        record.steps.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        onTryAgain?.let {
            OutlinedButton(onClick = it) { Text(stringResource(R.string.history_try_again)) }
        }
        if (record.steps.isNotEmpty()) {
            TextButton(onClick = { showSteps = !showSteps }) {
                Text(
                    stringResource(
                        if (showSteps) R.string.history_hide_steps else R.string.history_show_steps,
                    ),
                )
            }
        }
    }
}
