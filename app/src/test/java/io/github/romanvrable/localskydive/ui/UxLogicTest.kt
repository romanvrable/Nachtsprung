package io.github.romanvrable.localskydive.ui

import io.github.romanvrable.localskydive.model.storageShortfall
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UxLogicTest {
    @Test
    fun sizesRoundUpSoAShortfallIsNeverUnderstated() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            assertEquals("1 MB", formatBytes(1))
            assertEquals("999 MB", formatBytes(999_000_000))
            assertEquals("1.3 GB", formatBytes(1_200_000_001))
            assertEquals("3.3 GB", formatBytes(3_262_102_720))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun shortfallIncludesTheSpareRoom() {
        val spare = 100L * 1024 * 1024
        assertEquals(2_000 + spare, storageShortfall(3_000, 1_000))
        assertEquals(0, storageShortfall(3_000, 3_000 + spare))
    }

    @Test
    fun etaNeedsSomeHistoryAndRestartsWhenProgressFallsBack() {
        val eta = EtaEstimator()
        assertNull(eta.add(0, 0, 100_000))
        assertNull(eta.add(1_000, 1_000, 100_000))
        assertEquals(96L, eta.add(4_000, 4_000, 100_000))
        assertNull(eta.add(5_000, 0, 100_000))
    }

    @Test
    fun hudReadsStepActivityAndLastAction() {
        val progress = RunProgress()
            .status("Step 3: looking at the screen…")
            .stepLine("2. Open the menu → Tap")

        assertEquals(3, progress.step)
        assertEquals("Looking at the screen…", progress.activity)
        assertEquals("Open the menu → Tap", progress.lastAction)
        assertEquals(3, progress.status("Stopping…").step)
    }

    @Test
    fun pickerSetupSkipsPhoneControl() {
        assertEquals(SetupStep.PHONE_CONTROL, nextSetupStep(SetupStep.WELCOME, controlEdition = true))
        assertEquals(SetupStep.DOWNLOAD, nextSetupStep(SetupStep.WELCOME, controlEdition = false))
        assertEquals(SetupStep.DONE, nextSetupStep(SetupStep.FIRST_TASK, controlEdition = true))
    }

    @Test
    fun backNeverReturnsToPhoneControlThatIsAlreadyOn() {
        fun back(step: SetupStep, enabled: Boolean, repairing: Boolean = false) =
            previousSetupStep(step, controlEdition = true, controlEnabled = enabled, repairing = repairing)

        assertNull(back(SetupStep.WELCOME, enabled = false))
        assertEquals(SetupStep.PHONE_CONTROL, back(SetupStep.DOWNLOAD, enabled = false))
        assertEquals(SetupStep.WELCOME, back(SetupStep.DOWNLOAD, enabled = true))
        assertEquals(SetupStep.DONE, back(SetupStep.PHONE_CONTROL, enabled = false, repairing = true))
    }

    @Test
    fun setupResumesWhereItWasLeftAndSkipsWorkingInstalls() {
        assertEquals(SetupStep.WELCOME, firstSetupStep(null, working = false))
        assertEquals(SetupStep.DONE, firstSetupStep(null, working = true))
        assertEquals(SetupStep.EXTRAS, firstSetupStep("EXTRAS", working = true))
    }
}
