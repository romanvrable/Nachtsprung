package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.github.romanvrable.localskydive.R
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** Status, approval and Stop controls shown over other apps during a task. */
internal class AgentOverlay(
    private val service: AccessibilityService,
    private val onStop: () -> Unit,
) {
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private var attached = false
    private var removed = false

    private val message = TextView(service).apply {
        textSize = 14f
        setTextColor(Color.WHITE)
        maxLines = 5
        ellipsize = TextUtils.TruncateAt.END
    }
    private val allow = Button(service).apply { setText(R.string.agent_allow) }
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
                addView(close)
            },
        )
    }
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP }

    fun showRunning(status: String) {
        show(status, allowVisible = false, closeText = R.string.agent_stop, onClose = onStop)
    }

    fun showResult(result: String) {
        show(result, allowVisible = false, closeText = R.string.agent_close, onClose = ::detach)
    }

    /** Waits for the user. Stop declines and ends the task. */
    suspend fun confirm(question: String): Boolean = suspendCancellableCoroutine { continuation ->
        fun answer(value: Boolean) {
            if (continuation.isActive) continuation.resume(value)
        }
        allow.setOnClickListener { answer(true) }
        show(question, allowVisible = true, closeText = R.string.agent_stop) { answer(false) }
    }

    /** Takes the panel off screen so it is neither captured nor touched by [block]. */
    suspend fun <T> hidden(block: suspend () -> T): T {
        val wasAttached = attached
        detach()
        return try {
            // Give the compositor a few frames before a screenshot or gesture.
            if (wasAttached) delay(150)
            block()
        } finally {
            if (wasAttached) attach()
        }
    }

    fun remove() {
        detach()
        removed = true
    }

    private fun show(text: String, allowVisible: Boolean, closeText: Int, onClose: () -> Unit) {
        message.text = text
        allow.visibility = if (allowVisible) View.VISIBLE else View.GONE
        close.setText(closeText)
        close.setOnClickListener { onClose() }
        attach()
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
