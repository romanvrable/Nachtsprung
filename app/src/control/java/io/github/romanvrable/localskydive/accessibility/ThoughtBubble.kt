package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import io.github.romanvrable.localskydive.agent.ScreenArea

/** The cursor's thought bubble: what the agent is doing, with Stop, approvals and the result. */
internal class ThoughtBubble(private val service: AccessibilityService) {
    enum class Style { PRIMARY, PLAIN, DANGER }

    class Action(val label: CharSequence, val style: Style, val onClick: () -> Unit)

    private val windows = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var shownActions = emptyList<String>()
    private var headerAction: Action? = null
    var attached = false
        private set
    private var removed = false

    private val header = TextView(service).apply {
        textSize = 11f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        letterSpacing = 0.08f
        isAllCaps = true
    }
    private val corner = pill(Style.DANGER).apply { setOnClickListener { headerAction?.onClick() } }
    private val body = TextView(service).apply {
        textSize = 15f
        setTextColor(INK)
        // Approval questions are never cut off; long ones scroll.
        movementMethod = ScrollingMovementMethod()
    }
    private val detail = TextView(service).apply {
        textSize = 12f
        setTextColor(MUTED)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val buttons = LinearLayout(service).apply {
        gravity = Gravity.END
        setPadding(0, dp(8), 0, 0)
    }
    private val card = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(SURFACE)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1.5f), EDGE)
        }
        setPadding(dp(14), dp(8), dp(10), dp(12))
        addView(
            LinearLayout(service).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(36)
                addView(header, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(corner)
            },
        )
        addView(body)
        addView(detail)
        addView(buttons)
    }
    private val params = WindowManager.LayoutParams(
        dp(RUNNING_WIDTH),
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    fun render(
        title: CharSequence,
        titleColor: Int,
        text: CharSequence,
        note: CharSequence,
        stop: Action?,
        actions: List<Action>,
        lines: Int,
    ) {
        header.text = title
        header.setTextColor(titleColor)
        if (body.text.toString() != text.toString()) {
            body.text = text
            body.scrollTo(0, 0)
        }
        body.maxLines = lines
        detail.text = note
        detail.visibility = if (note.isEmpty()) View.GONE else View.VISIBLE
        headerAction = stop
        corner.visibility = if (stop == null) View.GONE else View.VISIBLE
        stop?.let { corner.text = it.label }
        // Buttons are only rebuilt when they change, so a tap is never lost to a redraw.
        val labels = actions.map { it.label.toString() }
        if (labels != shownActions) {
            shownActions = labels
            buttons.removeAllViews()
        }
        if (buttons.childCount == 0) {
            for (action in actions) {
                buttons.addView(
                    pill(action.style).apply { this.text = action.label },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(8) },
                )
            }
        }
        actions.forEachIndexed { index, action -> buttons.getChildAt(index).setOnClickListener { action.onClick() } }
        buttons.visibility = if (actions.isEmpty()) View.GONE else View.VISIBLE
        val screen = windows.maximumWindowMetrics.bounds.width()
        params.width = minOf(screen - dp(16), dp(if (actions.isEmpty()) RUNNING_WIDTH else ASKING_WIDTH))
    }

    /**
     * Puts the bubble above the cursor's [tip], or below it near the top of the screen. Returns
     * the point of its edge that the thought dots lead to, or null while it is not shown.
     */
    fun place(tip: PointF): PointF? {
        if (!attached) return null
        val screen = windows.maximumWindowMetrics.bounds
        card.measure(
            View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height = card.measuredHeight
        val margin = dp(8)
        val x = (tip.x - dp(36)).toInt().coerceIn(margin, maxOf(margin, screen.width() - params.width - margin))
        val above = tip.y.toInt() - height - dp(ABOVE_GAP)
        val isAbove = above >= dp(TOP_INSET)
        val y = if (isAbove) above else (tip.y.toInt() + dp(BELOW_GAP)).coerceAtMost(screen.height() - height - margin)
        params.x = x
        params.y = y
        windows.updateViewLayout(card, params)
        val edgeX = tip.x.coerceIn(x + dp(20f).toFloat(), x + params.width - dp(20f).toFloat())
        return PointF(edgeX, (if (isAbove) y + height else y).toFloat())
    }

    fun area(): ScreenArea? {
        if (!attached) return null
        val at = IntArray(2)
        card.getLocationOnScreen(at)
        return ScreenArea(at[0], at[1], at[0] + card.width, at[1] + card.height)
    }

    fun keepScreenOn(on: Boolean) {
        val flags = if (on) {
            params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        if (flags == params.flags) return
        params.flags = flags
        if (attached) windows.updateViewLayout(card, params)
    }

    fun vibrate() {
        card.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    fun attach() {
        if (attached || removed) return
        windows.addView(card, params)
        attached = true
    }

    fun detach() {
        if (!attached) return
        windows.removeViewImmediate(card)
        attached = false
    }

    fun remove() {
        detach()
        removed = true
    }

    private fun pill(style: Style) = TextView(service).apply {
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        minHeight = dp(36)
        minWidth = dp(64)
        setPadding(dp(14), 0, dp(14), 0)
        val shape = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(if (style == Style.PRIMARY) CursorOverlay.ACID else 0)
            setStroke(
                dp(1),
                when (style) {
                    Style.PRIMARY -> CursorOverlay.ACID
                    Style.PLAIN -> OUTLINE
                    Style.DANGER -> CORAL
                },
            )
        }
        background = RippleDrawable(ColorStateList.valueOf(OUTLINE), shape, null)
        setTextColor(
            when (style) {
                Style.PRIMARY -> CursorOverlay.INK_BG
                Style.PLAIN -> INK
                Style.DANGER -> CORAL
            },
        )
        isClickable = true
        isFocusable = true
    }

    private fun dp(value: Int) = (value * density).toInt()

    private fun dp(value: Float) = (value * density).toInt()

    companion object {
        const val INK = 0xFFEDEDED.toInt()
        const val CORAL = 0xFFFF2A5F.toInt()
        private const val MUTED = 0xFF9898A4.toInt()
        private const val SURFACE = 0xF20C0C10.toInt()
        private const val EDGE = 0x80C2FE0B.toInt()
        private const val OUTLINE = 0x40EDEDED
        private const val RUNNING_WIDTH = 264
        private const val ASKING_WIDTH = 320
        private const val TOP_INSET = 44
        private const val ABOVE_GAP = 36
        private const val BELOW_GAP = 48
    }
}
