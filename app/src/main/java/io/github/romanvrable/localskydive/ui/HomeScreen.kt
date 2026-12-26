package io.github.romanvrable.localskydive.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.AgentRunStore
import io.github.romanvrable.localskydive.agent.ScreenObservation
import io.github.romanvrable.localskydive.agent.ScreenObservationRepository
import io.github.romanvrable.localskydive.assistant.AssistantPreferencesViewModel
import io.github.romanvrable.localskydive.assistant.AssistantSetup
import io.github.romanvrable.localskydive.assistant.ModelKind
import io.github.romanvrable.localskydive.diagnostics.CrashReport
import io.github.romanvrable.localskydive.diagnostics.CrashReports
import io.github.romanvrable.localskydive.vision.Acceleration
import io.github.romanvrable.localskydive.vision.ScreenAnalysisMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class HomeActions(
    val startTask: (String) -> Unit,
    val stopTask: () -> Unit,
    val captureScreen: () -> Unit,
    val resumeSetup: (SetupStep) -> Unit,
    val openAccessibility: () -> Unit,
    val openAppInfo: () -> Unit,
    val openProject: () -> Unit,
)

/** Task box and results; one column on the cover screen, two panes on wide screens. */
@Composable
internal fun HomeScreen(
    preferences: AssistantPreferencesViewModel,
    controlEdition: Boolean,
    controlEnabled: Boolean,
    startError: String,
    voice: VoiceInput,
    question: ScreenQuestion,
    assistant: AssistantSetup,
    actions: HomeActions,
) {
    val screenReady = rememberInstalled(ModelKind.SCREEN)
    val observation by ScreenObservationRepository.observation.collectAsState()
    val run by AgentRunStore.state.collectAsState()
    val history by RunHistory.runs.collectAsState()
    val ready = controlEnabled && screenReady && !run.running

    val main: @Composable ColumnScope.() -> Unit = {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
        CrashCard()
        if (controlEdition && !controlEnabled) {
            SectionCard(stringResource(R.string.control_off)) {
                Button(onClick = { actions.resumeSetup(SetupStep.PHONE_CONTROL) }) {
                    Text(stringResource(R.string.turn_on))
                }
            }
        }
        if (!screenReady) SectionCard(stringResource(R.string.download_needed)) { DownloadRow(ModelKind.SCREEN) }
        // A captured or chosen image is answered first, right where the user lands.
        if (observation != null) {
            ScreenQuestionCard(preferences, observation, screenReady, voice, question, actions.captureScreen)
        }
        if (controlEdition) {
            if (run.running) {
                SectionCard(stringResource(R.string.running_title)) { RunningTask(run, actions.stopTask) }
            } else {
                SectionCard(stringResource(R.string.composer_title)) {
                    TaskComposer(
                        task = preferences.agentTask,
                        onTaskChange = { preferences.agentTask = it },
                        voice = voice,
                        ready = ready,
                        error = startError,
                        onStart = { actions.startTask(preferences.agentTask) },
                    )
                }
            }
        }
        if (observation == null) {
            ScreenQuestionCard(preferences, null, screenReady, voice, question, actions.captureScreen)
        }
    }

    val side: @Composable ColumnScope.() -> Unit = {
        if (controlEdition) {
            SectionCard(stringResource(R.string.history_title)) {
                if (history.isEmpty()) Text(stringResource(R.string.history_empty))
                history.forEach { record ->
                    key(record) {
                        HistoryEntry(
                            record,
                            onTryAgain = if (run.running) {
                                null
                            } else {
                                {
                                    preferences.agentTask = record.task
                                    if (ready) actions.startTask(record.task)
                                }
                            },
                        )
                    }
                }
                if (history.isNotEmpty()) {
                    Text(
                        stringResource(R.string.history_memory_only),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = RunHistory::clear) { Text(stringResource(R.string.history_clear)) }
                }
            }
        }
        SectionCard(stringResource(R.string.extras_voice_title)) { DownloadRow(ModelKind.VOICE) }
        SectionCard(stringResource(R.string.shortcuts_title)) { ShortcutSettings(assistant) }
        SectionCard(stringResource(R.string.settings_title)) {
            Text(stringResource(if (controlEdition) R.string.privacy_control else R.string.privacy_picker))
            GpuSetting()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (controlEdition) {
                    OutlinedButton(onClick = actions.openAccessibility) {
                        Text(stringResource(R.string.accessibility_settings))
                    }
                }
                OutlinedButton(onClick = { actions.resumeSetup(SetupStep.WELCOME) }) {
                    Text(stringResource(R.string.setup_again))
                }
                OutlinedButton(onClick = actions.openAppInfo) { Text(stringResource(R.string.app_info)) }
                OutlinedButton(onClick = actions.openProject) { Text(stringResource(R.string.project)) }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        if (maxWidth >= 600.dp) {
            Row(Modifier.fillMaxSize()) {
                Pane(Modifier.weight(1f), main)
                Pane(Modifier.weight(1f), side)
            }
        } else {
            Pane(Modifier.fillMaxWidth()) {
                main()
                side()
            }
        }
    }
}

/** Why the app last stopped unexpectedly, with a report to copy; shown until dismissed. */
@Composable
private fun CrashCard() {
    val context = LocalContext.current
    var report by remember { mutableStateOf<CrashReport?>(null) }
    LaunchedEffect(Unit) { report = withContext(Dispatchers.IO) { CrashReports.latest(context) } }
    val crash = report ?: return
    SectionCard(stringResource(R.string.crash_title)) {
        Text(
            if (crash.doing.isEmpty()) {
                stringResource(R.string.crash_cause, crash.cause)
            } else {
                stringResource(R.string.crash_while, crash.doing, crash.cause)
            },
        )
        Text(stringResource(R.string.crash_note), style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Nachtsprung report", crash.details))
                },
            ) { Text(stringResource(R.string.crash_copy)) }
            TextButton(
                onClick = {
                    CrashReports.dismiss(context, crash)
                    report = null
                },
            ) { Text(stringResource(R.string.crash_dismiss)) }
        }
    }
}

