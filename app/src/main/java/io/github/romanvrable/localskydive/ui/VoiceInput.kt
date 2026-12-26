package io.github.romanvrable.localskydive.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.inference.InferenceCoordinator
import io.github.romanvrable.localskydive.speech.FluidSpeechModel
import io.github.romanvrable.localskydive.speech.FluidSpeechModelStore
import io.github.romanvrable.localskydive.speech.LocalSpeechTranscriber
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Records after a tap on the mic and hands the words straight to the text field that asked. */
internal class VoiceInput(private val activity: ComponentActivity) : DefaultLifecycleObserver {
    var recording by mutableStateOf(false)
        private set
    var transcribing by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    /** The field that asked last, so only it shows the recording state. */
    var owner by mutableStateOf("")
        private set
    val busy get() = recording || transcribing

    private val store by lazy { FluidSpeechModelStore(activity.applicationContext) }
    private val requested = AtomicBoolean(false)
    private var recorder: AudioRecord? = null
    private var target: (String) -> Unit = {}

    private val permission = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) start() else error = activity.getString(R.string.voice_no_permission)
    }

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onStop(owner: LifecycleOwner) = stop()

    fun toggle(field: String, onText: (String) -> Unit) {
        if (recording) {
            stop()
            return
        }
        if (transcribing) return
        owner = field
        target = onText
        error = ""
        if (hasPermission()) start() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun stop() {
        requested.set(false)
        val active = recorder ?: return
        if (active.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            try {
                active.stop()
            } catch (_: IllegalStateException) {
                // Already stopped by the recording loop.
            }
        }
    }

    private fun hasPermission() = ContextCompat.checkSelfPermission(
        activity,
        Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    private fun start() {
        // The permission result can arrive twice if the mic is tapped again quickly.
        if (busy || !hasPermission()) return
        val audio = try {
            openRecorder()
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: SecurityException) {
            null
        }
        if (audio == null) {
            error = activity.getString(R.string.voice_unavailable)
            return
        }
        recorder = audio
        requested.set(true)
        recording = true
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        activity.lifecycleScope.launch {
            try {
                val samples = withContext(Dispatchers.IO) { read(audio) }
                recording = false
                if (samples.isEmpty()) throw IOException("No audio")
                transcribing = true
                val text = InferenceCoordinator.run { LocalSpeechTranscriber(store).transcribe(samples) }
                if (text.isBlank()) {
                    error = activity.getString(R.string.voice_nothing_heard)
                } else {
                    target(text.trim())
                }
            } catch (_: IOException) {
                error = activity.getString(R.string.voice_failed)
            } catch (_: IllegalStateException) {
                error = activity.getString(R.string.voice_failed)
            } catch (_: LinkageError) {
                error = activity.getString(R.string.voice_failed)
            } finally {
                requested.set(false)
                if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop()
                audio.release()
                if (recorder === audio) recorder = null
                recording = false
                transcribing = false
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun openRecorder(): AudioRecord? {
        // Checked inline so lint can see it guards AudioRecord.
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val rate = FluidSpeechModel.sampleRate
        val minimumBuffer = AudioRecord.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimumBuffer <= 0) return null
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
        return try {
            check(audio.state == AudioRecord.STATE_INITIALIZED)
            audio.startRecording()
            audio
        } catch (error: IllegalStateException) {
            audio.release()
            throw error
        }
    }

    private fun read(audio: AudioRecord): FloatArray {
        val samples = FloatArray(FluidSpeechModel.sampleRate * 20)
        val buffer = ShortArray(2_048)
        var count = 0
        while (requested.get() && count < samples.size) {
            val read = audio.read(
                buffer,
                0,
                minOf(buffer.size, samples.size - count),
                AudioRecord.READ_BLOCKING,
            )
            if (read < 0) {
                if (!requested.get()) break
                throw IOException("AudioRecord error $read")
            }
            for (index in 0 until read) samples[count++] = buffer[index] / 32768f
        }
        return samples.copyOf(count)
    }
}
