package io.github.romanvrable.localskydive.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import io.github.romanvrable.localskydive.inference.InferenceCoordinator
import io.github.romanvrable.localskydive.speech.FluidSpeechModel
import io.github.romanvrable.localskydive.speech.FluidSpeechModelStore
import io.github.romanvrable.localskydive.speech.LocalSpeechTranscriber
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LocalRecognitionService : RecognitionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val recording = AtomicBoolean()
    @Volatile private var recorder: AudioRecord? = null
    private var job: Job? = null

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        if (job != null) {
            listener.reportError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            listener.reportError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            return
        }
        val store = FluidSpeechModelStore(applicationContext)
        if (!store.isInstalled()) {
            listener.reportError(SpeechRecognizer.ERROR_SERVER)
            return
        }
        recording.set(true)
        job = scope.launch {
            try {
                notifyListener { listener.readyForSpeech(Bundle()) }
                val samples = withContext(Dispatchers.IO) { recordSamples() }
                notifyListener { listener.endOfSpeech() }
                if (samples.isEmpty()) {
                    listener.reportError(SpeechRecognizer.ERROR_NO_MATCH)
                    return@launch
                }
                val text = InferenceCoordinator.run {
                    LocalSpeechTranscriber(store).transcribe(samples)
                }
                if (text.isBlank()) {
                    listener.reportError(SpeechRecognizer.ERROR_NO_MATCH)
                } else {
                    notifyListener {
                        listener.results(
                            Bundle().apply {
                                putStringArrayList(
                                    SpeechRecognizer.RESULTS_RECOGNITION,
                                    arrayListOf(text),
                                )
                            },
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: SecurityException) {
                listener.reportError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            } catch (error: Exception) {
                listener.reportError(SpeechRecognizer.ERROR_SERVER)
            } catch (error: LinkageError) {
                listener.reportError(SpeechRecognizer.ERROR_SERVER)
            } finally {
                recording.set(false)
                job = null
            }
        }
    }

    private fun Callback.reportError(code: Int) {
        notifyListener { error(code) }
    }

    private inline fun notifyListener(action: () -> Unit) {
        try {
            action()
        } catch (_: RemoteException) {
            // A disconnected recognition client cannot receive another callback.
        }
    }

    override fun onStopListening(listener: Callback) {
        stopRecording()
    }

    override fun onCancel(listener: Callback) {
        stopRecording()
        job?.cancel()
    }

    override fun onDestroy() {
        stopRecording()
        scope.cancel()
        super.onDestroy()
    }

    private fun stopRecording() {
        recording.set(false)
        try {
            recorder?.stop()
        } catch (_: IllegalStateException) {
            // The worker may have already released the recorder.
        }
    }

    private fun recordSamples(): FloatArray {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Microphone permission is required")
        }
        val rate = FluidSpeechModel.sampleRate
        val minimumBuffer = AudioRecord.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minimumBuffer > 0) { "Microphone capture is unavailable" }
        val audio = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minimumBuffer, rate))
            .build()
        recorder = audio
        try {
            check(audio.state == AudioRecord.STATE_INITIALIZED)
            if (!recording.get()) return floatArrayOf()
            audio.startRecording()
            val samples = FloatArray(rate * 20)
            val buffer = ShortArray(1024)
            var count = 0
            while (recording.get() && count < samples.size) {
                val read = audio.read(
                    buffer,
                    0,
                    minOf(buffer.size, samples.size - count),
                    AudioRecord.READ_BLOCKING,
                )
                if (read < 0) {
                    check(!recording.get()) { "Microphone read failed" }
                    break
                }
                for (index in 0 until read) samples[count++] = buffer[index] / 32768f
            }
            return samples.copyOf(count)
        } finally {
            recorder = null
            try {
                audio.stop()
            } catch (_: IllegalStateException) {
                // Start or cancellation may have stopped recording already.
            }
            audio.release()
        }
    }
}
