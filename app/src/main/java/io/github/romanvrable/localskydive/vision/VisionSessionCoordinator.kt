package io.github.romanvrable.localskydive.vision

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class VisionSessionCoordinator {
    private val mutex = Mutex()

    suspend fun run(
        begin: () -> Unit,
        load: () -> Unit,
        infer: () -> String,
        release: () -> Unit,
        onModelLoaded: suspend () -> Unit,
    ): String = withContext(Dispatchers.IO) {
        mutex.withLock {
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
}
