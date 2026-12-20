package io.github.romanvrable.localskydive.speech

import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FluidSpeechModelTest {
    @Test
    fun manifestPinsAllArtifactsAndIncludesAttribution() {
        assertTrue(FluidSpeechModel.revision.matches(Regex("[0-9a-f]{40}")))
        assertEquals(800_863_710L, FluidSpeechModel.totalBytes)
        assertTrue(FluidSpeechModel.files.any { it.name == "LICENSE" })
        assertTrue(FluidSpeechModel.files.any { it.name == "NOTICE" })
        assertTrue(FluidSpeechModel.files.all { it.sha256.matches(Regex("[0-9a-f]{64}")) })
    }

    @Test
    fun modelUrlsArePinnedToTheExpectedRevision() {
        val url = FluidSpeechModel.urlFor(
            FluidSpeechModel.files.first { it.name == "encoder-model.int8.onnx" },
        )

        assertEquals(
            "https://huggingface.co/FluidVoice-Labs/fluid-speech-pro-onnx/" +
                "resolve/${FluidSpeechModel.revision}/encoder-model.int8.onnx",
            url.toString(),
        )
    }

    @Test
    fun redirectsAllowOnlyHttpsHuggingFaceHosts() {
        assertTrue(FluidSpeechModel.isTrustedDownloadUrl(URL("https://huggingface.co/model")))
        assertTrue(FluidSpeechModel.isTrustedDownloadUrl(URL("https://us.aws.cdn.hf.co/model")))
        assertFalse(FluidSpeechModel.isTrustedDownloadUrl(URL("http://huggingface.co/model")))
        assertFalse(FluidSpeechModel.isTrustedDownloadUrl(URL("https://huggingface.co.attacker.test/model")))
    }
}
