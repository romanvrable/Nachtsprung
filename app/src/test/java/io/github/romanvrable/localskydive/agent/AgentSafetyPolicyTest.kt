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
