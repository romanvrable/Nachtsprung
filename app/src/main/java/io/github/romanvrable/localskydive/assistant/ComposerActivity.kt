package io.github.romanvrable.localskydive.assistant

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import io.github.romanvrable.localskydive.MainActivity
import io.github.romanvrable.localskydive.PhoneControl
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.AgentRunStore
import io.github.romanvrable.localskydive.ui.NachtsprungTheme
import io.github.romanvrable.localskydive.ui.RunningTask
import io.github.romanvrable.localskydive.ui.TaskComposer
import io.github.romanvrable.localskydive.ui.VoiceInput
import io.github.romanvrable.localskydive.ui.rememberInstalled
import io.github.romanvrable.localskydive.vision.preloadModel

/** The task box over whatever app is open, from the assistant gesture or Quick Settings tile. */
class ComposerActivity : ComponentActivity() {
    private val voice = VoiceInput(this)
    private var controlEnabled by mutableStateOf(false)
    private var startError by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!PhoneControl.available) {
            openApp()
            return
        }
        // Light icons over the dimmed app and the dark sheet.
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        val preferences = ViewModelProvider(this)[AssistantPreferencesViewModel::class.java]
        setContent {
            val run by AgentRunStore.state.collectAsState()
            val screenReady = rememberInstalled(ModelKind.SCREEN)
            // Asking for the assistant is a good sign a request follows.
            LaunchedEffect(screenReady) { if (screenReady && !run.running) preloadModel(this@ComposerActivity) }
            NachtsprungTheme {
                Box(
                    modifier = Modifier.fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.4f))
                        .clickable(remember { MutableInteractionSource() }, indication = null) { finish() }
                        .statusBarsPadding(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Surface(
                        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                            // Taps on the sheet must not reach the dismissing scrim.
                            .clickable(remember { MutableInteractionSource() }, indication = null) {},
                        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                        tonalElevation = 3.dp,
                        shadowElevation = 8.dp,
                    ) {
                        Column(
                            modifier = Modifier.navigationBarsPadding().imePadding()
                                .verticalScroll(rememberScrollState()).padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            when {
                                run.running -> RunningTask(run, PhoneControl::stop)
                                !controlEnabled || !screenReady -> {
                                    Text(stringResource(R.string.setup_needed))
                                    Button(onClick = ::openApp) {
                                        Text(stringResource(R.string.setup_finish))
                                    }
                                }
                                else -> TaskComposer(
                                    task = preferences.agentTask,
                                    onTaskChange = { preferences.agentTask = it },
                                    voice = voice,
                                    ready = true,
                                    error = startError,
                                    onStart = { start(preferences.agentTask) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        controlEnabled = PhoneControl.isEnabled(this)
    }

    private fun start(task: String) {
        if (PhoneControl.start(task.trim())) {
            finish()
        } else {
            startError = getString(R.string.control_not_connected)
        }
    }

    private fun openApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
