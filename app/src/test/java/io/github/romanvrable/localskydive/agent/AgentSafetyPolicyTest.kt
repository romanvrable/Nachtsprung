package io.github.romanvrable.localskydive.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSafetyPolicyTest {
    private val click = AgentAction.Click(ScreenPoint(500, 500))

    private fun on(vararg labels: String) = ActionTarget("com.example.shop", labels = labels.toList())

    private fun decide(action: AgentAction, target: ActionTarget) = AgentSafetyPolicy.evaluate(action, target)

    @Test
    fun neverTapsPurchaseControlsInEnglishOrGerman() {
        for (label in listOf("Pay now", "BUY", "Google Pay", "Jetzt KAUFEN", "Zahlungspflichtig bestellen", "Überweisen")) {
            assertTrue(label, decide(click, on(label)) is SafetyDecision.Block)
        }
    }

    @Test
    fun leavesHumanChecksToThePerson() {
        for (label in listOf("I'm not a robot", "Ich bin kein Roboter", "Verify you are human", "reCAPTCHA")) {
            assertTrue(label, decide(click, on(label)) is SafetyDecision.Block)
        }
    }

    @Test
    fun matchesWholeWordsOnly() {
        for (label in listOf("Display", "Bestellungen", "Sender name", "Calendar", "PayPal settings", "Books")) {
            assertEquals(label, SafetyDecision.Allow, decide(click, on(label)))
        }
    }

    @Test
    fun asksBeforeConsequentialGenericOrUnidentifiedTouches() {
        val unreadable = on("Share your screen").copy(labels = emptyList(), readable = false)
        for (target in listOf(on("Send"), on("Chat", "LÖSCHEN"), on("€2.99"), on("OK"), on(), unreadable)) {
            assertTrue(target.toString(), decide(click, target) is SafetyDecision.Confirm)
        }
        // A drag can be a tap, a slide to pay or a swipe to delete, even on a labelled row.
        val drag = AgentAction.Drag(ScreenPoint(500, 500), ScreenPoint(500, 500))
        assertTrue(decide(drag, on()) is SafetyDecision.Confirm)
        assertTrue(decide(drag, on("Alice, see you")) is SafetyDecision.Confirm)
    }

    @Test
    fun judgesAChatRowByItsNameNotItsMessage() {
        val row = listOf(
            ElementText("Profile photo", isDescription = true, left = 0, top = 0, bottom = 90),
            ElementText("12:30", isDescription = false, left = 900, top = 8, bottom = 40),
            ElementText("Mom", isDescription = false, left = 120, top = 10, bottom = 48),
            ElementText("ok, I'll pay you back, call me", isDescription = false, left = 120, top = 52, bottom = 88),
        )
        assertEquals(listOf("Mom"), controlLabels(row, isListRow = true))
        assertEquals(SafetyDecision.Allow, decide(click, on(*controlLabels(row, isListRow = true).toTypedArray())))
        // Outside a list, every text still counts.
        assertTrue(decide(click, on(*controlLabels(row, isListRow = false).toTypedArray())) is SafetyDecision.Block)
        // A row that calls says so in its description.
        val caller = row + ElementText("Call Mom", isDescription = true, left = 800, top = 20, bottom = 80)
        assertTrue(decide(click, on(*controlLabels(caller, isListRow = true).toTypedArray())) is SafetyDecision.Confirm)
    }

    @Test
    fun judgesOtherListEntriesByAllTheySay() {
        // Without a time beside it, the second line is no one's message.
        val offer = listOf(
            ElementText("Premium", isDescription = false, left = 0, top = 0, bottom = 40),
            ElementText("Subscribe for €4.99 a month", isDescription = false, left = 0, top = 44, bottom = 80),
        )
        assertTrue(decide(click, on(*controlLabels(offer, isListRow = true).toTypedArray())) is SafetyDecision.Block)
        // Its title still names it.
        assertEquals(listOf("Premium"), elementNames(offer, isListRow = true))
    }

    @Test
    fun guardsSystemPanelsAndSettingsToggles() {
        val settings = on("Wi-Fi").copy(
            packageName = "com.android.settings",
            touchedPackages = setOf("com.android.settings"),
        )
        assertEquals(SafetyDecision.Allow, decide(click, settings))
        assertTrue(decide(click, settings.copy(isToggle = true)) is SafetyDecision.Confirm)
        assertTrue(decide(click, settings.copy(labels = listOf("Install unknown apps"))) is SafetyDecision.Confirm)
        val dialog = on("Photos").copy(touchedPackages = setOf("com.google.android.permissioncontroller"))
        assertTrue(decide(click, dialog) is SafetyDecision.Confirm)
    }

    @Test
    fun refusesPasswordsAndSensitiveWindowsButCanAlwaysLeave() {
        val typing = AgentAction.InputText("secret")
        assertTrue(decide(typing, on().copy(isPassword = true)) is SafetyDecision.Block)
        // A password manager in the other half of a split screen, or a bank's notification.
        val split = on("Item").copy(touchedPackages = setOf("com.x8bit.bitwarden"))
        assertTrue(decide(click, split) is SafetyDecision.Block)
        val banking = on("Item").copy(touchedPackages = setOf("com.acme.mobilebanking"))
        assertTrue(decide(click, banking) is SafetyDecision.Block)
        assertEquals(SafetyDecision.Allow, decide(AgentAction.NavigateHome, split))
        assertEquals(SafetyDecision.Allow, decide(typing, on()))
        // Line breaks can send; the user sees what would be typed.
        val lines = decide(AgentAction.InputText("yes\n"), on())
        assertTrue(lines.toString(), lines is SafetyDecision.Confirm && lines.question.contains("“yes\n”"))
    }

    @Test
    fun asksBeforeEnterUnlessItOnlySearches() {
        val enter = AgentAction.KeyboardEnter
        assertEquals(SafetyDecision.Allow, decide(enter, on().copy(submit = SubmitKind.HARMLESS)))
        assertTrue(decide(enter, on().copy(submit = SubmitKind.SEND)) is SafetyDecision.Confirm)
        assertTrue(decide(enter, on()) is SafetyDecision.Confirm)
    }
}
