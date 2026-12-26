package io.github.romanvrable.localskydive.assistant

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import io.github.romanvrable.localskydive.vision.ScreenAnalysisMode

internal class AssistantPreferencesViewModel : ViewModel() {
    var task by mutableStateOf("Describe what is on this screen.")
    var agentTask by mutableStateOf("")
    var mode by mutableStateOf(ScreenAnalysisMode.ASK)
}
