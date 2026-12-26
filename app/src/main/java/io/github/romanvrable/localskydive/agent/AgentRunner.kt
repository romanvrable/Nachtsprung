package io.github.romanvrable.localskydive.agent

import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlinx.coroutines.ensureActive

/** A rectangle of the screen, in its pixels. */
internal data class ScreenArea(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun union(other: ScreenArea) = ScreenArea(
        minOf(left, other.left),
        minOf(top, other.top),
        maxOf(right, other.right),
        maxOf(bottom, other.bottom),
    )
}

internal class ScreenCapture(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    val packageName: String?,
    /** Apps with a window on screen. */
    val visiblePackages: Set<String>,
    /** Grayscale thumbnail [THUMBNAIL_WIDTH] pixels wide, to notice what changed. */
    val thumbnail: ByteArray,
    /** Where our own run panel was in the picture; comparisons leave it out. */
    val covered: ScreenArea? = null,
) {
    private val rows get() = thumbnail.size / THUMBNAIL_WIDTH

    /** Whether nothing visibly changed, ignoring the top [skippedTop] percent (status bar). */
    fun looksLike(other: ScreenCapture, skippedTop: Int = 5): Boolean = sameShape(other) &&
        changedCells(other, 0 until THUMBNAIL_WIDTH, rows * skippedTop / 100 until rows) <= 2

    /** Whether [action], decided on [before], would still hit the same thing on this screen. */
    fun stillShows(action: AgentAction, before: ScreenCapture): Boolean {
        if (!sameShape(before)) return false
        return when (action) {
            is AgentAction.Click -> unchangedAround(action.point, before)
            is AgentAction.DoubleTap -> unchangedAround(action.point, before)
            is AgentAction.LongPress -> unchangedAround(action.point, before)
            is AgentAction.Drag ->
                unchangedAround(action.from, before) && unchangedAround(action.to, before)
            // Text goes to the focused field, so the whole conversation or form must match, and
            // its title bar exactly: two chats can look alike below it.
            is AgentAction.InputText, AgentAction.KeyboardEnter ->
                changedCells(before, 0 until THUMBNAIL_WIDTH, rows / 20 until rows) <= thumbnail.size / 50 &&
                    changedCells(before, 0 until THUMBNAIL_WIDTH, rows / 20 until rows / 7) <= 4
            else -> true
        }
    }

    private fun sameShape(other: ScreenCapture) = packageName == other.packageName &&
        width == other.width && height == other.height && thumbnail.size == other.thumbnail.size

    private fun unchangedAround(point: ScreenPoint, before: ScreenCapture): Boolean {
        val column = point.x * (THUMBNAIL_WIDTH - 1) / 1000
        val row = point.y * (rows - 1) / 1000
        val columns = (column - 10).coerceAtLeast(0)..(column + 10).coerceAtMost(THUMBNAIL_WIDTH - 1)
        val around = (row - rows / 25).coerceAtLeast(0)..(row + rows / 25).coerceAtMost(rows - 1)
        return changedCells(before, columns, around) <= columns.count() * around.count() / 20
    }

    private fun changedCells(other: ScreenCapture, columns: IntRange, rows: IntRange): Int {
        var changed = 0
        for (row in rows) {
            for (column in columns) {
                if (covers(column, row) || other.covers(column, row)) continue
                val index = row * THUMBNAIL_WIDTH + column
                val difference = (thumbnail[index].toInt() and 0xff) - (other.thumbnail[index].toInt() and 0xff)
                if (abs(difference) > 16) changed++
            }
        }
        return changed
    }

    /** Whether a thumbnail cell, or one next to it that downscaling blends in, is covered. */
    private fun covers(column: Int, row: Int): Boolean {
        val area = covered ?: return false
        val cellWidth = width / THUMBNAIL_WIDTH
        val cellHeight = height / rows
        val x = column * width / THUMBNAIL_WIDTH
        val y = row * height / rows
        return x + 2 * cellWidth > area.left && x - cellWidth < area.right &&
            y + 2 * cellHeight > area.top && y - cellHeight < area.bottom
    }

    companion object {
        const val THUMBNAIL_WIDTH = 108
    }
}

/** The user's answer to an approval request. */
internal enum class Approval { ALLOW, SKIP, STOP }

/** The phone as the agent sees and touches it. */
internal interface AgentDevice {
    fun isLocked(): Boolean

    suspend fun capture(): ScreenCapture

