package io.github.romanvrable.localskydive.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.assistant.AssistantSetup
import io.github.romanvrable.localskydive.assistant.ModelDownloads
import io.github.romanvrable.localskydive.assistant.ModelKind

/** Guided first run: what it does, phone control, the download, extras, a harmless first task. */
@Composable
internal fun SetupScreen(
    progress: SetupProgress,
    controlEdition: Boolean,
    controlEnabled: Boolean,
    assistant: AssistantSetup,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onUseTask: (String) -> Unit,
) {
    val step = progress.step
    fun next() {
        progress.step = nextSetupStep(progress.step, controlEdition)
    }
    // A repair only switches phone control on again, then returns home.
    fun leavePhoneControl() {
        if (progress.repairing) progress.step = SetupStep.DONE else next()
    }
    LaunchedEffect(step, controlEnabled) {
        if (step == SetupStep.PHONE_CONTROL && controlEnabled) leavePhoneControl()
    }
    val steps = SetupStep.entries.filter {
        it != SetupStep.DONE && (controlEdition || it != SetupStep.PHONE_CONTROL)
    }
    val index = steps.indexOf(step)
    val previous = previousSetupStep(step, controlEdition, controlEnabled, progress.repairing)
    BackHandler(enabled = previous != null) { previous?.let { progress.step = it } }

    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        // Each step starts at the top.
        key(step) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    stringResource(R.string.setup_progress, index + 1, steps.size),
                    style = MaterialTheme.typography.labelLarge,
                )
                when (step) {
                    SetupStep.WELCOME -> Welcome(controlEdition, ::next) { progress.step = SetupStep.DONE }
                    SetupStep.PHONE_CONTROL ->
                        PhoneControlStep(progress, onOpenAccessibility, onOpenAppInfo, ::leavePhoneControl)
                    SetupStep.DOWNLOAD -> DownloadStep(::next)
                    SetupStep.EXTRAS -> Extras(assistant, ::next)
                    SetupStep.FIRST_TASK -> FirstTask(controlEdition, onUseTask) { progress.step = SetupStep.DONE }
                    SetupStep.DONE -> Unit
                }
                if (previous != null) {
                    TextButton(onClick = { progress.step = previous }) {
                        Text(stringResource(R.string.back))
                    }
                }
            }
        }
    }
}

@Composable
private fun Title(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.headlineMedium)
}

@Composable
private fun Welcome(controlEdition: Boolean, onNext: () -> Unit, onSkip: () -> Unit) {
    Title(R.string.welcome_title)
    Text(stringResource(if (controlEdition) R.string.welcome_control else R.string.welcome_picker))
    Text(stringResource(R.string.welcome_privacy))
    if (controlEdition) Text(stringResource(R.string.welcome_safety))
    Button(onClick = onNext) { Text(stringResource(R.string.get_started)) }
    TextButton(onClick = onSkip) { Text(stringResource(R.string.setup_skip_all)) }
}

@Composable
private fun PhoneControlStep(
    progress: SetupProgress,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onSkip: () -> Unit,
) {
    Title(R.string.control_setup_title)
    Text(stringResource(R.string.control_setup_why))
    Text(stringResource(R.string.control_setup_how))
    Button(
        onClick = {
            progress.triedAccessibility = true
            onOpenAccessibility()
        },
    ) { Text(stringResource(R.string.accessibility_settings)) }
    // Android only offers "Allow restricted settings" after the switch was tried once.
    if (progress.triedAccessibility) {
        SectionCard(stringResource(R.string.restricted_title)) {
            Text(stringResource(R.string.restricted_steps))
            OutlinedButton(onClick = onOpenAppInfo) { Text(stringResource(R.string.app_info)) }
        }
    }
    TextButton(onClick = onSkip) { Text(stringResource(R.string.skip_for_now)) }
}

@Composable
private fun DownloadStep(onNext: () -> Unit) {
    val downloads by ModelDownloads.state.collectAsState()
    val underway = rememberInstalled(ModelKind.SCREEN) || downloads.getValue(ModelKind.SCREEN).active
    Title(R.string.download_title)
    Text(stringResource(R.string.download_why))
    DownloadRow(ModelKind.SCREEN)
    if (underway) {
        Button(onClick = onNext) { Text(stringResource(R.string.continue_button)) }
    } else {
        TextButton(onClick = onNext) { Text(stringResource(R.string.skip_for_now)) }
    }
}

@Composable
private fun Extras(assistant: AssistantSetup, onNext: () -> Unit) {
    Title(R.string.extras_title)
    Text(stringResource(R.string.extras_optional))
    SectionCard(stringResource(R.string.extras_voice_title)) { DownloadRow(ModelKind.VOICE) }
    SectionCard(stringResource(R.string.shortcuts_title)) { ShortcutSettings(assistant) }
    Button(onClick = onNext) { Text(stringResource(R.string.continue_button)) }
}

/** Ways to open the task box from any app. */
@Composable
internal fun ShortcutSettings(assistant: AssistantSetup) {
    Text(stringResource(R.string.assistant_privacy))
    Text(
        stringResource(
            if (assistant.selected) R.string.assistant_selected else R.string.assistant_not_selected,
        ),
    )
    if (assistant.available && !assistant.selected) {
        Button(onClick = assistant::select) { Text(stringResource(R.string.assistant_select)) }
    }
    OutlinedButton(onClick = assistant::openDefaultApps) {
        Text(stringResource(R.string.assistant_settings))
    }
    if (assistant.canAddTile) {
        OutlinedButton(onClick = assistant::addTile) { Text(stringResource(R.string.tile_add)) }
    } else {
        Text(stringResource(R.string.tile_manual))
    }
}

@Composable
private fun FirstTask(controlEdition: Boolean, onUseTask: (String) -> Unit, onFinish: () -> Unit) {
    Title(R.string.first_task_title)
    if (controlEdition) {
        val task = stringResource(R.string.first_task)
        Text(stringResource(R.string.first_task_help))
        Text(task, style = MaterialTheme.typography.titleLarge)
        Button(
            onClick = {
                onUseTask(task)
                onFinish()
            },
        ) { Text(stringResource(R.string.first_task_use)) }
        TextButton(onClick = onFinish) { Text(stringResource(R.string.finish)) }
    } else {
        Text(stringResource(R.string.first_task_picker))
        Button(onClick = onFinish) { Text(stringResource(R.string.finish)) }
    }
}
