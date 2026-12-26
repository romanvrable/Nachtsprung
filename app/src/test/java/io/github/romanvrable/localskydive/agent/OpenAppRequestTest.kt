package io.github.romanvrable.localskydive.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class OpenAppRequestTest {
    private val apps = listOf("Clock", "Google Maps", "Camera", "Einstellungen")

    @Test
    fun findsOnlyAnExactInstalledAppName() {
        val expected = mapOf(
            "Open clock" to "Clock",
            "Please open the Camera app and take a photo" to "Camera",
            "open Google Maps, then search for Stephansplatz" to "Google Maps",
            "Öffne die Einstellungen" to "Einstellungen",
            "Start a 5 minute timer" to null,
            "Open Maps" to null,
            "Don't open clock" to null,
        )
        expected.forEach { (task, app) ->
            assertEquals(task, app, OpenAppRequest.match(task, apps)?.label)
        }
    }

    @Test
    fun knowsWhetherOpeningIsAllThatWasAsked() {
        fun onlyOpening(task: String) = OpenAppRequest.match(task, apps)?.onlyOpening

        assertEquals(true, onlyOpening("Open the clock app."))
        assertEquals(true, onlyOpening("open camera please"))
        assertEquals(false, onlyOpening("Open the Camera app and take a photo"))
        assertEquals(false, onlyOpening("open Google Maps, then search for Stephansplatz"))
    }
}
