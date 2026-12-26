package io.github.romanvrable.localskydive.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StepPlanTest {
    private val apps = listOf("WhatsApp", "Settings", "Messages", "Clock", "Maps", "Einstellungen")

    private fun plan(task: String) = StepPlan.parse(task, apps)

    private fun goTo(app: String?, vararg names: String) = StepPlan(app, names.map { StepPlan.Step(it, goThere = true) })

    private fun tap(app: String?, vararg names: String) = StepPlan(app, names.map { StepPlan.Step(it, goThere = false) })

    @Test
    fun readsWhereToGoInEnglishAndGerman() {
        for ((task, expected) in listOf(
            "Open WhatsApp and go to the chat with Mom" to goTo("WhatsApp", "Mom"),
            "please open whatsapp and open my chat with Anna Berg." to goTo("WhatsApp", "Anna Berg"),
            "Open WhatsApp, then tap the Family group" to tap("WhatsApp", "Family group"),
            "Open the Mom chat in WhatsApp" to goTo("WhatsApp", "Mom"),
            "Go to the conversation with 555-1234 in Messages" to goTo("Messages", "555-1234"),
            "Open Settings and tap Network and internet" to tap("Settings", "Network and internet"),
            "open settings and go to Display and then tap Dark theme" to StepPlan(
                "Settings",
                listOf(StepPlan.Step("Display", goThere = true), StepPlan.Step("Dark theme", goThere = false)),
            ),
            "Öffne WhatsApp und geh zum Chat mit Oma" to goTo("WhatsApp", "Oma"),
            "Öffne die Einstellungen und tippe auf Display" to tap("Einstellungen", "Display"),
            "Tap Send" to tap(null, "Send"),
        )) {
            assertEquals(task, expected, plan(task))
        }
    }

    @Test
    fun matchesLabelsAsAWholeNotWordsInsideMessages() {
        for ((label, wanted, score) in listOf(
            Triple("Mom", "mom", 3),
            Triple("Mom ❤️", "Mom", 3),
            Triple("Mom (work)", "Mom", 1),
            Triple("Network & internet", "Network and internet", 3),
            Triple("Netzwerk & Internet", "Netzwerk und Internet", 3),
            Triple("(555) 123-4567", "555-123-4567", 3),
            Triple("+43 (555) 123-4567", "555 123 4567", 2),
            Triple("Call Mom tonight", "Mom", 0),
            Triple("Moments", "Mom", 0),
        )) {
            assertEquals(label, score, labelScore(label, wanted))
        }
    }

    @Test
    fun leavesAnythingMoreToTheModel() {
        for (task in listOf(
            "Open WhatsApp",
            "Open WhatsApp and send Mom a message",
            "Open WhatsApp and go to the chat with Mom and tell her I'm late",
            "Open WhatsApp and go to a specific chat",
            "Open WhatsApp and show me the latest message from Tom",
            "Open Maps and find a pizza place near the station",
            "Open Messages and jot down milk",
            "Open Settings and turn on Dark theme",
            "Open Settings and enable hotspot",
            "Turn on Dark theme",
            "Open Netflix and tap Play",
        )) {
            val parsed = plan(task)
            if (task == "Open Netflix and tap Play") {
                // An unknown app is not opened; the steps stay on whatever is in front.
                assertNull(task, parsed?.app)
            } else {
                assertNull(task, parsed)
            }
        }
    }
}
