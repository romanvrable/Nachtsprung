package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import io.github.romanvrable.localskydive.agent.ScreenArea
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * A pointer that glides to where the agent is about to act and ripples where it taps. It is drawn
 * on a full-screen layer that touches pass through, and hidden while the screen is captured.
 */
internal class CursorOverlay(private val service: AccessibilityService) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var view: Pointer? = null
    // The tip of the arrow. Not named x/y: inside Pointer those would mean View's own position.
    private var tipX = 0f
    private var tipY = 0f
    private var placed = false
    private var glide: ValueAnimator? = null
    private var removed = false

    var hidden = false
        set(value) {
            field = value
            view?.visibility = if (value) View.INVISIBLE else View.VISIBLE
        }

    /** Glides to a point on the screen, in pixels, and returns once there. */
    suspend fun moveTo(toX: Float, toY: Float) {
        val pointer = attach() ?: return
        val animator = animate(toX, toY, 350, DecelerateInterpolator(1.6f))
        suspendCancellableCoroutine { continuation ->
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            })
            continuation.invokeOnCancellation { pointer.post(animator::cancel) }
            animator.start()
        }
    }

    /** Moves along a swipe while the gesture itself runs. */
    fun follow(fromX: Float, fromY: Float, toX: Float, toY: Float, millis: Long) {
        attach() ?: return
        tipX = fromX
        tipY = fromY
        placed = true
        animate(toX, toY, millis, LinearInterpolator()).start()
    }

    fun tap(times: Int = 1) {
        view?.ripple(times)
    }

    /** The part of the screen the pointer covers, or null while it is not shown. */
    fun area(): ScreenArea? {
        if (view == null || hidden || !placed) return null
        val margin = (4 * density).toInt()
        return ScreenArea(
            tipX.toInt() - margin,
            tipY.toInt() - margin,
            tipX.toInt() + (ARROW_WIDTH * density).toInt() + margin,
            tipY.toInt() + (ARROW_HEIGHT * density).toInt() + margin,
        )
    }

    fun clear() {
        glide?.cancel()
        view?.let { windows.removeViewImmediate(it) }
        view = null
        placed = false
    }

    fun remove() {
        clear()
        removed = true
    }

    private fun animate(toX: Float, toY: Float, millis: Long, curve: android.animation.TimeInterpolator): ValueAnimator {
        glide?.cancel()
        if (!placed) {
            // Start below the target so the first move is visible.
            tipX = toX
            tipY = toY + 200 * density
            placed = true
        }
        val fromX = tipX
        val fromY = tipY
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = millis
            interpolator = curve
            addUpdateListener {
                val progress = it.animatedValue as Float
                tipX = fromX + (toX - fromX) * progress
                tipY = fromY + (toY - fromY) * progress
                view?.invalidate()
            }
            glide = this
        }
    }

    private fun attach(): Pointer? {
        view?.let { return it }
        if (removed) return null
        val pointer = Pointer()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        pointer.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        windows.addView(pointer, params)
        view = pointer
        return pointer
    }

    private inner class Pointer : View(service) {
        private val origin = IntArray(2)
        private var rippleAt = 0f to 0f
        private var ripple: ValueAnimator? = null
        private var rippleProgress = 1f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
        private val arrow = Path().apply {
            moveTo(0f, 0f)
            lineTo(0f, 26f)
            lineTo(7f, 19.5f)
            lineTo(11.5f, ARROW_HEIGHT)
            lineTo(16f, 28f)
            lineTo(11.5f, 18f)
            lineTo(ARROW_WIDTH, 18f)
            close()
        }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun ripple(times: Int) {
            rippleAt = tipX to tipY
            ripple?.cancel()
            ripple = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 450
                repeatCount = times - 1
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    rippleProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (!placed) return
            getLocationOnScreen(origin)
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            if (rippleProgress < 1f) {
                val (atX, atY) = rippleAt
                paint.style = Paint.Style.FILL
                paint.color = AMBER
                paint.alpha = (90 * (1 - rippleProgress)).toInt()
                canvas.drawCircle(atX, atY, (8 + 28 * rippleProgress) * density, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3 * density
                paint.alpha = (255 * (1 - rippleProgress)).toInt()
                canvas.drawCircle(atX, atY, (8 + 28 * rippleProgress) * density, paint)
            }
            canvas.translate(tipX, tipY)
            canvas.scale(density, density)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 4f
            paint.color = 0x66000000
            canvas.drawPath(arrow, paint)
            paint.strokeWidth = 2f
            paint.color = 0xFFFFFFFF.toInt()
            canvas.drawPath(arrow, paint)
            paint.style = Paint.Style.FILL
            paint.color = AMBER
            canvas.drawPath(arrow, paint)
        }
    }

    private companion object {
        const val AMBER = 0xFFFFB300.toInt()
        const val ARROW_WIDTH = 19f
        const val ARROW_HEIGHT = 30f
    }
}
