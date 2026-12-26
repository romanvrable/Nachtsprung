package io.github.romanvrable.localskydive.model

import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class VerifiedModelBundleStoreTest {
    @Test
    fun bundleInstancesShareAProcessWideDownloadLock() {
        val directory = File("/data/user/0/io.github.romanvrable.localskydive/files/models/test")

        assertSame(
            ModelBundleDownloadLocks.forDirectory(directory),
            ModelBundleDownloadLocks.forDirectory(File(directory.absolutePath)),
        )
        assertNotSame(
            ModelBundleDownloadLocks.forDirectory(directory),
            ModelBundleDownloadLocks.forDirectory(File("$directory.other")),
        )
    }

    @Test
    fun bundleDownloadLockSerializesWorkers() = runBlocking {
        val directory = File(
            "/data/user/0/io.github.romanvrable.localskydive/files/models/" +
                "serialization-test",
        )
        var activeWorkers = 0
        var maximumActiveWorkers = 0

        val workers = List(2) {
            launch {
                withModelBundleDownloadLock(directory) {
                    activeWorkers++
                    maximumActiveWorkers = maxOf(maximumActiveWorkers, activeWorkers)
                    delay(10)
                    activeWorkers--
                }
            }
        }
        workers.joinAll()

        assertEquals(1, maximumActiveWorkers)
    }

    @Test
    fun cancelledWorkerRetainsLockUntilBlockingStreamReturns() = runBlocking {
        val directory = File(
            "/data/user/0/io.github.romanvrable.localskydive/files/models/" +
                "cancellation-test",
        )
        val firstStreamStarted = CompletableDeferred<Unit>()
        val releaseFirstStream = CountDownLatch(1)
        val secondStreamStarted = CompletableDeferred<Unit>()
        var first: Job? = null
        var second: Job? = null

        try {
            first = launch {
                withModelBundleDownloadLock(directory) {
                    withContext(Dispatchers.IO) {
                        firstStreamStarted.complete(Unit)
                        releaseFirstStream.await()
                    }
                }
            }

            withTimeout(1_000) { firstStreamStarted.await() }
            first?.cancel()

            second = launch {
                withModelBundleDownloadLock(directory) {
                    secondStreamStarted.complete(Unit)
                }
            }

            assertNull(
                withTimeoutOrNull(100) {
                    secondStreamStarted.await()
                },
            )
            releaseFirstStream.countDown()
            withTimeout(1_000) { first?.join() }
            withTimeout(1_000) { secondStreamStarted.await() }
        } finally {
            releaseFirstStream.countDown()
            first?.join()
            if (second != null) {
                withTimeout(1_000) { second?.join() }
            }
        }
    }
}
