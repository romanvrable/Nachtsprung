package io.github.romanvrable.localskydive.inference

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object InferenceCoordinator {
    private val mutex = Mutex()

    suspend fun <T> run(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            coroutineContext.ensureActive()
            block()
        }
    }
}
