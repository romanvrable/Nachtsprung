package io.github.romanvrable.localskydive.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.ScreenObservation
import io.github.romanvrable.localskydive.agent.SicoProtocol
import io.github.romanvrable.localskydive.vision.Acceleration
import io.github.romanvrable.localskydive.vision.EngineOptions
import io.github.romanvrable.localskydive.vision.ScreenAnalysisMode
import io.github.romanvrable.localskydive.vision.SicoVisionEngine
import io.github.romanvrable.localskydive.vision.SicoVisionModel
import io.github.romanvrable.localskydive.vision.SicoVisionModelStore
import io.github.romanvrable.localskydive.vision.stateCache
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Answers a question about one captured or chosen screen. It never touches the phone. */
internal class ScreenQuestion(private val activity: ComponentActivity) {
    var running by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var result by mutableStateOf("")
        private set

    /** The image the status, error and result belong to. */
    var target by mutableStateOf<ScreenObservation?>(null)
        private set

    private val models by lazy { SicoVisionModelStore(activity.applicationContext) }
    private var job: Job? = null
    private var requestId = 0L

    fun forget(current: ScreenObservation?) {
        if (target === current) return
        target = null
        result = ""
        error = ""
        status = ""
    }

    fun ask(observation: ScreenObservation, mode: ScreenAnalysisMode, question: String) {
        if (running || question.isBlank()) return
        running = true
        target = observation
        error = ""
        result = ""
        status = activity.getString(R.string.ask_preparing)
        val id = SicoVisionEngine.nextRequestId()
        requestId = id
        val prompt = mode.instruction + "\nUser request: " + question.trim()
        job = activity.lifecycleScope.launch {
            try {
                val labels = observation.elements
                    .asSequence()
                    .flatMap { sequenceOf(it.text, it.contentDescription) }
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .take(40)
                    .joinToString(" | ")
                    .take(4000)
                val image = withContext(Dispatchers.Default) { encode(observation.screenshot) }
                val gpu = Acceleration.useGpu(activity)
                val reply = SicoVisionEngine.analyze(
                    requestId = id,
                    modelPath = models.modelPath(SicoVisionModel.modelFileName),
                    projectorPath = models.modelPath(SicoVisionModel.projectorFileName),
                    backendDirectory = activity.applicationInfo.nativeLibraryDir,
                    image = image,
                    task = prompt,
                    accessibilityLabels = labels,
                    options = EngineOptions(
                        useGpu = gpu,
                        stateCache = stateCache(activity),
                        onGpuUse = { Acceleration.markUsing(activity, it) },
                    ),
                ) {
                    withContext(Dispatchers.Main) {
                        status = activity.getString(R.string.ask_thinking)
                    }
                }
                result = SicoProtocol.readableReply(reply)
                status = activity.getString(R.string.ask_done)
            } catch (cancelled: CancellationException) {
                status = activity.getString(R.string.ask_cancelled)
                throw cancelled
            } catch (failure: Exception) {
                error = plainMessage(failure.message ?: activity.getString(R.string.ask_failed))
                status = ""
            } catch (_: LinkageError) {
                error = activity.getString(R.string.runtime_unavailable)
                status = ""
            } finally {
                running = false
                job = null
            }
        }
    }

    fun stop() {
        val active = job ?: return
        status = activity.getString(R.string.ask_stopping)
        result = ""
        SicoVisionEngine.cancel(requestId)
        active.cancel()
    }

    private fun encode(screenshot: Bitmap): ByteArray {
        val largest = maxOf(screenshot.width, screenshot.height)
        require(largest > 0) { "The captured screen image is empty" }
        val scale = minOf(1f, 1600f / largest)
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                screenshot,
                (screenshot.width * scale).toInt().coerceAtLeast(1),
                (screenshot.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            screenshot
        }
        return try {
            ByteArrayOutputStream().use { output ->
                check(scaled.compress(Bitmap.CompressFormat.JPEG, 88, output)) {
                    "Could not encode the captured screen image"
                }
                output.toByteArray()
            }
        } finally {
            if (scaled !== screenshot) scaled.recycle()
        }
    }
}
