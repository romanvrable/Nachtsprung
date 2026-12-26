package io.github.romanvrable.localskydive.agent

import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlinx.coroutines.ensureActive

internal class ScreenCapture(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    val packageName: String?,
    /** A small grayscale thumbnail without the status bar, to notice steps that changed nothing. */
    val fingerprint: ByteArray,
) {
    fun looksLike(other: ScreenCapture): Boolean {
        if (packageName != other.packageName || fingerprint.size != other.fingerprint.size) return false
        var changed = 0
        for (index in fingerprint.indices) {
            val difference = (fingerprint[index].toInt() and 0xff) - (other.fingerprint[index].toInt() and 0xff)
            if (abs(difference) > 16 && ++changed > 2) return false
        }
        return true
    }
}

/** The phone as the agent sees and touches it. */
internal interface AgentDevice {
    fun isLocked(): Boolean

    suspend fun capture(): ScreenCapture

    /** The element [action] would touch, on the screen as it is now. */
    suspend fun target(action: AgentAction, screen: ScreenCapture): ActionTarget

    /** Performs a non-terminal action. Returns null on success, otherwise why it failed. */
    suspend fun perform(action: AgentAction, screen: ScreenCapture): String?

    /** Waits until the screen has stopped changing after an action. */
    suspend fun settle()

    suspend fun confirm(question: String): Boolean
}

internal sealed interface AgentOutcome {
    val message: String

    data class Answer(override val message: String) : AgentOutcome
    data class Completed(override val message: String) : AgentOutcome
    data class Infeasible(override val message: String) : AgentOutcome
    data class Stopped(override val message: String) : AgentOutcome
}

/** Observe, ask the model for one step, check it, act; until the model reports an end state. */
internal class AgentRunner(
    private val device: AgentDevice,
    private val model: suspend (userPrompt: String, screenshot: ByteArray) -> String,
    private val maxSteps: Int = 25,
) {
    suspend fun run(
        task: String,
        onStatus: suspend (String) -> Unit,
        onStep: suspend (String) -> Unit,
        earlierSteps: List<String> = emptyList(),
    ): AgentOutcome {
        val history = earlierSteps.toMutableList()
        var invalidReplies = 0
        var previous: AgentAction? = null
        var repeats = 0
        var typed: String? = null
        var beforeLastAction: ScreenCapture? = null
        var unchanged = 0
        for (step in 1..maxSteps) {
            coroutineContext.ensureActive()
            if (device.isLocked()) return AgentOutcome.Stopped("The phone was locked")
            onStatus("Step $step: looking at the screen…")
            val screen = device.capture()
            beforeLastAction?.let { before ->
                beforeLastAction = null
                if (screen.looksLike(before)) {
                    // Without this note the model may assume its tap worked and carry on.
                    history[history.lastIndex] += " (the screen did not change)"
                    if (++unchanged >= 4) return AgentOutcome.Stopped("Nothing on screen is changing")
                } else {
                    unchanged = 0
                }
            }
            onStatus("Step $step: thinking…")
            val reply = try {
                SicoProtocol.parseReply(model(SicoProtocol.userPrompt(task, history), screen.jpeg))
            } catch (error: IllegalArgumentException) {
                if (++invalidReplies >= 2) {
                    return AgentOutcome.Stopped(error.message ?: "Sico's reply had no valid action")
                }
                history += "The previous reply was not a valid action."
                continue
            }
            invalidReplies = 0
            val action = reply.action
            val summary = reply.summary.ifBlank { action.describe() }
            when (action) {
                is AgentAction.Answer -> return AgentOutcome.Answer(action.text)
                is AgentAction.Status -> return if (action.complete) {
                    AgentOutcome.Completed(summary)
                } else {
                    AgentOutcome.Infeasible(summary)
                }
                else -> Unit
            }
            val last = previous
            repeats = if (last != null && action.isSameStepAs(last)) repeats + 1 else 0
            previous = action
            if (repeats >= repeatLimit(action)) {
                return AgentOutcome.Stopped("Sico kept repeating the same step")
            }

            val target = device.target(action, screen)
            if (target.packageName != screen.packageName) {
                onStep("$step. The screen changed while thinking; looking again")
                continue
            }
            when (val decision = AgentSafetyPolicy.evaluate(action, target)) {
                is SafetyDecision.Block -> return AgentOutcome.Stopped(decision.reason)
                is SafetyDecision.Confirm -> {
                    // Show what was typed before the user approves sending it.
                    val question = decision.question +
                        typed?.let { "\nNachtsprung typed: “${it.take(120)}”" }.orEmpty()
                    if (!device.confirm(question)) {
                        return AgentOutcome.Stopped("You declined: ${decision.question}")
                    }
                    if (device.target(action, screen) != target) {
                        onStep("$step. The screen changed before acting; looking again")
                        continue
                    }
                }
                SafetyDecision.Allow -> Unit
            }
            onStep("$step. $summary → ${action.describe()}")
            val failure = device.perform(action, screen)
            if (failure != null) onStep("    Failed: $failure")
            history += if (failure == null) summary else "$summary (failed: $failure)"
            if (failure == null) {
                if (action is AgentAction.InputText) typed = action.text
                if (action != AgentAction.Wait && action != AgentAction.NavigateHome) {
                    beforeLastAction = screen
                }
            }
            device.settle()
        }
        return AgentOutcome.Stopped("Reached the $maxSteps-step limit")
    }

    private fun AgentAction.isSameStepAs(other: AgentAction): Boolean {
        fun ScreenPoint.near(point: ScreenPoint) = abs(x - point.x) <= 20 && abs(y - point.y) <= 20
        return when {
            this is AgentAction.Click && other is AgentAction.Click -> point.near(other.point)
            this is AgentAction.DoubleTap && other is AgentAction.DoubleTap -> point.near(other.point)
            this is AgentAction.LongPress && other is AgentAction.LongPress -> point.near(other.point)
            this is AgentAction.Drag && other is AgentAction.Drag ->
                from.near(other.from) && to.near(other.to)
            else -> this == other
        }
    }

    /** How often the same step may repeat before the run is considered stuck. */
    private fun repeatLimit(action: AgentAction) = when (action) {
        is AgentAction.Scroll, AgentAction.Wait -> 10
        AgentAction.NavigateBack -> 6
        else -> 3
    }
}
