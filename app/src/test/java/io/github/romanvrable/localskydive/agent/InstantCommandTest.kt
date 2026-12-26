package io.github.romanvrable.localskydive.agent

import io.github.romanvrable.localskydive.agent.InstantCommand.Page
import org.junit.Assert.assertEquals
import org.junit.Test

class InstantCommandTest {
    @Test
    fun understandsCommandsAndroidCanRunDirectly() {
        val expected = mapOf(
            "Turn on the flashlight" to InstantCommand.Torch(true),
            "Please switch the torch off." to InstantCommand.Torch(false),
            "Taschenlampe an" to InstantCommand.Torch(true),
            "Set a timer for 5 minutes" to InstantCommand.Timer(300),
            "start a ten minute timer" to InstantCommand.Timer(600),
            "timer 1 minute and 30 seconds" to InstantCommand.Timer(90),
            "Stelle einen Timer auf 2 Stunden" to InstantCommand.Timer(7200),
            "Set an alarm for 7:30 pm" to InstantCommand.Alarm(19, 30),
            "wake me up at 6 am" to InstantCommand.Alarm(6, 0),
            "Wecker um 7 Uhr" to InstantCommand.Alarm(7, 0),
            "Show my Wi-Fi settings" to InstantCommand.SettingsPage(Page.WIFI),
            "Open settings" to InstantCommand.SettingsPage(Page.ALL),
            "go to the home screen" to InstantCommand.Home,
            "Take a screenshot" to InstantCommand.Screenshot,
            "Go back" to InstantCommand.Back,
            "zurück" to InstantCommand.Back,
            "scroll down" to InstantCommand.Scroll(true),
            "Scroll nach oben" to InstantCommand.Scroll(false),
        )
        expected.forEach { (task, command) -> assertEquals(task, command, InstantCommand.parse(task)) }
    }

    @Test
    fun leavesAnythingMoreToTheModel() {
        val others = listOf(
            "Open Settings and turn on Dark theme",
            "Set a timer for 5 minutes and message Anna",
            "Is the flashlight on?",
            "Don't turn on the flashlight",
            "Set an alarm for 25:00",
            "Show my Wi-Fi password",
            "Send a timer to Max",
        )
        others.forEach { assertEquals(it, null, InstantCommand.parse(it)) }
    }
}
