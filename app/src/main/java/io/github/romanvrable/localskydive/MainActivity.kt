package io.github.romanvrable.localskydive

import android.Manifest
import android.content.Intent
import android.app.role.RoleManager
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import io.github.romanvrable.localskydive.assistant.AssistantPreferencesViewModel
import io.github.romanvrable.localskydive.accessibility.PhoneAccessibilityService
import io.github.romanvrable.localskydive.agent.ScreenObservation
import io.github.romanvrable.localskydive.agent.ScreenObservationRepository
import io.github.romanvrable.localskydive.inference.InferenceCoordinator
import io.github.romanvrable.localskydive.speech.FluidSpeechModel
import io.github.romanvrable.localskydive.speech.FluidSpeechModelStore
import io.github.romanvrable.localskydive.speech.LocalSpeechTranscriber
import io.github.romanvrable.localskydive.vision.SicoVisionModel
import io.github.romanvrable.localskydive.vision.SicoVisionModelStore
import io.github.romanvrable.localskydive.vision.SicoVisionEngine
import io.github.romanvrable.localskydive.vision.ScreenAnalysisMode
import io.github.romanvrable.localskydive.ui.AdaptiveCards
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var assistantAvailable by mutableStateOf(false)
    private var assistantSelected by mutableStateOf(false)
    private var assistantStatus by mutableStateOf("")
    private var microphoneGranted by mutableStateOf(false)
    private var accessibilityEnabled by mutableStateOf(false)
    private var speechModelReady by mutableStateOf(false)
    private var modelDownloading by mutableStateOf(false)
    private var downloadProgress by mutableFloatStateOf(0f)
    private var modelStatus by mutableStateOf("Speech model download: about 763 MiB")
    private var visionModelReady by mutableStateOf(false)
    private var visionModelDownloading by mutableStateOf(false)
    private var visionDownloadProgress by mutableFloatStateOf(0f)
    private var visionModelStatus by mutableStateOf(
        "Vision model download: about ${SicoVisionModel.totalBytes / (1024 * 1024)} MiB",
    )
    private var visionDownloadError by mutableStateOf("")
    private val preferences by lazy {
        ViewModelProvider(this)[AssistantPreferencesViewModel::class.java]
    }
    private var visionTask: String
        get() = preferences.task
        set(value) { preferences.task = value }
    private var analysisMode: ScreenAnalysisMode
        get() = preferences.mode
        set(value) { preferences.mode = value }
    private var visionAnalysisRunning by mutableStateOf(false)
    private var visionAnalysisStatus by mutableStateOf("")
    private var visionAnalysisError by mutableStateOf("")
    private var visionAnalysisResult by mutableStateOf("")
    private var visionAnalysisTarget by mutableStateOf<ScreenObservation?>(null)
    private var visionTiming by mutableStateOf("")
    private var isRecording by mutableStateOf(false)
    private var isTranscribing by mutableStateOf(false)
    private var speechStatus by mutableStateOf("Voice capture is off")
    private var transcript by mutableStateOf("")
    private var speechError by mutableStateOf("")
    private val modelStore by lazy { FluidSpeechModelStore(applicationContext) }
    private val visionModelStore by lazy { SicoVisionModelStore(applicationContext) }
    private val recordingRequested = AtomicBoolean(false)
    private var activeRecorder: AudioRecord? = null
    private var downloadJob: Job? = null
    private var visionDownloadJob: Job? = null
    private var speechJob: Job? = null
    private var visionAnalysisJob: Job? = null
    private var visionRequestId = 0L

    private val requestAssistant = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        refreshPermissions()
        assistantStatus = if (assistantSelected) {
            getString(R.string.assistant_selected)
        } else {
            getString(R.string.assistant_not_selected)
        }
    }

    private val requestMicrophone = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        microphoneGranted = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshPermissions()
        if (intent.action == Intent.ACTION_ASSIST) {
            assistantStatus = getString(R.string.assistant_invoked)
        }
        speechModelReady = modelStore.isInstalled()
        if (speechModelReady) modelStatus = "Fluid Speech Pro is ready offline"
        visionModelReady = visionModelStore.isInstalled()
        if (visionModelReady) visionModelStatus = "Sico-GUI vision bundle is ready offline"
        setContent {
            val screenObservation by ScreenObservationRepository.observation.collectAsState()
            val screenCaptureInProgress by ScreenObservationRepository
                .captureInProgress.collectAsState()
            val screenCaptureError by ScreenObservationRepository.error.collectAsState()
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    AdaptiveCards { cardModifier ->
                        Text(
                            getString(R.string.app_name),
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.headlineLarge,
                        )
                        Text(
                            "Speech recognition runs on this device. Audio is captured only " +
                                "while you start a recording and is not uploaded. Screen captures " +
                                "are taken only when requested and stay in memory on this device.",
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.bodyLarge,
                        )

                        Card(modifier = cardModifier) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("1. Privacy", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Speech model files are downloaded from the pinned FluidVoice " +
                                        "Hugging Face release. Recorded audio and transcripts stay " +
                                        "on this device. Accessibility screen capture is opt-in and " +
                                        "only runs when requested. Vision inference is also user-" +
                                        "initiated and runs on-device; model proposals are never " +
                                        "executed as phone actions.",
                                )
                            }
                        }

                        Card(modifier = cardModifier) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("2. Permissions", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (assistantSelected) {
                                        getString(R.string.assistant_selected)
                                    } else {
                                        getString(R.string.assistant_not_selected)
                                    },
                                )
                                Button(
                                    onClick = ::selectAssistant,
                                    enabled = assistantAvailable && !assistantSelected,
                                ) {
                                    Text(getString(R.string.assistant_select))
                                }
                                OutlinedButton(
                                    onClick = {
                                        startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                                    },
                                ) {
                                    Text(getString(R.string.assistant_settings))
                                }
                                Text(
                                    getString(R.string.assistant_privacy),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (assistantStatus.isNotBlank()) Text(assistantStatus)
                                Text("Microphone: ${if (microphoneGranted) "granted" else "not granted"}")
                                Button(
                                    onClick = {
                                        requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
                                    },
                                    enabled = !microphoneGranted,
                                ) {
                                    Text(if (microphoneGranted) "Microphone ready" else "Allow microphone")
                                }
                                Text(
                                    "Accessibility screen capture: " +
                                        if (accessibilityEnabled) "enabled" else "not enabled",
                                )
                                OutlinedButton(onClick = ::openAccessibilitySettings) {
                                    Text("Open Accessibility settings")
                                }
                            }
                        }

                        Card(modifier = cardModifier) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("3. On-device models", style = MaterialTheme.typography.titleMedium)
                                Text("Speech: Fluid Speech Pro · 25 European languages · CC BY 4.0")
                                Text(modelStatus, style = MaterialTheme.typography.bodyMedium)
                                if (modelDownloading) {
                                    LinearProgressIndicator(
                                        progress = { downloadProgress },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                Button(
                                    onClick = {
                                        if (modelDownloading) {
                                            downloadJob?.cancel()
                                        } else {
                                            downloadSpeechModel()
                                        }
                                    },
                                    enabled = speechModelReady.not() || modelDownloading,
                                ) {
                                    Text(if (modelDownloading) "Pause download" else "Download speech model")
                                }
                                Text(
                                    "The model and its license/attribution notices are verified " +
                                        "before they are enabled.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text("Vision: Sico-GUI-4B · experimental third-party Q4_K_M bundle")
                                Text(visionModelStatus, style = MaterialTheme.typography.bodyMedium)
                                if (visionModelDownloading) {
                                    LinearProgressIndicator(
                                        progress = { visionDownloadProgress },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                Button(
                                    onClick = {
                                        if (visionModelDownloading) {
                                            visionDownloadJob?.cancel()
                                        } else {
                                            downloadVisionModel()
                                        }
                                    },
                                    enabled = visionModelReady.not() || visionModelDownloading,
                                ) {
                                    Text(
                                        if (visionModelDownloading) {
                                            "Pause vision download"
                                        } else {
                                            "Download vision model"
                                        },
                                    )
                                }
                                if (visionDownloadError.isNotBlank()) {
                                    Text(
                                        visionDownloadError,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                Text(
                                    "The experimental CPU inference runs on-device and may be slow. " +
                                        "Its proposals are for review only and are never executed.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }

                        Card(modifier = cardModifier) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("4. Local transcription", style = MaterialTheme.typography.titleMedium)
                                Text(speechStatus)
                                Button(
                                    onClick = {
                                        if (isRecording) stopRecording() else startRecording()
                                    },
                                    enabled = speechModelReady && microphoneGranted &&
                                        !isTranscribing && !visionAnalysisRunning,
                                ) {
                                    Text(if (isRecording) "Stop and transcribe" else "Start recording")
                                }
                                if (speechError.isNotBlank()) {
                                    Text(
                                        speechError,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                if (transcript.isNotBlank()) {
                                    Text("Transcript", style = MaterialTheme.typography.titleSmall)
                                    Text(transcript, style = MaterialTheme.typography.bodyLarge)
                                    OutlinedButton(
                                        onClick = { visionTask = transcript.take(500) },
                                        enabled = !visionAnalysisRunning,
                                    ) {
                                        Text(getString(R.string.use_transcript))
                                    }
                                }
                            }
                        }

                        Card(modifier = cardModifier) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("5. Phone controls", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Accessibility overlay: " +
                                        if (accessibilityEnabled) "ready" else "waiting for permission",
                                )
                                Text("Automated phone actions are not available yet")
                                Spacer(Modifier.height(4.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = ::openBatterySettings) {
                                        Text("Battery settings")
                                    }
                                    OutlinedButton(onClick = ::openProject) {
                                        Text("Project")
                                    }
                                }

                            }
                        }

                        Card(modifier = cardModifier) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("6. Screen understanding", style = MaterialTheme.typography.titleMedium)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ScreenAnalysisMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = analysisMode == mode,
                                            onClick = { analysisMode = mode },
                                            enabled = !visionAnalysisRunning,
                                            label = { Text(mode.label) },
                                        )
                                    }
                                }
                                Text(
                                    "Tap the floating Nachtsprung button while viewing a screen " +
                                        "to capture it. Captures and visible labels stay in memory " +
                                        "on this device and are never uploaded.",
                                )
                                OutlinedTextField(
                                    value = visionTask,
                                    onValueChange = { visionTask = it.take(500) },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Task or question for Sico") },
                                    enabled = !visionAnalysisRunning,
                                )
                                Text(
                                    "Ask answers a question; Guide explains a manual next step; " +
                                        "Review shows an action proposal. All processing is local " +
                                        "and this preview never executes model-proposed actions.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (visionAnalysisRunning) {
                                    OutlinedButton(onClick = ::stopAnalysis) {
                                        Text(getString(R.string.analysis_stop))
                                    }
                                }
                                Button(
                                    onClick = ::captureScreen,
                                    enabled = accessibilityEnabled &&
                                        !screenCaptureInProgress &&
                                        !visionAnalysisRunning,
                                ) {
                                    Text(
                                        if (screenCaptureInProgress) {
                                            getString(R.string.screen_capture_in_progress)
                                        } else {
                                            getString(R.string.screen_capture_button)
                                        },
                                    )
                                }
                                if (screenCaptureError.isNotBlank()) {
                                    Text(
                                        getString(
                                            R.string.screen_capture_error,
                                            screenCaptureError,
                                        ),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                screenObservation?.let { observation ->
                                    Text(
                                        getString(R.string.screen_capture_ready),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        "Captured app: ${observation.packageName} · " +
                                            "${observation.displayWidth} × ${observation.displayHeight}",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Image(
                                        bitmap = observation.screenshot.asImageBitmap(),
                                        contentDescription = getString(
                                            R.string.screen_capture_preview,
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 320.dp),
                                        contentScale = ContentScale.Fit,
                                    )
                                    Text(
                                        getString(R.string.screen_capture_elements),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    observation.elements
                                        .map { element ->
                                            listOf(
                                                element.text,
                                                element.contentDescription,
                                            ).filter(String::isNotBlank).joinToString(" · ")
                                        }
                                        .filter(String::isNotBlank)
                                        .take(24)
                                        .forEach { label ->
                                            Text(label, style = MaterialTheme.typography.bodySmall)
                                        }
                                    OutlinedButton(
                                        onClick = {
                                            ScreenObservationRepository.clear()
                                            visionAnalysisTarget = null
                                            visionAnalysisResult = ""
                                            visionAnalysisError = ""
                                            visionAnalysisStatus = ""
                                            visionTiming = ""
                                        },
                                        enabled = !visionAnalysisRunning,
                                    ) {
                                        Text(getString(R.string.screen_capture_clear))
                                    }
                                    Button(
                                        onClick = { analyzeScreen(observation) },
                                        enabled = visionModelReady &&
                                            !visionAnalysisRunning &&
                                            !isRecording && !isTranscribing &&
                                            visionTask.isNotBlank(),
                                    ) {
                                        Text(
                                            if (visionAnalysisRunning) {
                                                "Analyzing locally…"
                                            } else {
                                                when (analysisMode) {
                                                    ScreenAnalysisMode.ASK -> "Ask Sico"
                                                    ScreenAnalysisMode.GUIDE -> "Guide me"
                                                    ScreenAnalysisMode.REVIEW -> "Get Sico proposal"
                                                }
                                            },
                                        )
                                    }
                                    if (visionAnalysisTarget === observation) {
                                        if (visionAnalysisStatus.isNotBlank()) {
                                            Text(visionAnalysisStatus)
                                        }
                                        if (visionTiming.isNotBlank()) {
                                            Text(visionTiming, style = MaterialTheme.typography.bodySmall)
                                        }
                                        if (visionAnalysisError.isNotBlank()) {
                                            Text(
                                                visionAnalysisError,
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                        if (visionAnalysisResult.isNotBlank()) {
                                            Text(
                                                "Sico response · display only",
                                                style = MaterialTheme.typography.titleSmall,
                                            )
                                            Text(
                                                visionAnalysisResult,
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    override fun onStop() {
        if (recordingRequested.get()) stopRecording()
        stopAnalysis()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_ASSIST) {
            assistantStatus = getString(R.string.assistant_invoked)
        }
    }

    private fun selectAssistant() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
            requestAssistant.launch(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
        } else {
            assistantStatus = getString(R.string.assistant_unavailable)
        }
    }

    private fun refreshPermissions() {
        val roles = getSystemService(RoleManager::class.java)
        assistantAvailable = roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true
        assistantSelected = assistantAvailable &&
            roles?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        microphoneGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        accessibilityEnabled = PhoneAccessibilityService.isEnabled(this)
    }

    private fun captureScreen() {
        visionAnalysisTarget = null
        visionAnalysisResult = ""
        visionAnalysisError = ""
        visionAnalysisStatus = ""
        visionTiming = ""
        val requestId = ScreenObservationRepository.beginCapture() ?: return
        val requested = PhoneAccessibilityService.captureScreen(
            { ScreenObservationRepository.completeCapture(requestId, it) },
        )
        if (!requested) {
            ScreenObservationRepository.completeCapture(
                requestId,
                Result.failure(
                    IllegalStateException(getString(R.string.screen_capture_unavailable)),
                ),
            )
        }
    }

    private fun analyzeScreen(observation: ScreenObservation) {
        if (visionAnalysisRunning || !visionModelReady || visionTask.isBlank() ||
            isRecording || isTranscribing
        ) return
        visionAnalysisRunning = true
        visionAnalysisTarget = observation
        visionAnalysisError = ""
        visionAnalysisResult = ""
        visionTiming = ""
        visionAnalysisStatus = "Preparing the captured screen in memory…"
        val requestId = SicoVisionEngine.nextRequestId()
        visionRequestId = requestId
        val task = analysisMode.instruction + "\nUser request: " + visionTask.trim()
        visionAnalysisJob = lifecycleScope.launch {
            try {
                val startedAt = SystemClock.elapsedRealtime()
                val labels = observation.elements
                    .asSequence()
                    .flatMap { element ->
                        sequenceOf(element.text, element.contentDescription)
                    }
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .take(40)
                    .joinToString(" | ")
                    .take(4000)
                val image = withContext(Dispatchers.Default) {
                    encodeScreenshot(observation.screenshot)
                }
                val preparedAt = SystemClock.elapsedRealtime()

                visionAnalysisStatus = "Loading Sico into memory on this device…"
                var loadedAt = preparedAt
                visionAnalysisResult = SicoVisionEngine.analyze(
                    requestId = requestId,
                    modelPath = visionModelStore.modelPath(SicoVisionModel.modelFileName),
                    projectorPath = visionModelStore.modelPath(SicoVisionModel.projectorFileName),
                    backendDirectory = applicationInfo.nativeLibraryDir,
                    image = image,
                    task = task,
                    accessibilityLabels = labels,
                ) {
                    loadedAt = SystemClock.elapsedRealtime()
                    withContext(Dispatchers.Main) {
                        visionAnalysisStatus = "Analyzing the screen offline; this may take a while…"
                    }
                }
                val finishedAt = SystemClock.elapsedRealtime()
                visionTiming = "Prepare ${preparedAt - startedAt} ms · " +
                    "Load/wait ${loadedAt - preparedAt} ms · " +
                    "Inference/release ${finishedAt - loadedAt} ms"
                visionAnalysisStatus = "Inference complete. No phone actions were executed."
            } catch (error: CancellationException) {
                visionAnalysisStatus = "Analysis cancelled."
                throw error
            } catch (error: Exception) {
                visionAnalysisError = error.message ?: "Could not analyze the captured screen"
                visionAnalysisStatus = ""
            } catch (error: LinkageError) {
                visionAnalysisError = "The ARM64 inference runtime could not be loaded: ${error.message}"
                visionAnalysisStatus = ""
            } finally {
                visionAnalysisRunning = false
                visionAnalysisJob = null
            }
        }
    }

    private fun stopAnalysis() {
        val job = visionAnalysisJob ?: return
        visionAnalysisStatus = getString(R.string.analysis_stopping)
        visionAnalysisResult = ""
        SicoVisionEngine.cancel(visionRequestId)
        job.cancel()
    }

    private fun encodeScreenshot(screenshot: Bitmap): ByteArray {
        val largestDimension = maxOf(screenshot.width, screenshot.height)
        require(largestDimension > 0) { "The captured screen image is empty" }
        val scale = minOf(1f, 1600f / largestDimension)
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

    private fun downloadVisionModel() {
        visionDownloadJob = lifecycleScope.launch {
            visionModelDownloading = true
            visionDownloadProgress = 0f
            visionDownloadError = ""
            visionModelStatus = "Preparing verified vision bundle download…"
            try {
                visionModelStore.download { progress ->
                    withContext(Dispatchers.Main) {
                        visionDownloadProgress =
                            progress.downloadedBytes.toFloat() / progress.totalBytes.toFloat()
                        val downloaded = progress.downloadedBytes / (1024 * 1024)
                        val total = progress.totalBytes / (1024 * 1024)
                        visionModelStatus = if (progress.fileName.isBlank()) {
                            "Checking existing files · $downloaded / $total MiB"
                        } else {
                            "Downloading ${progress.fileName} · $downloaded / $total MiB"
                        }
                    }
                }
                visionModelReady = visionModelStore.isInstalled()
                visionModelStatus = "Sico-GUI vision bundle is ready offline"
            } catch (error: CancellationException) {
                visionModelStatus = "Vision download paused. Tap Download to resume safely."
                throw error
            } catch (error: IOException) {
                visionModelStatus = "Vision download failed. Verified partial files can be resumed."
                visionDownloadError = error.message ?: "Could not download the vision bundle"
            } finally {
                visionModelDownloading = false
                visionDownloadJob = null
            }
        }
    }

    private fun downloadSpeechModel() {
        downloadJob = lifecycleScope.launch {
            modelDownloading = true
            downloadProgress = 0f
            speechError = ""
            modelStatus = "Preparing verified model download…"
            try {
                modelStore.download { progress ->
                    withContext(Dispatchers.Main) {
                        downloadProgress =
                            progress.downloadedBytes.toFloat() / progress.totalBytes.toFloat()
                        val downloaded = progress.downloadedBytes / (1024 * 1024)
                        val total = progress.totalBytes / (1024 * 1024)
                        modelStatus = if (progress.fileName.isBlank()) {
                            "Checking existing files · $downloaded / $total MiB"
                        } else {
                            "Downloading ${progress.fileName} · $downloaded / $total MiB"
                        }
                    }
                }
                speechModelReady = modelStore.isInstalled()
                modelStatus = "Fluid Speech Pro is ready offline"
            } catch (error: CancellationException) {
                modelStatus = "Download paused. Tap Download to resume safely."
                throw error
            } catch (error: IOException) {
                modelStatus = "Model download failed. Verified partial files can be resumed."
                speechError = error.message ?: "Could not download the speech model"
            } finally {
                modelDownloading = false
                downloadJob = null
            }
        }
    }

    private fun startRecording() {
        speechError = ""
        transcript = ""
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            microphoneGranted = false
            requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val minimumBuffer = AudioRecord.getMinBufferSize(
            FluidSpeechModel.sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimumBuffer <= 0) {
            speechError = "This device could not configure microphone capture"
            return
        }

        val recorder = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(FluidSpeechModel.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minimumBuffer, FluidSpeechModel.sampleRate))
                .build()
        } catch (error: IllegalArgumentException) {
            speechError = error.message ?: "Could not initialize microphone capture"
            return
        } catch (error: SecurityException) {
            speechError = error.message ?: "Microphone permission is required"
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            speechError = "Microphone capture is unavailable on this device"
            return
        }
        try {
            recorder.startRecording()
        } catch (error: IllegalStateException) {
            recorder.release()
            speechError = error.message ?: "Could not start microphone capture"
            return
        } catch (error: SecurityException) {
            recorder.release()
            speechError = "Microphone permission is required"
            return
        }

        activeRecorder = recorder
        recordingRequested.set(true)
        isRecording = true
        isTranscribing = false
        speechStatus = "Recording · tap Stop and transcribe when finished (20-second limit)"
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        speechJob = lifecycleScope.launch {
            try {
                val samples = withContext(Dispatchers.IO) { readSamples(recorder) }
                recordingRequested.set(false)
                isRecording = false
                if (samples.isEmpty()) throw IOException("No audio was captured")

                isTranscribing = true
                speechStatus = "Transcribing locally…"
                val result = InferenceCoordinator.run {
                    LocalSpeechTranscriber(modelStore).transcribe(samples)
                }
                transcript = result
                speechStatus = if (result.isBlank()) {
                    "No speech detected. Try again in a quieter place."
                } else {
                    "Transcription complete · processed on this device"
                }
            } catch (error: IOException) {
                speechError = error.message ?: "Could not record or transcribe audio"
                speechStatus = "Transcription stopped"
            } catch (error: IllegalStateException) {
                speechError = error.message ?: "The local speech engine could not start"
                speechStatus = "Transcription stopped"
            } finally {
                recordingRequested.set(false)
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    try {
                        recorder.stop()
                    } catch (error: IllegalStateException) {
                        if (speechError.isBlank()) {
                            speechError = error.message ?: "Could not stop microphone capture cleanly"
                        }
                    }
                }
                recorder.release()
                if (activeRecorder === recorder) activeRecorder = null
                isRecording = false
                isTranscribing = false
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                speechJob = null
            }
        }
    }

    private suspend fun readSamples(recorder: AudioRecord): FloatArray {
        val samples = FloatArray(FluidSpeechModel.sampleRate * 20)
        val shortBuffer = ShortArray(2_048)
        var sampleCount = 0
        while (recordingRequested.get() && sampleCount < samples.size) {
            val requested = minOf(shortBuffer.size, samples.size - sampleCount)
            val count = recorder.read(shortBuffer, 0, requested, AudioRecord.READ_BLOCKING)
            if (count < 0) {
                if (!recordingRequested.get()) break
                throw IOException("Microphone capture failed (AudioRecord error $count)")
            }
            for (index in 0 until count) {
                samples[sampleCount++] = shortBuffer[index] / 32768.0f
            }
        }
        return samples.copyOf(sampleCount)
    }

    private fun stopRecording() {
        recordingRequested.set(false)
        val recorder = activeRecorder ?: return
        if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            try {
                recorder.stop()
            } catch (error: IllegalStateException) {
                speechError = error.message ?: "Could not stop microphone capture"
            }
        }
        isRecording = false
        isTranscribing = true
        speechStatus = "Transcribing locally…"
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openBatterySettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                "package:$packageName".toUri(),
            ),
        )
    }

    private fun openProject() {
        startActivity(
            Intent(
                Intent.ACTION_VIEW,
                "https://github.com/romanvrable/Nachtsprung".toUri(),
            ),
        )
    }
}
