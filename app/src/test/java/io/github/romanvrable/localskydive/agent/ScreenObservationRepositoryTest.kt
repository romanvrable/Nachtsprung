package io.github.romanvrable.localskydive.agent

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenObservationRepositoryTest {
    @After
    fun clear() = ScreenObservationRepository.clear()

    @Test
    fun rejectsOverlappingCaptures() {
        assertNotNull(ScreenObservationRepository.beginCapture())
        assertNull(ScreenObservationRepository.beginCapture())
        assertTrue(ScreenObservationRepository.captureInProgress.value)
    }

    @Test
    fun clearInvalidatesCallbacksAlreadyInFlight() {
        val old = requireNotNull(ScreenObservationRepository.beginCapture())
        ScreenObservationRepository.clear()
        ScreenObservationRepository.completeCapture(old, Result.failure(error()))
        assertFalse(ScreenObservationRepository.captureInProgress.value)
        assertTrue(ScreenObservationRepository.error.value.isEmpty())
    }

    @Test
    fun cancellingDecodeReleasesOnlyItsOwnCapture() {
        val first = requireNotNull(ScreenObservationRepository.beginCapture())
        ScreenObservationRepository.cancelCapture(first)
        assertFalse(ScreenObservationRepository.captureInProgress.value)
        assertTrue(ScreenObservationRepository.error.value.isEmpty())
        val second = requireNotNull(ScreenObservationRepository.beginCapture())
        ScreenObservationRepository.cancelCapture(first)
        assertTrue(ScreenObservationRepository.captureInProgress.value)
        ScreenObservationRepository.completeCapture(second, Result.failure(error()))
        assertFalse(ScreenObservationRepository.captureInProgress.value)
    }

    @Test
    fun oldCallbackCannotEndNewCapture() {
        val old = requireNotNull(ScreenObservationRepository.beginCapture())
        ScreenObservationRepository.clear()
        val current = requireNotNull(ScreenObservationRepository.beginCapture())
        ScreenObservationRepository.completeCapture(old, Result.failure(error()))
        assertTrue(ScreenObservationRepository.captureInProgress.value)
        ScreenObservationRepository.completeCapture(current, Result.failure(error()))
        assertFalse(ScreenObservationRepository.captureInProgress.value)
        assertTrue(ScreenObservationRepository.error.value.isNotEmpty())
    }

    private fun error() = IllegalStateException("Capture denied")
}
