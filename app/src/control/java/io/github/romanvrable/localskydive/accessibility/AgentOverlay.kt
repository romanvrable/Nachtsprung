package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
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
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** Status, approval and Stop controls shown over other apps during a task. */
internal class AgentOverlay(
    private val service: AccessibilityService,
    private val onStop: () -> Unit,
) {
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var attached = false
    private var removed = false
    private var markers = emptyList<View>()

    private val message = TextView(service).apply {
        textSize = 14f
        setTextColor(Color.WHITE)
        // Approval questions are never cut off.
        maxHeight = (160 * density).toInt()
        movementMethod = ScrollingMovementMethod()
    }
    private val allow = Button(service).apply { setText(R.string.agent_allow) }
    private val skip = Button(service).apply { setText(R.string.agent_skip) }
    private val close = Button(service)
    private val panel = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xEE202124.toInt())
        setPadding(32, 24, 32, 16)
        addView(message)
        addView(
            LinearLayout(context).apply {
                gravity = Gravity.END
                addView(allow)
                addView(skip)
                addView(close)
            },
        )
    }
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP }

    fun showRunning(status: String) {
        keepScreenOn(true)
        show(status, approval = false, closeText = R.string.agent_stop, onClose = onStop)
    }

    fun showResult(result: String) {
        // A finished task must not keep an unattended phone awake and unlocked.
        keepScreenOn(false)
        removeMarkers()
        show(result, approval = false, closeText = R.string.agent_close, onClose = ::detach)
    }

    /** Waits for the user, marking where the step would act. */
    suspend fun confirm(question: String, marks: List<Pair<Float, Float>>): Approval {
        val screenHeight = windowManager.maximumWindowMetrics.bounds.height()
        // Keep the panel away from what it asks about.
        place(if (marks.any { it.second < screenHeight * 0.4f }) Gravity.BOTTOM else Gravity.TOP)
        showMarkers(marks)
        return try {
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
                show(question, approval = true, closeText = R.string.agent_stop) { answer(Approval.STOP) }
                panel.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        } finally {
            removeMarkers()
            place(Gravity.TOP)
            // Restores a working Stop button for the rest of the step.
            showRunning(service.getString(R.string.agent_working))
        }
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
        removeMarkers()
        detach()
        removed = true
    }

    private fun show(text: String, approval: Boolean, closeText: Int, onClose: () -> Unit) {
        message.text = text
        message.scrollTo(0, 0)
        allow.visibility = if (approval) View.VISIBLE else View.GONE
        skip.visibility = if (approval) View.VISIBLE else View.GONE
        close.setText(closeText)
        close.setOnClickListener { onClose() }
        attach()
    }

    private fun showMarkers(points: List<Pair<Float, Float>>) {
        removeMarkers()
        if (removed) return
        val size = (56 * density).toInt()
        markers = points.map { (x, y) ->
            View(service).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke((5 * density).toInt(), 0xFFFFB300.toInt())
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
        if (params.gravity == edge) return
        params.gravity = edge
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
}
