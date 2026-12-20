package io.github.romanvrable.localskydive.agent

sealed interface AgentAction {
    data class Tap(val x: Int, val y: Int) : AgentAction
    data class TypeText(val text: String) : AgentAction
    data object Back : AgentAction
    data object Home : AgentAction
    data class Answer(val text: String) : AgentAction
}

object ActionSafetyPolicy {
    private val blockedTerms = setOf(
        "buy",
        "checkout",
        "confirm order",
        "place order",
        "payment",
        "pay now",
        "purchase",
        "send money",
        "transfer",
    )

    fun isRestricted(action: AgentAction, visibleText: Iterable<CharSequence>): Boolean {
        if (action !is AgentAction.Tap && action !is AgentAction.TypeText) return false
        return visibleText.any { text ->
            val normalized = text.toString().lowercase()
            blockedTerms.any(normalized::contains)
        }
    }
}
