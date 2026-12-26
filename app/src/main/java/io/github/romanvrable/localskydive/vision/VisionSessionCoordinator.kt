package io.github.romanvrable.localskydive.vision

import io.github.romanvrable.localskydive.inference.InferenceCoordinator
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal class VisionSessionCoordinator {
    suspend fun <T> run(
        begin: () -> Unit,
        load: () -> Unit,
        infer: suspend () -> T,
        release: () -> Unit,
        onModelLoaded: suspend () -> Unit,
    ): T = InferenceCoordinator.run {
        coroutineContext.ensureActive()
        begin()
        try {
            coroutineContext.ensureActive()
            load()
            coroutineContext.ensureActive()
            onModelLoaded()
            coroutineContext.ensureActive()
            infer()
        } finally {
            release()
        }
    }
}
