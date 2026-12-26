package io.github.romanvrable.localskydive

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import io.github.romanvrable.localskydive.agent.ScreenObservationRepository
import io.github.romanvrable.localskydive.assistant.AssistantPreferencesViewModel
import io.github.romanvrable.localskydive.assistant.AssistantSetup
import io.github.romanvrable.localskydive.assistant.ModelKind
import io.github.romanvrable.localskydive.ui.HomeActions
import io.github.romanvrable.localskydive.ui.HomeScreen
import io.github.romanvrable.localskydive.ui.ScreenQuestion
import io.github.romanvrable.localskydive.ui.SetupProgress
import io.github.romanvrable.localskydive.ui.SetupScreen
import io.github.romanvrable.localskydive.ui.SetupStep
import io.github.romanvrable.localskydive.ui.VoiceInput

class MainActivity : ComponentActivity() {
    private val screenInput = ScreenInput(this)
    private val voice = VoiceInput(this)
    private val question = ScreenQuestion(this)
    private val assistant = AssistantSetup(this)
    private var startError by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always light, so the bar icons stay dark even in system dark mode.
        val bars = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        val preferences = ViewModelProvider(this)[AssistantPreferencesViewModel::class.java]
        val setup = SetupProgress(
            this,
            working = ModelKind.SCREEN.isInstalled(this) &&
                (!PhoneControl.available || PhoneControl.isEnabled(this)),
        )
        val actions = HomeActions(
            startTask = ::startPhoneTask,
            stopTask = PhoneControl::stop,
            captureScreen = screenInput::request,
            resumeSetup = {
                setup.repairing = it == SetupStep.PHONE_CONTROL
                setup.step = it
            },
            openAccessibility = screenInput::openAccessibilitySettings,
            openAppInfo = ::openAppInfo,
            openProject = ::openProject,
        )
        setContent {
            val observation by ScreenObservationRepository.observation.collectAsState()
            LaunchedEffect(observation) { question.forget(observation) }
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    if (setup.step != SetupStep.DONE) {
                        SetupScreen(
                            progress = setup,
                            controlEdition = PhoneControl.available,
                            controlEnabled = screenInput.enabled && PhoneControl.available,
                            assistant = assistant,
                            onOpenAccessibility = screenInput::openAccessibilitySettings,
                            onOpenAppInfo = ::openAppInfo,
                            onUseTask = { preferences.agentTask = it },
                        )
                    } else {
                        HomeScreen(
                            preferences = preferences,
                            controlEdition = PhoneControl.available,
                            controlEnabled = screenInput.enabled && PhoneControl.available,
                            startError = startError,
                            voice = voice,
                            question = question,
                            assistant = assistant,
                            actions = actions,
                        )
                    }
                }
            }
        }
    }

    override fun onStop() {
        question.stop()
        super.onStop()
    }

    private fun startPhoneTask(task: String) {
        question.stop()
        startError = ""
        if (PhoneControl.start(task.trim())) {
            // Show the app behind Nachtsprung; the service drives it from there.
            moveTaskToBack(true)
        } else {
            startError = getString(R.string.control_not_connected)
        }
    }

    private fun openAppInfo() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()),
        )
    }

    private fun openProject() {
        startActivity(
            Intent(Intent.ACTION_VIEW, "https://github.com/romanvrable/Nachtsprung".toUri()),
        )
    }
}
