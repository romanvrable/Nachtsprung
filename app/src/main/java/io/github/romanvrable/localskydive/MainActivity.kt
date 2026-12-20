package io.github.romanvrable.localskydive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import io.github.romanvrable.localskydive.accessibility.PhoneAccessibilityService
import io.github.romanvrable.localskydive.speech.FluidSpeechModel
import io.github.romanvrable.localskydive.speech.FluidSpeechModelStore
import io.github.romanvrable.localskydive.speech.LocalSpeechTranscriber
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var microphoneGranted by mutableStateOf(false)
    private var accessibilityEnabled by mutableStateOf(false)
    private var speechModelReady by mutableStateOf(false)
    private var modelDownloading by mutableStateOf(false)
    private var downloadProgress by mutableFloatStateOf(0f)
    private var modelStatus by mutableStateOf("Speech model download: about 763 MiB")
    private var isRecording by mutableStateOf(false)
    private var isTranscribing by mutableStateOf(false)
    private var speechStatus by mutableStateOf("Voice capture is off")
    private var transcript by mutableStateOf("")
    private var speechError by mutableStateOf("")

    private val modelStore by lazy { FluidSpeechModelStore(applicationContext) }
    private val recordingRequested = AtomicBoolean(false)
    private var activeRecorder: AudioRecord? = null
    private var downloadJob: Job? = null
    private var speechJob: Job? = null

    private val requestMicrophone = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        microphoneGranted = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshPermissions()
        speechModelReady = modelStore.isInstalled()
        if (speechModelReady) modelStatus = "Fluid Speech Pro is ready offline"
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("LocalSkydive", style = MaterialTheme.typography.headlineLarge)
                        Text(
                            "Speech recognition runs on this device. Audio is captured only " +
                                "while you hold a recording session open and is not uploaded.",
                            style = MaterialTheme.typography.bodyLarge,
                        )

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("1. Privacy", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Speech model files are downloaded from the pinned FluidVoice " +
                                        "Hugging Face release. Recorded audio and transcripts stay " +
                                        "on this device. Screen understanding and phone actions are " +
                                        "not implemented in this preview.",
                                )
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("2. Permissions", style = MaterialTheme.typography.titleMedium)
                                Text("Microphone: ${if (microphoneGranted) "granted" else "not granted"}")
                                Button(
                                    onClick = {
                                        requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
                                    },
                                    enabled = !microphoneGranted,
                                ) {
                                    Text(if (microphoneGranted) "Microphone ready" else "Allow microphone")
                                }
                                Text("Phone controls: ${if (accessibilityEnabled) "enabled" else "not enabled"}")
                                OutlinedButton(onClick = ::openAccessibilitySettings) {
                                    Text("Open Accessibility settings")
                                }
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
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
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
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
                                    enabled = speechModelReady && microphoneGranted && !isTranscribing,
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
                                }
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("5. Phone controls", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Accessibility overlay: " +
                                        if (accessibilityEnabled) "ready" else "waiting for permission",
                                )
                                Text("Screen understanding and automated actions: not available yet")
                                Spacer(Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = ::openBatterySettings) {
                                        Text("Battery settings")
                                    }
                                    OutlinedButton(onClick = ::openProject) {
                                        Text("Project")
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
        super.onStop()
    }

    private fun refreshPermissions() {
        microphoneGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        accessibilityEnabled = PhoneAccessibilityService.isEnabled(this)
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
                val result = withContext(Dispatchers.IO) {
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
                "https://github.com/romanvrable/LocalSkydive".toUri(),
            ),
        )
    }
}
