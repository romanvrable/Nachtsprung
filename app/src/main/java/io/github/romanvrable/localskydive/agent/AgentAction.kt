package io.github.romanvrable.localskydive.agent

/** A position on the screenshot, normalized to 0..1000 on both axes, origin top-left. */
data class ScreenPoint(val x: Int, val y: Int)

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

/** The Sico-GUI action space. */
sealed interface AgentAction {
    data class Click(val point: ScreenPoint) : AgentAction
    data class DoubleTap(val point: ScreenPoint) : AgentAction
    data class LongPress(val point: ScreenPoint) : AgentAction
    data class Drag(val from: ScreenPoint, val to: ScreenPoint) : AgentAction
    data class InputText(val text: String) : AgentAction
    data class Scroll(val direction: ScrollDirection) : AgentAction
    data object NavigateBack : AgentAction
    data object NavigateHome : AgentAction
    data object KeyboardEnter : AgentAction
    data object Wait : AgentAction
    data class Answer(val text: String) : AgentAction
    data class Status(val complete: Boolean) : AgentAction
}

fun AgentAction.describe(): String = when (this) {
    is AgentAction.Click -> "Tap"
    is AgentAction.DoubleTap -> "Double tap"
    is AgentAction.LongPress -> "Long press"
    is AgentAction.Drag -> "Drag"
    is AgentAction.InputText -> "Type “${text.take(60)}”"
    is AgentAction.Scroll -> "Scroll ${direction.name.lowercase()}"
    AgentAction.NavigateBack -> "Back"
    AgentAction.NavigateHome -> "Home"
    AgentAction.KeyboardEnter -> "Press Enter"
    AgentAction.Wait -> "Wait"
    is AgentAction.Answer -> "Answer"
    is AgentAction.Status -> if (complete) "Done" else "Not possible"
}