    /** The element [action] would touch, on the screen as it is now. */
    suspend fun target(action: AgentAction, screen: ScreenCapture): ActionTarget

    /** Briefly marks where [action] is about to act. */
    suspend fun show(action: AgentAction, screen: ScreenCapture)

    /** Performs a non-terminal action. Returns null on success, otherwise why it failed. */
    suspend fun perform(action: AgentAction, screen: ScreenCapture): String?

    /** Waits for the screen to react to a step taken on [before] and to stop changing. */
    suspend fun settle(before: ScreenCapture, patienceMillis: Long)

    /** Asks the user, showing where [action] would act. */
    suspend fun confirm(question: String, action: AgentAction, screen: ScreenCapture): Approval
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
        var discarded = 0
        var previous: AgentAction? = null
        var repeats = 0
        var typed: Pair<String, String?>? = null
        var beforeLastAction: ScreenCapture? = null
        var unchanged = 0
        val declined = mutableListOf<AgentAction>()
        for (step in 1..maxSteps) {
            coroutineContext.ensureActive()
            if (device.isLocked()) return AgentOutcome.Stopped("The phone was locked")
            onStatus("Step $step: looking at the screen…")
            val screen = device.capture()
            if (screen.visiblePackages.any(AgentSafetyPolicy::isSensitiveApp)) {
                return AgentOutcome.Stopped("Nachtsprung does not look at password, banking or payment apps")
            }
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
            val summary = reply.summary.replace(whitespace, " ").take(200).ifBlank { action.describe() }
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
            if (declined.any { action.isSameStepAs(it) }) {
                // Asking again for what was just refused only nags.
                history += "$summary (the user already declined this step; do something else)"
                continue
            }

            val target = device.target(action, screen)
            var stale = target.packageName != screen.packageName
            if (!stale) {
                when (val decision = AgentSafetyPolicy.evaluate(action, target)) {
                    is SafetyDecision.Block -> return AgentOutcome.Stopped(decision.reason)
                    is SafetyDecision.Confirm -> {
                        // Show what was typed in this app before the user approves sending it.
                        val question = decision.question +
                            typed?.takeIf { it.second == screen.packageName }
                                ?.let { "\nNachtsprung typed: “${it.first.take(120)}”" }
                                .orEmpty()
                        when (device.confirm(question, action, screen)) {
                            Approval.ALLOW -> Unit
                            Approval.STOP ->
                                return AgentOutcome.Stopped("You declined: ${decision.question}")
                            Approval.SKIP -> {
                                declined += action
                                onStep("$step. Skipped: $summary")
                                history += "$summary (the user declined this step; do something else)"
                                continue
                            }
                        }
                    }
                    SafetyDecision.Allow -> Unit
                }
                // Thinking and approval take long: act only if the screen still shows the same.
                // The marker comes first, so this check is the last thing before the gesture.
                if (action.dependsOnTarget()) {
                    device.show(action, screen)
                    if (device.isLocked()) return AgentOutcome.Stopped("The phone was locked")
                    val now = device.capture()
                    stale = !now.stillShows(action, screen) || device.target(action, now) != target
                }
            }
            if (stale) {
                if (++discarded >= 3) return AgentOutcome.Stopped("The screen keeps changing")
                onStep("$step. The screen changed; looking again")
                previous = null
                continue
            }
            discarded = 0
            onStep("$step. $summary → ${action.describe()}")
            val failure = device.perform(action, screen)
            if (failure != null) onStep("    Failed: $failure")
            history += if (failure == null) summary else "$summary (failed: $failure)"
            if (failure == null) {
                if (action is AgentAction.InputText) typed = action.text to screen.packageName
                if (action != AgentAction.Wait && action != AgentAction.NavigateHome) {
                    beforeLastAction = screen
                }
            }
            device.settle(screen, if (action == AgentAction.Wait) 10_000 else 4_000)
        }
        return AgentOutcome.Stopped("Reached the $maxSteps-step limit")
    }

    /** Whether acting on a changed screen could hit something other than what was checked. */
    private fun AgentAction.dependsOnTarget() = this is AgentAction.Click ||
        this is AgentAction.DoubleTap || this is AgentAction.LongPress || this is AgentAction.Drag ||
        this is AgentAction.InputText || this == AgentAction.KeyboardEnter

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

    private companion object {
        val whitespace = Regex("""\s+""")
    }
}
