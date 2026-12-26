package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.Approval
import io.github.romanvrable.localskydive.agent.ScreenArea
import io.github.romanvrable.localskydive.ui.RunProgress
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** The agent's cursor and thought bubble over other apps during a task. */
internal class AgentOverlay(
    private val service: AccessibilityService,
    private val onStop: () -> Unit,
) {
    private enum class Mode { RUNNING, WAITING, FINISHED }

    private val cursor = CursorOverlay(service)
    private val bubble = ThoughtBubble(service)
    private var mode = Mode.RUNNING
    private var progress = RunProgress()
    private var startedAt = 0L
    private var task = ""
    private var message = ""
    private var succeeded = true
    private var choices = emptyList<ThoughtBubble.Action>()
    private val clock = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            clock.postDelayed(this, 1_000)
        }
    }

    init {
        cursor.onMove = ::follow
    }

    fun startRun(description: String) {
        close()
        task = description
        progress = RunProgress()
        startedAt = SystemClock.elapsedRealtime()
        clock.removeCallbacksAndMessages(null)
        clock.postDelayed(tick, 1_000)
    }

    fun showRunning(status: String) {
        bubble.keepScreenOn(true)
        progress = progress.status(status)
        mode = Mode.RUNNING
        cursor.thinking = true
        show()
    }

    /** What the current step is doing right now, such as the model's reasoning so far. */
    fun showActivity(activity: String) {
        progress = progress.copy(activity = activity)
        if (mode == Mode.RUNNING) render()
    }

    fun noteStep(line: String) {
        progress = progress.stepLine(line)
        if (mode == Mode.RUNNING) render()
    }

    fun showResult(result: String, succeeded: Boolean, closeAfterMillis: Long? = null) {
        // A finished task must not keep an unattended phone awake and unlocked.
        bubble.keepScreenOn(false)
        clock.removeCallbacksAndMessages(null)
        cursor.mark(emptyList())
        cursor.thinking = false
        mode = Mode.FINISHED
        message = if (service.isLockedOrOff()) service.getString(R.string.agent_result_in_app) else result
        this.succeeded = succeeded
        show()
        closeAfterMillis?.let { clock.postDelayed(::close, it) }
    }

    /** Clears a finished run's bubble, such as when the app itself shows the result. */
    fun dismissResult() {
        if (mode == Mode.FINISHED) close()
    }

    /** Accessibility overlays also show over the lock screen, so results do not stay up there. */
    fun concealResult() {
        cursor.clear()
        if (mode != Mode.FINISHED) return
        message = service.getString(R.string.agent_result_in_app)
        render()
    }

    /** Where the bubble and cursor are on screen, leaving out anything not shown. */
    fun areas(): List<ScreenArea> = listOfNotNull(bubble.area()) + cursor.areas()

    /** Waits for the user, with rings where the step would act. */
    suspend fun confirm(question: String, marks: List<Pair<Float, Float>>): Approval {
        val points = marks.map { PointF(it.first, it.second) }
        mode = Mode.WAITING
        message = question
        cursor.thinking = false
        cursor.mark(points)
        val approval = try {
            points.firstOrNull()?.let { cursor.moveTo(it.x, it.y) }
            suspendCancellableCoroutine { continuation ->
                val shownAt = SystemClock.uptimeMillis()
                fun answer(value: Approval) {
                    if (continuation.isActive) continuation.resume(value)
                }
                // Ignore approvals from taps already on their way when the question appeared.
                fun approve(value: Approval) {
                    if (SystemClock.uptimeMillis() - shownAt >= 800) answer(value)
                }
                choices = listOf(
                    action(R.string.agent_allow, ThoughtBubble.Style.PRIMARY) { approve(Approval.ALLOW) },
                    action(R.string.agent_skip, ThoughtBubble.Style.PLAIN) { approve(Approval.SKIP) },
                    action(R.string.agent_stop, ThoughtBubble.Style.DANGER) { answer(Approval.STOP) },
                )
                show()
                bubble.vibrate()
            }
        } finally {
            choices = emptyList()
            cursor.mark(emptyList())
        }
        // Restores a working Stop button for the rest of the step.
        val status = if (approval == Approval.STOP) R.string.agent_stopping else R.string.agent_working
        showRunning(service.getString(status))
        return approval
    }

    /** Moves the cursor to where a gesture is about to go. */
    suspend fun pointAt(x: Float, y: Float) {
        cursor.moveTo(x, y)
        delay(150)
    }

    /** The cursor ripples where the agent taps. */
    fun tapped(times: Int = 1) = cursor.tap(times)

    /** The cursor moves along while a swipe runs. */
    fun swiping(from: Pair<Float, Float>, to: Pair<Float, Float>, millis: Long) =
        cursor.follow(from.first, from.second, to.first, to.second, millis)

    /**
     * Takes the bubble off screen so it is neither captured nor touched by [block]. The cursor lets
     * touches through, so it only has to go for captures.
     */
    suspend fun <T> hidden(keepCursor: Boolean = false, block: suspend () -> T): T {
        val wasShown = bubble.attached
        bubble.detach()
        cursor.bubbleEdge = null
        cursor.hidden = !keepCursor
        return try {
            // Give the compositor a few frames before a screenshot or gesture.
            delay(150)
            block()
        } finally {
            cursor.hidden = false
            if (wasShown) {
                bubble.attach()
                follow()
            }
        }
    }

    /** Keeps the bubble in place for a gesture along [path] that cannot touch it. */
    suspend fun <T> touching(path: List<Pair<Float, Float>>, block: suspend () -> T): T {
        val area = bubble.area() ?: return block()
        val segments = if (path.size == 1) listOf(path[0] to path[0]) else path.zipWithNext()
        val clear = path.isNotEmpty() && segments.all { (from, to) ->
            (0..10).none { step ->
                val x = from.first + (to.first - from.first) * step / 10
                val y = from.second + (to.second - from.second) * step / 10
                x >= area.left && x <= area.right && y >= area.top && y <= area.bottom
            }
        }
        return if (clear) block() else hidden(keepCursor = true, block = block)
    }

    fun remove() {
        clock.removeCallbacksAndMessages(null)
        bubble.remove()
        cursor.remove()
    }

    private fun close() {
        bubble.detach()
        cursor.clear()
    }

    private fun show() {
        cursor.show()
        bubble.attach()
        render()
    }

    private fun render() {
        if (!bubble.attached) return
        val seconds = (SystemClock.elapsedRealtime() - startedAt) / 1000
        val step = progress.step.takeIf { it > 0 }?.let { service.getString(R.string.hud_step_short, it) }
        val title = when (mode) {
            Mode.RUNNING -> "${step ?: service.getString(R.string.app_name)} // " +
                service.getString(R.string.hud_elapsed, seconds)
            Mode.WAITING -> listOfNotNull(service.getString(R.string.hud_waiting), step).joinToString(" // ")
            Mode.FINISHED -> service.getString(if (succeeded) R.string.hud_finished else R.string.hud_stopped)
        }
        bubble.render(
            title = title,
            titleColor = if (mode == Mode.FINISHED && !succeeded) ThoughtBubble.CORAL else CursorOverlay.ACID,
            text = if (mode == Mode.RUNNING) progress.activity else message,
            note = if (mode == Mode.RUNNING) progress.lastAction.ifEmpty { "“$task”" } else "",
            stop = if (mode == Mode.RUNNING) action(R.string.agent_stop, ThoughtBubble.Style.DANGER, onStop) else null,
            actions = when (mode) {
                Mode.RUNNING -> emptyList()
                Mode.WAITING -> choices
                Mode.FINISHED -> listOf(action(R.string.agent_close, ThoughtBubble.Style.PLAIN, ::close))
            },
            lines = if (mode == Mode.RUNNING) 3 else 8,
        )
        follow()
    }

    private fun follow() {
        cursor.bubbleEdge = cursor.tip?.let(bubble::place)
    }

    private fun action(label: Int, style: ThoughtBubble.Style, onClick: () -> Unit) =
        ThoughtBubble.Action(service.getString(label), style, onClick)
}
