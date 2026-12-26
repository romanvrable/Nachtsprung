package io.github.romanvrable.localskydive.vision

import android.content.Context
import io.github.romanvrable.localskydive.model.ModelDownloadProgress
import io.github.romanvrable.localskydive.model.PinnedModelArtifact
import io.github.romanvrable.localskydive.model.VerifiedModelBundleStore
import java.net.URL

internal object SicoVisionModel {
    const val repository = "ggufvault/Sico-GUI-4B-GGUF"
    const val revision = "3ba4332b335146c452d2997c4fd27ac116ef375a"
    const val modelFileName = "Sico-GUI-4B-Q4_K_M.gguf"
    const val projectorFileName = "mmproj-Sico-GUI-4B-Q8_0.gguf"

    val artifacts = listOf(
        PinnedModelArtifact(
            name = modelFileName,
            sizeBytes = 2_895_208_000,
            sha256 = "dd7ee2788c6f5b3e96b544c7062ebe4070ff907e40c9fdb0e625a9307ae80b30",
            url = artifactUrl(modelFileName),
        ),
        PinnedModelArtifact(
            name = projectorFileName,
            sizeBytes = 366_894_720,
            sha256 = "351228b028068cbe3f0be685ccd4e19992b6ca4f0ab567bbd25ab64d32bfcf5e",
            url = artifactUrl(projectorFileName),
        ),
    )

    val totalBytes: Long = artifacts.sumOf(PinnedModelArtifact::sizeBytes)

    private fun artifactUrl(fileName: String): URL =
        URL("https://huggingface.co/$repository/resolve/$revision/$fileName")
}

internal class SicoVisionModelStore(context: Context) {
    private val store = VerifiedModelBundleStore(
        context = context,
        directoryName = "sico-gui-4b-q4",
        revision = SicoVisionModel.revision,
        artifacts = SicoVisionModel.artifacts,
        trustedDomains = setOf("huggingface.co", "hf.co"),
    )

    fun isInstalled(): Boolean = store.isInstalled()

    fun modelPath(name: String): String = store.path(name)

    suspend fun download(onProgress: suspend (ModelDownloadProgress) -> Unit) =
        store.download(onProgress)
}
