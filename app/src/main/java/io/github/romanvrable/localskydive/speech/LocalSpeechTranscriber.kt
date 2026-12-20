package io.github.romanvrable.localskydive.speech

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig

internal class LocalSpeechTranscriber(private val modelStore: FluidSpeechModelStore) {
    fun transcribe(samples: FloatArray): String {
        require(samples.isNotEmpty()) { "No recorded audio to transcribe" }
        val modelConfig = OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(
                encoder = modelStore.modelPath("encoder-model.int8.onnx"),
                decoder = modelStore.modelPath("decoder.int8.onnx"),
                joiner = modelStore.modelPath("joiner.int8.onnx"),
            ),
            tokens = modelStore.modelPath("vocab.txt"),
            numThreads = 4,
            provider = "cpu",
            modelType = FluidSpeechModel.modelType,
        )
        val recognizer = OfflineRecognizer(
            config = OfflineRecognizerConfig(modelConfig = modelConfig),
        )
        try {
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(samples, FluidSpeechModel.sampleRate)
                recognizer.decode(stream)
                return recognizer.getResult(stream).text
            } finally {
                stream.release()
            }
        } finally {
            recognizer.release()
        }
    }
}
