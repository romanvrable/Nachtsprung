package io.github.romanvrable.localskydive.vision

import io.github.romanvrable.localskydive.inference.InferenceCoordinator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionSessionCoordinatorTest {
    @Test
    fun releasesPartiallyLoadedModelWhenLoadFails() = runBlocking {
        val events = mutableListOf<String>()
        try {
            VisionSessionCoordinator().run(
                begin = { events += "begin" },
                load = { events += "load"; error("Not enough memory") },
                infer = { events += "infer"; "unexpected" },
                release = { events += "release" },
                onModelLoaded = {},
            )
            error("Expected model load failure")
        } catch (error: IllegalStateException) {
            assertEquals("Not enough memory", error.message)
        }
        assertEquals(listOf("begin", "load", "release"), events)
    }

    @Test
    fun cancellationDuringLoadReleasesWithoutStartingInference() = runBlocking {
        val enteredLoad = CompletableDeferred<Unit>()
        val leaveLoad = CountDownLatch(1)
        val released = AtomicBoolean()
        val inferred = AtomicBoolean()
        val session = async {
            VisionSessionCoordinator().run(
                begin = {},
                load = {
                    enteredLoad.complete(Unit)
                    check(leaveLoad.await(5, TimeUnit.SECONDS))
                },
                infer = { inferred.set(true); "unexpected" },
                release = { released.set(true) },
                onModelLoaded = {},
            )
        }
        try {
            enteredLoad.await()
            session.cancel()
        } finally {
            leaveLoad.countDown()
            session.join()
        }
        assertTrue(released.get())
        assertFalse(inferred.get())
    }

    @Test
    fun cancelledQueuedSessionCannotUnloadAnotherActiveModel() = runBlocking {
        val coordinator = VisionSessionCoordinator()
        val enteredLoad = CompletableDeferred<Unit>()
        val leaveLoad = CountDownLatch(1)
        val queuedReleased = AtomicBoolean()
        val first = async {
            coordinator.run(
                begin = {},
                load = {
                    enteredLoad.complete(Unit)
                    check(leaveLoad.await(5, TimeUnit.SECONDS))
                },
                infer = { "first result" },
                release = {},
                onModelLoaded = {},
            )
        }
        try {
            enteredLoad.await()
            val queued = async {
                coordinator.run(
                    begin = { error("Queued session must not start") },
                    load = {},
                    infer = { "unexpected" },
                    release = { queuedReleased.set(true) },
                    onModelLoaded = {},
                )
            }
            queued.cancelAndJoin()
        } finally {
            leaveLoad.countDown()
        }
        assertEquals("first result", first.await())
        assertFalse(queuedReleased.get())
    }

    @Test
    fun speechInferenceWaitsUntilVisionModelIsReleased() = runBlocking {
        val visionLoaded = CompletableDeferred<Unit>()
        val releaseVision = CountDownLatch(1)
        val speechEntered = CompletableDeferred<Unit>()
        val vision = async {
            VisionSessionCoordinator().run(
                begin = {},
                load = { visionLoaded.complete(Unit) },
                infer = { "vision result" },
                release = { check(releaseVision.await(5, TimeUnit.SECONDS)) },
                onModelLoaded = {},
            )
        }
        try {
            visionLoaded.await()
            val speech = async {
                InferenceCoordinator.run { speechEntered.complete(Unit) }
            }
            assertNull(withTimeoutOrNull(100) { speechEntered.await() })
            releaseVision.countDown()
            assertEquals("vision result", vision.await())
            speech.await()
            assertTrue(speechEntered.isCompleted)
        } finally {
            releaseVision.countDown()
            vision.cancelAndJoin()
        }
    }
}
