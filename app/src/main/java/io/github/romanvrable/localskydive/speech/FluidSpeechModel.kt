package io.github.romanvrable.localskydive.speech

import android.content.Context
import io.github.romanvrable.localskydive.model.ModelDownloadProgress
import io.github.romanvrable.localskydive.model.PinnedModelArtifact
import io.github.romanvrable.localskydive.model.VerifiedModelBundleStore
import io.github.romanvrable.localskydive.model.isTrustedModelDownloadUrl
import java.net.URL

internal data class ModelFileSpec(
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
)

internal object FluidSpeechModel {
    const val revision = "fa588e9f87f1b9ad0ca2e2d8f7eaf84dc3803581"
    const val modelType = "nemo_transducer"
    const val sampleRate = 16_000

    private const val repository = "FluidVoice-Labs/fluid-speech-pro-onnx"

    val files = listOf(
        ModelFileSpec(
            "encoder-model.int8.onnx",
            955_592,
            "07ad77459bd3bb165c2c53e978ed1dfd64c6e129b18af2ec5ee38343be1d4451",
        ),
        ModelFileSpec(
            "encoder-model.int8.onnx.data",
            745_971_712,
            "d2f8bfbb1fa399f207cde85aa3fabee0d67f6730cb31cbf31832c10de69f9c3c",
        ),
        ModelFileSpec(
            "decoder.int8.onnx",
            4_797,
            "0bd3e225124a8a90373e500f62516270fd85fdf42237aa569489b232d21cac08",
        ),
        ModelFileSpec(
            "decoder.int8.onnx.data",
            47_251_456,
            "632c3cbf59d3e52d2f7f4dda3bf8e28c045f7a3bb3dbef0f44529ba63926efaa",
        ),
        ModelFileSpec(
            "joiner.int8.onnx",
            2_754,
            "c0e995b659ed5e15fc0c38408ee56cd9a03e6d3329f304c32b9d5017c8cdd381",
        ),
        ModelFileSpec(
            "joiner.int8.onnx.data",
            6_564_352,
            "7473427ab99417fae8cf7025ba11507cb5dcc223194bae2f79064dde0936d0af",
        ),
        ModelFileSpec(
            "vocab.txt",
            93_939,
            "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
        ),
        ModelFileSpec(
            "LICENSE",
            18_657,
            "9ba9550ad48438d0836ddab3da480b3b69ffa0aac7b7878b5a0039e7ab429411",
        ),
        ModelFileSpec(
            "NOTICE",
            451,
            "fb46bca8b337792a755ec6c77e0e33ebd27d181f46540e4b88382d179942625c",
        ),
    )

    val totalBytes: Long = files.sumOf(ModelFileSpec::sizeBytes)

    fun urlFor(file: ModelFileSpec): URL =
        URL("https://huggingface.co/$repository/resolve/$revision/${file.name}")

    fun isTrustedDownloadUrl(url: URL): Boolean =
        isTrustedModelDownloadUrl(url, setOf("huggingface.co", "hf.co"))
}

internal class FluidSpeechModelStore(context: Context) {
    private val store = VerifiedModelBundleStore(
        context = context,
        directoryName = "fluid-speech-pro-int8",
        revision = FluidSpeechModel.revision,
        artifacts = FluidSpeechModel.files.map { spec ->
            PinnedModelArtifact(
                name = spec.name,
                sizeBytes = spec.sizeBytes,
                sha256 = spec.sha256,
                url = FluidSpeechModel.urlFor(spec),
            )
        },
        trustedDomains = setOf("huggingface.co", "hf.co"),
    )

    fun isInstalled(): Boolean = store.isInstalled()

    fun modelPath(name: String): String = store.path(name)

    suspend fun download(onProgress: suspend (ModelDownloadProgress) -> Unit) =
        store.download(onProgress)
}
