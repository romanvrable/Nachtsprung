package io.github.romanvrable.localskydive.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenshotSizeTest {
    @Test
    fun fitsPortraitAndLandscapeWithoutUpscaling() {
        assertEquals(576 to 1280, screenshotSize(1080, 2400))
        assertEquals(1280 to 960, screenshotSize(2400, 1800))
        assertEquals(800 to 600, screenshotSize(800, 600))
    }

    @Test
    fun veryLongScreenshotsKeepBothDimensionsPositive() {
        assertEquals(1 to 1280, screenshotSize(32, Int.MAX_VALUE))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidDimensionsAreRejectedBeforeDecoding() {
        screenshotSize(0, 800)
    }
}
