package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.Approval
import io.github.romanvrable.localskydive.agent.ScreenArea
import io.github.romanvrable.localskydive.ui.RunProgress
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** A small pill over other apps with progress, approval and Stop during a task. */
internal class AgentOverlay(
    private val service: AccessibilityService,
    private val onStop: () -> Unit,
) {
    private enum class Mode { RUNNING, WAITING, FINISHED }

    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var attached = false
    private var removed = false
    private var markers = emptyList<View>()
    private var mode = Mode.RUNNING
    private var progress = RunProgress()
    private var startedAt = 0L
    private val clock = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            updateHeader()
            clock.postDelayed(this, 1_000)
        }
    }

    private val header = TextView(service).apply {
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val task = TextView(service).apply {
        textSize = 12f
        setTextColor(0xFFBDC1C6.toInt())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val message = TextView(service).apply {
        textSize = 14f
        setTextColor(Color.WHITE)
        // Approval questions are never cut off; long ones scroll.
        movementMethod = ScrollingMovementMethod()
    }
    private val allow = Button(service).apply { setText(R.string.agent_allow) }
    private val skip = Button(service).apply { setText(R.string.agent_skip) }
    private val close = Button(service)
    private val texts = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        addView(header)
        addView(task)
        addView(message)
    }
    private val buttons = LinearLayout(service).apply {
        gravity = Gravity.END
        addView(allow)
        addView(skip)
        addView(close)
    }
    private val panel = LinearLayout(service).apply {
        background = GradientDrawable().apply {
            setColor(0xFF202124.toInt())
            cornerRadius = dp(20).toFloat()
            // Keeps the panel visible over dark apps.
            setStroke(dp(1), 0x40FFFFFF)
        }
        setPadding(dp(16), dp(10), dp(8), dp(10))
        addView(texts)
        addView(buttons)
    }
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }

    fun startRun(description: String) {
        progress = RunProgress()
        startedAt = SystemClock.elapsedRealtime()
        task.text = description
        clock.removeCallbacks(tick)
        clock.postDelayed(tick, 1_000)
    }

    fun showRunning(status: String) {
        keepScreenOn(true)
        progress = progress.status(status)
        show(Mode.RUNNING, runningDetail(), R.string.agent_stop, onStop)
    }

    fun noteStep(line: String) {
        progress = progress.stepLine(line)
        if (mode == Mode.RUNNING) message.text = runningDetail()
    }

    fun showResult(result: String) {
        // A finished task must not keep an unattended phone awake and unlocked.
        keepScreenOn(false)
        clock.removeCallbacks(tick)
        removeMarkers()
        val text = if (service.isLockedOrOff()) service.getString(R.string.agent_result_in_app) else result
        show(Mode.FINISHED, text, R.string.agent_close, ::detach)
    }

    /** Accessibility overlays also show over the lock screen, so results do not stay up there. */
    fun concealResult() {
        if (attached && mode == Mode.FINISHED) {
            show(Mode.FINISHED, service.getString(R.string.agent_result_in_app), R.string.agent_close, ::detach)
        }
    }

    /** Where the panel is on screen, or null while it is off screen. */
    fun area(): ScreenArea? {
        if (!attached) return null
        val at = IntArray(2)
        panel.getLocationOnScreen(at)
        return ScreenArea(at[0], at[1], at[0] + panel.width, at[1] + panel.height)
    }

    /** Waits for the user, marking where the step would act. */
    suspend fun confirm(question: String, marks: List<Pair<Float, Float>>): Approval {
        val screenHeight = windowManager.maximumWindowMetrics.bounds.height()
        // Keep the panel away from what it asks about.
        place(if (marks.any { it.second < screenHeight * 0.4f }) Gravity.BOTTOM else Gravity.TOP)
        showMarkers(marks)
        val approval = try {
            suspendCancellableCoroutine { continuation ->
                val shownAt = SystemClock.uptimeMillis()
                fun answer(value: Approval) {
                    if (continuation.isActive) continuation.resume(value)
                }
                // Ignore approvals from taps already on their way when the question appeared.
                fun approve(value: Approval) {
                    if (SystemClock.uptimeMillis() - shownAt >= 800) answer(value)
                }
                allow.setOnClickListener { approve(Approval.ALLOW) }
                skip.setOnClickListener { approve(Approval.SKIP) }
                show(Mode.WAITING, question, R.string.agent_stop) { answer(Approval.STOP) }
                panel.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        } finally {
            removeMarkers()
            place(Gravity.TOP)
        }
        // Restores a working Stop button for the rest of the step.
        val status = if (approval == Approval.STOP) R.string.agent_stopping else R.string.agent_working
        showRunning(service.getString(status))
        return approval
    }

    /** Briefly shows where a gesture is about to go. */
    suspend fun pointAt(points: List<Pair<Float, Float>>) {
        showMarkers(points)
        try {
            delay(600)
        } finally {
            removeMarkers()
        }
    }

    /** Takes the panel off screen so it is neither captured nor touched by [block]. */
    suspend fun <T> hidden(block: suspend () -> T): T {
        val wasAttached = attached
        detach()
        return try {
            // Give the compositor a few frames before a screenshot or gesture.
            delay(150)
            block()
        } finally {
            if (wasAttached) attach()
        }
    }

    fun remove() {
        clock.removeCallbacks(tick)
        removeMarkers()
        detach()
        removed = true
    }

    private fun runningDetail() =
        listOf(progress.activity, progress.lastAction).filter(String::isNotBlank).joinToString("\n")

    private fun updateHeader() {
        val step = if (progress.step > 0) {
            service.getString(R.string.hud_step_short, progress.step, RunProgress.MAX_STEPS)
        } else {
            null
        }
        val elapsed = service.getString(
            R.string.hud_elapsed,
            (SystemClock.elapsedRealtime() - startedAt) / 1000,
        )
        header.text = when (mode) {
            Mode.RUNNING -> listOfNotNull(step, elapsed)
            Mode.WAITING -> listOfNotNull(service.getString(R.string.hud_waiting), step)
            Mode.FINISHED -> listOf(service.getString(R.string.hud_finished))
        }.joinToString(" · ")
        header.setTextColor(if (mode == Mode.WAITING) AMBER else Color.WHITE)
    }

    private fun show(newMode: Mode, text: String, closeText: Int, onClose: () -> Unit) {
        mode = newMode
        // The pill stays narrow while working and opens up to ask or to report.
        val compact = mode == Mode.RUNNING
        val screenWidth = windowManager.maximumWindowMetrics.bounds.width()
        panel.orientation = if (compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        panel.gravity = Gravity.CENTER_VERTICAL
        val textWidth = if (compact) dp(220) else Int.MAX_VALUE
        header.maxWidth = textWidth
        task.maxWidth = textWidth
        message.maxWidth = textWidth
        // A TextView keeps only one of these limits, whichever was set last.
        if (compact) message.maxLines = 3 else message.maxHeight = dp(160)
        buttons.layoutParams = LinearLayout.LayoutParams(
            if (compact) {
                LinearLayout.LayoutParams.WRAP_CONTENT
            } else {
                LinearLayout.LayoutParams.MATCH_PARENT
            },
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        task.visibility = if (mode == Mode.FINISHED) View.GONE else View.VISIBLE
        if (message.text.toString() != text) {
            message.text = text
            message.scrollTo(0, 0)
        }
        allow.visibility = if (mode == Mode.WAITING) View.VISIBLE else View.GONE
        skip.visibility = if (mode == Mode.WAITING) View.VISIBLE else View.GONE
        close.setText(closeText)
        close.setOnClickListener { onClose() }
        params.width = if (compact) {
            WindowManager.LayoutParams.WRAP_CONTENT
        } else {
            minOf(screenWidth, dp(480))
        }
        // On wide screens the middle is the fold; stay to one side of it.
        val side = if (screenWidth >= dp(600)) Gravity.END else Gravity.CENTER_HORIZONTAL
        params.gravity = (params.gravity and Gravity.VERTICAL_GRAVITY_MASK) or side
        updateHeader()
        if (attached) windowManager.updateViewLayout(panel, params) else attach()
    }

    private fun showMarkers(points: List<Pair<Float, Float>>) {
        removeMarkers()
        if (removed) return
        val size = dp(56)
        markers = points.map { (x, y) ->
            View(service).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(dp(5), AMBER)
                    setColor(0x33FFB300)
                }
                val position = WindowManager.LayoutParams(
                    size,
                    size,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    this.x = x.toInt() - size / 2
                    this.y = y.toInt() - size / 2
                    fitInsetsTypes = 0
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                windowManager.addView(this, position)
            }
        }
    }

    private fun removeMarkers() {
        markers.forEach(windowManager::removeViewImmediate)
        markers = emptyList()
    }

    private fun keepScreenOn(on: Boolean) {
        val flags = if (on) {
            params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        if (flags == params.flags) return
        params.flags = flags
        if (attached) windowManager.updateViewLayout(panel, params)
    }

    private fun place(edge: Int) {
        val gravity = edge or (params.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
        if (params.gravity == gravity) return
        params.gravity = gravity
        if (attached) windowManager.updateViewLayout(panel, params)
    }

    private fun attach() {
        if (attached || removed) return
        windowManager.addView(panel, params)
        attached = true
    }

    private fun detach() {
        if (!attached) return
        windowManager.removeViewImmediate(panel)
        attached = false
    }

    private fun dp(value: Int) = (value * density).toInt()

    private companion object {
        const val AMBER = 0xFFFFB300.toInt()
    }
}
