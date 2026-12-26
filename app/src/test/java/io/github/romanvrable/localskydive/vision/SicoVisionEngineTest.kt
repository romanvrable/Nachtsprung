package io.github.romanvrable.localskydive.vision

import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

class SicoVisionEngineTest {
    @Test
    fun pickerQuestionAndScreenshotReachTheRealModelTogether() = runBlocking {
        val directory = System.getenv("SICO_MODEL_DIR")
        assumeNotNull(directory)
        val models = File(requireNotNull(directory))
        // A 128x128 PNG with a blue rectangle on white. No text or screen labels.
        val screenshot = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAIAAAACAAQMAAAD58POIAAAABlBMVEX///8AUMh6xsSoAAAA" +
                "IElEQVR42mNgGAWjYEiA/0hgVGBUYFQAv8AoGAWDHgAAB2k930adrlQAAAAASUVORK5CYII=",
        )
        val response = SicoVisionEngine.analyze(
            requestId = SicoVisionEngine.nextRequestId(),
            modelPath = models.resolve(SicoVisionModel.modelFileName).absolutePath,
            projectorPath = models.resolve(SicoVisionModel.projectorFileName).absolutePath,
            backendDirectory = File("build/sico-host/bin").absolutePath,
            image = screenshot,
            task = ScreenAnalysisMode.ASK.instruction + "\nUser request: What color is the rectangle in the center?",
            accessibilityLabels = "",
            onModelLoaded = {},
        )
        assertTrue(response, response.contains("blue", ignoreCase = true))
    }
}
