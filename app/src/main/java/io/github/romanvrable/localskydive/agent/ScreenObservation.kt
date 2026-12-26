package io.github.romanvrable.localskydive.agent

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ScreenElement(
    val text: String,
    val contentDescription: String,
    val className: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val clickable: Boolean,
    val editable: Boolean,
)

data class ScreenObservation(
    val packageName: String?,
    val displayWidth: Int,
    val displayHeight: Int,
    val screenshot: Bitmap,
    val elements: List<ScreenElement>,
)

object ScreenObservationRepository {
    private val _observation = MutableStateFlow<ScreenObservation?>(null)
    private val _captureInProgress = MutableStateFlow(false)
    private val _error = MutableStateFlow("")

    val observation: StateFlow<ScreenObservation?> = _observation
    val captureInProgress: StateFlow<Boolean> = _captureInProgress
    val error: StateFlow<String> = _error

    private var generation = 0L
    private var activeCapture: Long? = null

    @Synchronized
    fun beginCapture(): Long? {
        if (activeCapture != null) return null
        val requestId = ++generation
        activeCapture = requestId
        _error.value = ""
        _captureInProgress.value = true
        return requestId
    }

    @Synchronized
    fun completeCapture(requestId: Long, result: Result<ScreenObservation>) {
        if (activeCapture != requestId) return
        result.fold(
            onSuccess = {
                _observation.value = it
                _error.value = ""
            },
            onFailure = {
                _error.value = it.message ?: it.javaClass.simpleName
            },
        )
        activeCapture = null
        _captureInProgress.value = false
    }

    @Synchronized
    fun cancelCapture(requestId: Long) {
        if (activeCapture != requestId) return
        activeCapture = null
        _captureInProgress.value = false
    }

    @Synchronized
    fun clear() {
        activeCapture = null
        _observation.value = null
        _error.value = ""
        _captureInProgress.value = false
    }
}