/** The experimental GPU switch; a crash while using it turns it off. */
@Composable
private fun GpuSetting() {
    val context = LocalContext.current
    var useGpu by remember { mutableStateOf(Acceleration.useGpu(context)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(R.string.gpu_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(
                    if (Acceleration.turnedOffAfterCrash(context)) R.string.gpu_crashed else R.string.gpu_help,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = useGpu,
            onCheckedChange = {
                useGpu = it
                Acceleration.setGpu(context, it)
            },
        )
    }
}

/** A scrolling column whose lines stay readable however wide the window is. */
@Composable
private fun Pane(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun ScreenQuestionCard(
    preferences: AssistantPreferencesViewModel,
    observation: ScreenObservation?,
    modelReady: Boolean,
    voice: VoiceInput,
    question: ScreenQuestion,
    onCapture: () -> Unit,
) {
    val capturing by ScreenObservationRepository.captureInProgress.collectAsState()
    val captureError by ScreenObservationRepository.error.collectAsState()
    SectionCard(stringResource(R.string.ask_title)) {
        Text(stringResource(R.string.screen_input_help), style = MaterialTheme.typography.bodyMedium)
        Button(onClick = onCapture, enabled = !capturing && !question.running && !voice.busy) {
            Text(
                stringResource(
                    if (capturing) R.string.screen_capture_in_progress else R.string.screen_capture_button,
                ),
            )
        }
        if (captureError.isNotBlank()) {
            Text(
                stringResource(R.string.screen_capture_error, captureError),
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (observation == null) return@SectionCard
        Image(
            bitmap = observation.screenshot.asImageBitmap(),
            contentDescription = stringResource(R.string.screen_capture_preview),
            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
            contentScale = ContentScale.Fit,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScreenAnalysisMode.entries.forEach { mode ->
                FilterChip(
                    selected = preferences.mode == mode,
                    onClick = { preferences.mode = mode },
                    enabled = !question.running,
                    label = {
                        Text(
                            stringResource(
                                when (mode) {
                                    ScreenAnalysisMode.ASK -> R.string.mode_ask
                                    ScreenAnalysisMode.GUIDE -> R.string.mode_guide
                                    ScreenAnalysisMode.REVIEW -> R.string.mode_review
                                },
                            ),
                        )
                    },
                )
            }
        }
        PromptField(
            text = preferences.task,
            onTextChange = { preferences.task = it },
            label = stringResource(R.string.ask_label),
            voice = voice,
            enabled = !question.running,
        )
        if (question.running) {
            OutlinedButton(onClick = question::stop) { Text(stringResource(R.string.agent_stop)) }
        } else {
            Button(
                onClick = { question.ask(observation, preferences.mode, preferences.task) },
                enabled = modelReady && !capturing && !voice.busy && preferences.task.isNotBlank(),
            ) { Text(stringResource(R.string.ask_button)) }
        }
        // The answer comes first, so it is in view without scrolling.
        if (question.target === observation) {
            if (question.result.isNotBlank()) SelectionContainer { Text(question.result) }
            if (question.error.isNotBlank()) Text(question.error, color = MaterialTheme.colorScheme.error)
            if (question.status.isNotBlank()) {
                Text(question.status, style = MaterialTheme.typography.bodySmall)
            }
        }
        TextButton(onClick = ScreenObservationRepository::clear, enabled = !question.running) {
            Text(stringResource(R.string.screen_capture_clear))
        }
    }
}
