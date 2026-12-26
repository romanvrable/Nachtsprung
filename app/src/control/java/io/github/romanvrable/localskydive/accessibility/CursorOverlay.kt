package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import io.github.romanvrable.localskydive.agent.ScreenArea
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The agent's cursor: visible for the whole task, it glides to where it acts, ripples where it
 * taps and pulses while the model thinks. It is drawn on a full-screen layer that touches pass
 * through, and hidden while the screen is captured.
 */
internal class CursorOverlay(private val service: AccessibilityService) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var view: Layer? = null
    // The tip of the cursor. Not named x/y: inside Layer those would mean View's own position.
    private var tipX = 0f
    private var tipY = 0f
    private var placed = false
    private var glide: ValueAnimator? = null
    private var removed = false
    private var marks = emptyList<PointF>()

    /** Called whenever the cursor moves. */
    var onMove: () -> Unit = {}

    /** The nearest edge of the thought bubble, which small dots lead to, or null without one. */
    var bubbleEdge: PointF? = null
        set(value) {
            field = value
            view?.invalidate()
        }

    var thinking = false
        set(value) {
            field = value
            view?.breathe()
        }

    var hidden = false
        set(value) {
            field = value
            view?.visibility = if (value) View.INVISIBLE else View.VISIBLE
        }

    val tip: PointF? get() = if (placed) PointF(tipX, tipY) else null

    /** Puts the cursor on screen, where it last was. */
    fun show() {
        if (!placed) {
            val screen = windows.maximumWindowMetrics.bounds
            tipX = screen.width() * 0.5f
            tipY = screen.height() * 0.62f
            placed = true
        }
        attach()
        onMove()
    }

    /** Glides to a point on the screen, in pixels, and returns once there. */
    suspend fun moveTo(toX: Float, toY: Float) {
        val layer = attach() ?: return
        val animator = animate(toX, toY, 420, PathInterpolator(0.3f, 0f, 0.15f, 1f))
        suspendCancellableCoroutine { continuation ->
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            })
            continuation.invokeOnCancellation { layer.post(animator::cancel) }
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

    /** Rings around the places an approval is asked about. */
    fun mark(points: List<PointF>) {
        marks = points
        view?.breathe()
    }

    /** The parts of the screen the cursor covers, leaving out anything not shown. */
    fun areas(): List<ScreenArea> {
        if (view == null || hidden || !placed) return emptyList()
        val halo = 34 * density
        val pointer = ScreenArea(
            (tipX - halo).toInt(),
            (tipY - halo).toInt(),
            (tipX + SIZE * density + halo / 2).toInt(),
            (tipY + SIZE * density + halo / 2).toInt(),
        )
        val dots = bubbleEdge?.let {
            val pad = 8 * density
            ScreenArea(
                (min(tipX, it.x) - pad).toInt(),
                (min(tipY, it.y) - pad).toInt(),
                (max(tipX, it.x) + pad).toInt(),
                (max(tipY, it.y) + pad).toInt(),
            )
        }
        return listOfNotNull(pointer, dots)
    }

    fun clear() {
        glide?.cancel()
        view?.let {
            it.stopAnimations()
            windows.removeViewImmediate(it)
        }
        view = null
        marks = emptyList()
        bubbleEdge = null
    }

    fun remove() {
        clear()
        removed = true
    }

    private fun animate(toX: Float, toY: Float, millis: Long, curve: TimeInterpolator): ValueAnimator {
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
                onMove()
            }
            glide = this
        }
    }

    private fun attach(): Layer? {
        view?.let { return it }
        if (removed) return null
        val layer = Layer()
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
        layer.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        windows.addView(layer, params)
        view = layer
        layer.breathe()
        return layer
    }

    private inner class Layer : View(service) {
        private val origin = IntArray(2)
        private var rippleAt = PointF()
        private var ripple: ValueAnimator? = null
        private var rippleProgress = 1f
        private var breathing: ValueAnimator? = null
        private var breath = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val arrow = Path().apply {
            moveTo(0f, 0f)
            lineTo(SIZE, SIZE * 0.4f)
            lineTo(SIZE * 0.56f, SIZE * 0.56f)
            lineTo(SIZE * 0.4f, SIZE)
            close()
        }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        /** Breathes while thinking or while asking about a marked place. */
        fun breathe() {
            val wanted = thinking || marks.isNotEmpty()
            if (wanted && breathing == null) {
                breathing = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1_400
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        breath = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else if (!wanted) {
                breathing?.cancel()
                breathing = null
            }
            invalidate()
        }

        fun stopAnimations() {
            breathing?.cancel()
            ripple?.cancel()
        }

        fun ripple(times: Int) {
            rippleAt = PointF(tipX, tipY)
            ripple?.cancel()
            ripple = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 500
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
            for (mark in marks) ring(canvas, mark.x, mark.y, 26 + 5 * breath, 0.95f - breath * 0.5f, 0.18f)
            if (thinking) ring(canvas, tipX, tipY, 8 + 24 * breath, 1f - breath, 0.12f * (1f - breath))
            if (rippleProgress < 1f) {
                val fading = 1f - rippleProgress
                ring(canvas, rippleAt.x, rippleAt.y, 8 + 40 * rippleProgress, fading, 0.3f * fading)
                ring(canvas, rippleAt.x, rippleAt.y, 4 + 22 * rippleProgress, fading, 0f)
            }
            bubbleEdge?.let { edge -> thoughtDots(canvas, edge) }
            canvas.translate(tipX, tipY)
            canvas.scale(density, density)
            // A soft stroke for the glow: a blurred shadow costs more on every frame.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 9f
            paint.color = GLOW
            canvas.drawPath(arrow, paint)
            paint.style = Paint.Style.FILL
            paint.color = ACID
            canvas.drawPath(arrow, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f
            paint.color = INK_BG
            canvas.drawPath(arrow, paint)
        }

        private fun thoughtDots(canvas: Canvas, edge: PointF) {
            for ((along, radius) in listOf(0.42f to 3.5f, 0.74f to 5.5f)) {
                val atX = tipX + (edge.x - tipX) * along
                val atY = tipY + (edge.y - tipY) * along
                paint.style = Paint.Style.FILL
                paint.color = INK_BG
                canvas.drawCircle(atX, atY, radius * density, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * density
                paint.color = ACID
                canvas.drawCircle(atX, atY, radius * density, paint)
            }
        }

        private fun ring(canvas: Canvas, atX: Float, atY: Float, radius: Float, alpha: Float, fill: Float) {
            paint.color = ACID
            if (fill > 0f) {
                paint.style = Paint.Style.FILL
                paint.alpha = (fill * 255).toInt()
                canvas.drawCircle(atX, atY, radius * density, paint)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f * density
            paint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
            canvas.drawCircle(atX, atY, radius * density, paint)
        }
    }

    companion object {
        /** Width and height of the cursor, in dp. */
        const val SIZE = 30f
        const val ACID = 0xFFC2FE0B.toInt()
        const val INK_BG = 0xFF070709.toInt()
        private const val GLOW = 0x40C2FE0B
    }
}
