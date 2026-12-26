package io.github.romanvrable.localskydive.vision

import io.github.romanvrable.localskydive.model.isTrustedModelDownloadUrl
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SicoVisionModelTest {
    @Test
    fun manifestPinsBothExperimentalModelArtifacts() {
        assertEquals("ggufvault/Sico-GUI-4B-GGUF", SicoVisionModel.repository)
        assertTrue(SicoVisionModel.revision.matches(Regex("[0-9a-f]{40}")))
        assertEquals(2, SicoVisionModel.artifacts.size)
        assertEquals(3_262_102_720L, SicoVisionModel.totalBytes)
        assertTrue(SicoVisionModel.artifacts.all {
            it.url.toString().contains("/resolve/${SicoVisionModel.revision}/") &&
                it.sha256.matches(Regex("[0-9a-f]{64}"))
        })
    }

    @Test
    fun modelDownloadsRejectNonHttpsAndUntrustedHosts() {
        val trustedDomains = setOf("huggingface.co", "hf.co")

        assertTrue(
            isTrustedModelDownloadUrl(
                URL("https://us.aws.cdn.hf.co/model"),
                trustedDomains,
            ),
        )
        assertFalse(
            isTrustedModelDownloadUrl(
                URL("http://huggingface.co/model"),
                trustedDomains,
            ),
        )
        assertFalse(
            isTrustedModelDownloadUrl(
                URL("https://huggingface.co.attacker.test/model"),
                trustedDomains,
            ),
        )
    }
}
