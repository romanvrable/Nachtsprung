package io.github.romanvrable.localskydive.agent

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Finds things on screen by their label, for steps that need no model. */
internal interface LabelFinder {
    /** What is in front, read from the element tree: no screenshot is taken. */
    suspend fun glance(): ScreenCapture

    /** Waits for other apps to stop changing the screen. */
    suspend fun calm()

    /** Whether the screen is already inside [label], such as that person's chat. */
    suspend fun isOpen(label: String, screen: ScreenCapture): Boolean

    /** Where the tappable element named [label] is, or null. */
    suspend fun find(label: String, screen: ScreenCapture): ScreenPoint?

    /** Where the app's search button or box is, or null. */
    suspend fun findSearch(screen: ScreenCapture): ScreenPoint?

    /** Where the screen's arrow back to the level above is, or null. */
    suspend fun findUp(screen: ScreenCapture): ScreenPoint?

    /**
     * Selects what the focused search box still holds, so typing replaces it. False while no search
     * box has focus, such as when a chat's message box still has it.
     */
    suspend fun readySearch(screen: ScreenCapture): Boolean
}

/**
 * Taps named things one after another, finding each by its label and, if it is not in view, with
 * the app's own search. Every tap passes the same safety checks as the model's.
 */
internal class StepRunner(
    private val device: AgentDevice,
    private val finder: LabelFinder,
    private val pollMillis: Long = 150,
    /** How many polls to wait for something to appear. */
    private val patience: Int = 20,
) {
    private class Halt(val outcome: AgentOutcome) : Exception()

    private companion object {
        /** How many levels an app just opened may be left from, such as another chat. */
        const val LEVELS_UP = 3
    }

    /**
     * Returns how it ended, or null once a step needs the model; [done] lists what was carried out
     * so far, for the model to carry on from. [appOpened] is true if the app was just opened for
     * this, and so may show any of its screens.
     */
    suspend fun run(
        targets: List<StepPlan.Step>,
        done: MutableList<String>,
        onStatus: suspend (String) -> Unit,
        onStep: suspend (String) -> Unit,
        appOpened: Boolean = false,
    ): AgentOutcome? = try {
        steps(targets, done, onStatus, onStep, appOpened)
    } catch (halt: Halt) {
        halt.outcome
    }

    private suspend fun steps(
        targets: List<StepPlan.Step>,
        done: MutableList<String>,
        onStatus: suspend (String) -> Unit,
        onStep: suspend (String) -> Unit,
        appOpened: Boolean,
    ): AgentOutcome? {
        suspend fun record(line: String, note: String) {
            onStep(line)
            done += note
        }
        var result = ""
        for ((index, step) in targets.withIndex()) {
            val target = step.name
            // Later targets are on the screen the earlier taps opened, which going up would leave.
            var levels = if (appOpened && index == 0) LEVELS_UP else 0
            while (true) {
                onStatus("Looking for “$target”…")
                finder.calm()
                if (step.goThere && finder.isOpen(target, look())) {
                    result = "“$target” is already open"
                    record(result, "“$target” is open.")
                    break
                }
                result = "Tapped “$target”"
                if (tapNamed(target)) {
                    record(result, "Tapped “$target”.")
                    break
                }
                val screen = look()
                val box = finder.findSearch(screen)
                if (box != null) {
                    onStatus("Searching for “$target”…")
                    if (!search(target, box, screen)) return null
                    record("Searched for “$target”", "Searched for “$target”.")
                    if (!tapNamed(target)) return null
                    record(result, "Tapped “$target”.")
                    break
                }
                if (levels-- == 0 || !goUp()) return null
                record("Went back", "Went back.")
            }
        }
        return AgentOutcome.Done(result)
    }

    /** Taps the element named [label] once it is in view and has stopped moving. */
    private suspend fun tapNamed(label: String): Boolean {
        var seen: ScreenPoint? = null
        repeat(patience) {
            val screen = look()
            val point = finder.find(label, screen)
            if (point != null && point == seen && act(AgentAction.Click(point), screen)) return true
            seen = point
            delay(pollMillis)
        }
        return false
    }

    private suspend fun search(label: String, box: ScreenPoint, screen: ScreenCapture): Boolean {
        if (!act(AgentAction.Click(box), screen)) return false
        // The search box takes a moment to open and take focus.
        repeat(patience) {
            delay(pollMillis)
            val now = look()
            if (finder.readySearch(now) && act(AgentAction.InputText(label), now)) return true
        }
        return false
    }

    private suspend fun goUp(): Boolean {
        val screen = look()
        val up = finder.findUp(screen) ?: return false
        return act(AgentAction.Click(up), screen)
    }

    private suspend fun look(): ScreenCapture {
        coroutineContext.ensureActive()
        if (device.isLocked()) throw Halt(AgentOutcome.Stopped("The phone was locked"))
        val screen = finder.glance()
        if (screen.visiblePackages.any(AgentSafetyPolicy::isSensitiveApp)) {
            throw Halt(AgentOutcome.Stopped("Nachtsprung does not look at password, banking or payment apps"))
        }
        return screen
    }

    /** Checks, shows and performs one action; false if the screen changed first. */
    private suspend fun act(action: AgentAction, screen: ScreenCapture): Boolean {
        val target = device.target(action, screen)
        if (target.packageName != screen.packageName) return false
        when (val decision = AgentSafetyPolicy.evaluate(action, target)) {
            is SafetyDecision.Block -> throw Halt(AgentOutcome.Stopped(decision.reason))
            is SafetyDecision.Confirm -> if (device.confirm(decision.question, action, screen) != Approval.ALLOW) {
                throw Halt(AgentOutcome.Stopped("You declined: ${decision.question}"))
            }
            SafetyDecision.Allow -> Unit
        }
        device.show(action, screen)
        val now = look()
        // Still the same element, or it is found again.
        if (device.target(action, now) != target) return false
        return device.perform(action, now) == null
    }
}
