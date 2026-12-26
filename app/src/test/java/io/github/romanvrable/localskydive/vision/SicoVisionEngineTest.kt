package io.github.romanvrable.localskydive.vision

import io.github.romanvrable.localskydive.agent.AgentAction
import io.github.romanvrable.localskydive.agent.SicoProtocol
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

class SicoVisionEngineTest {
    // A 128x128 PNG with a blue rectangle on white at x 16..111, y 40..87. No text.
    private val screenshot = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAIAAAACAAQMAAAD58POIAAAABlBMVEX///8AUMh6xsSoAAAA" +
            "IElEQVR42mNgGAWjYEiA/0hgVGBUYFQAv8AoGAWDHgAAB2k930adrlQAAAAASUVORK5CYII=",
    )

    private val models: File
        get() {
            val directory = System.getenv("SICO_MODEL_DIR")
            assumeNotNull(directory)
            return File(requireNotNull(directory))
        }

    @Test
    fun pickerQuestionAndScreenshotReachTheRealModelTogether() = runBlocking {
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

    @Test
    fun agentStepsUseTheHarnessPromptAndReuseTheSystemTurn() = runBlocking {
        val request = SicoRequest(
            systemPrompt = File("src/main/assets/${SicoProtocol.SYSTEM_PROMPT_ASSET}").readText(),
            textBeforeImage = SicoProtocol.userPrompt("Tap the blue rectangle", emptyList()),
            thinking = true,
            maxTokens = 1536,
        )
        val marks = mutableListOf<Boolean>()
        val replies = SicoVisionEngine.withModel(
            SicoVisionEngine.nextRequestId(),
            models.resolve(SicoVisionModel.modelFileName).absolutePath,
            models.resolve(SicoVisionModel.projectorFileName).absolutePath,
            File("build/sico-host/bin").absolutePath,
            // The host has no OpenCL, so this runs on the CPU while the GPU mark is still kept.
            EngineOptions(useGpu = true, onGpuUse = marks::add),
        ) { session ->
            List(2) {
                val started = System.nanoTime()
                session.generate(screenshot, request).also { reply ->
                    println("Step ${it + 1}: ${(System.nanoTime() - started) / 1_000_000} ms\n$reply")
                }
            }
        }
        // Load, each request and unload are marked, and nothing in between.
        assertEquals(List(4) { listOf(true, false) }.flatten(), marks)
        // The second request restores the saved system turn and must behave like a fresh one.
        assertEquals(replies[0], replies[1])
        val action = SicoProtocol.parseReply(replies[0]).action
        assertTrue(
            replies[0],
            action is AgentAction.Click && action.point.x in 125..875 && action.point.y in 312..688,
        )
    }

    @Test
    fun aKeptModelAnswersTheSameAfterAStoppedRequest() = runBlocking {
        val request = SicoRequest(
            systemPrompt = File("src/main/assets/${SicoProtocol.SYSTEM_PROMPT_ASSET}").readText(),
            textBeforeImage = SicoProtocol.userPrompt("Tap the blue rectangle", emptyList()),
            thinking = true,
            maxTokens = 1536,
        )
        var loads = 0
        suspend fun ask(id: Long, progress: SicoProgress? = null) = SicoVisionEngine.withModel(
            id,
            models.resolve(SicoVisionModel.modelFileName).absolutePath,
            models.resolve(SicoVisionModel.projectorFileName).absolutePath,
            File("build/sico-host/bin").absolutePath,
            EngineOptions(keepLoadedMillis = 60_000, useGpu = true, onGpuUse = { if (it) loads++ }),
        ) { it.generate(screenshot, request, progress) }

        val fresh = ask(SicoVisionEngine.nextRequestId())
        val stopped = SicoVisionEngine.nextRequestId()
        val stopAfterFirstWords = object : SicoProgress {
            override fun onImageRead(millis: Long, tokens: Int) = Unit
            override fun onReply(text: String) = SicoVisionEngine.cancel(stopped)
            override fun onFinished(promptMillis: Long, replyMillis: Long, tokens: Int) = Unit
        }
        assertTrue(runCatching { ask(stopped, stopAfterFirstWords) }.isFailure)
        assertEquals(fresh, ask(SicoVisionEngine.nextRequestId()))
        // One load, then one GPU mark per request: the model was never loaded again.
        assertEquals(1 + 3, loads)
        SicoVisionEngine.release()
    }

    @Test
    fun laterSessionsReuseTheSavedInstructions() = runBlocking {
        val cache = Files.createTempDirectory("sico-state").toFile()
        val request = SicoRequest(
            systemPrompt = File("src/main/assets/${SicoProtocol.SYSTEM_PROMPT_ASSET}").readText(),
            textBeforeImage = SicoProtocol.userPrompt("Tap the blue rectangle", emptyList()),
            thinking = true,
            maxTokens = 1536,
        )
        suspend fun step() = SicoVisionEngine.withModel(
            SicoVisionEngine.nextRequestId(),
            models.resolve(SicoVisionModel.modelFileName).absolutePath,
            models.resolve(SicoVisionModel.projectorFileName).absolutePath,
            File("build/sico-host/bin").absolutePath,
            EngineOptions(stateCache = cache.resolve("state-").absolutePath),
        ) { it.generate(screenshot, request) }

        val first = step()
        val saved = cache.listFiles().orEmpty().single()
        val written = saved.lastModified()
        assertEquals(first, step())
        assertEquals("The saved state was not reused", written, saved.lastModified())
        cache.deleteRecursively()
        Unit
    }
}
