package io.github.romanvrable.localskydive.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal data class RunRecord(
    val task: String,
    val result: String,
    val steps: List<String>,
    val finishedAt: Long,
)

/** Recent runs, newest first. Memory only: tasks and screen text are never written to disk. */
internal object RunHistory {
    private const val LIMIT = 20
    private val mutableRuns = MutableStateFlow(emptyList<RunRecord>())
    val runs: StateFlow<List<RunRecord>> = mutableRuns

    fun add(task: String, result: String, steps: List<String>) = mutableRuns.update {
        (listOf(RunRecord(task, result, steps, System.currentTimeMillis())) + it).take(LIMIT)
    }

    fun clear() {
        mutableRuns.value = emptyList()
    }
}
