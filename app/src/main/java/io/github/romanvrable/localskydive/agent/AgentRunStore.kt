package io.github.romanvrable.localskydive.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal data class AgentRunState(
    val running: Boolean = false,
    val status: String = "",
    val steps: List<String> = emptyList(),
)

/** The current agent run, shown in the app while the run itself lives in the service. */
internal object AgentRunStore {
    private val mutableState = MutableStateFlow(AgentRunState())
    val state: StateFlow<AgentRunState> = mutableState

    fun start(status: String) {
        mutableState.value = AgentRunState(running = true, status = status)
    }

    fun status(status: String) = mutableState.update { it.copy(status = status) }

    fun step(step: String) = mutableState.update { it.copy(steps = it.steps + step) }

    fun finish(status: String) = mutableState.update { it.copy(running = false, status = status) }
}
