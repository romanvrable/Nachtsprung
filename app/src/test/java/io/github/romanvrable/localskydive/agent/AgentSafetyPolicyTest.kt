package io.github.romanvrable.localskydive.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSafetyPolicyTest {
    private val click = AgentAction.Click(ScreenPoint(500, 500))

    private fun on(vararg labels: String) = ActionTarget("com.example.shop", labels.toList())

    private fun decide(action: AgentAction, target: ActionTarget) = AgentSafetyPolicy.evaluate(action, target)

    @Test
    fun neverTapsPurchaseControlsInEnglishOrGerman() {
        for (label in listOf("Pay now", "BUY", "Google Pay", "Jetzt KAUFEN", "Zahlungspflichtig bestellen", "Überweisen")) {
            assertTrue(label, decide(click, on(label)) is SafetyDecision.Block)
        }
    }

    @Test
    fun matchesWholeWordsOnly() {
        for (label in listOf("Display", "Bestellungen", "Sender name", "Calendar", "PayPal settings")) {
            assertEquals(label, SafetyDecision.Allow, decide(click, on(label)))
        }
    }

    @Test
    fun asksBeforeConsequentialOrUnidentifiedTaps() {
        for (target in listOf(on("Send"), on("Chat", "LÖSCHEN"), on("€2.99"), on("Allow"), on())) {
            assertTrue(target.toString(), decide(click, target) is SafetyDecision.Confirm)
        }
        // Dragging on empty space is ordinary scrolling.
        val drag = AgentAction.Drag(ScreenPoint(500, 800), ScreenPoint(500, 200))
        assertEquals(SafetyDecision.Allow, decide(drag, on()))
    }

    @Test
    fun refusesPasswordsAndSensitiveAppsButCanAlwaysLeave() {
        val typing = AgentAction.InputText("secret")
        assertTrue(decide(typing, on().copy(isPassword = true)) is SafetyDecision.Block)
        val vault = on("Item").copy(packageName = "com.x8bit.bitwarden")
        assertTrue(decide(click, vault) is SafetyDecision.Block)
        assertTrue(decide(AgentAction.Scroll(ScrollDirection.DOWN), vault) is SafetyDecision.Block)
        assertEquals(SafetyDecision.Allow, decide(AgentAction.NavigateHome, vault))
        assertEquals(SafetyDecision.Allow, decide(typing, on()))
    }

    @Test
    fun asksBeforeEnterUnlessItOnlySearches() {
        val enter = AgentAction.KeyboardEnter
        assertEquals(SafetyDecision.Allow, decide(enter, on().copy(submit = SubmitKind.HARMLESS)))
        assertTrue(decide(enter, on().copy(submit = SubmitKind.SEND)) is SafetyDecision.Confirm)
        assertTrue(decide(enter, on()) is SafetyDecision.Confirm)
    }
}
