package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import io.github.romanvrable.localskydive.R

class PhoneAccessibilityService : AccessibilityService() {
    private var statusPill: TextView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        showStatusPill()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        statusPill?.let { view ->
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(view)
        }
        statusPill = null
        super.onDestroy()
    }

    private fun showStatusPill() {
        val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val pill = TextView(this).apply {
            text = getString(R.string.accessibility_overlay_status)
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xDD202124.toInt())
            setPadding(32, 16, 32, 16)
            contentDescription = getString(R.string.accessibility_overlay_description)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 12
        }
        windowManager.addView(pill, params)
        statusPill = pill
    }

    companion object {
        fun isEnabled(context: Context): Boolean {
            val component = ComponentName(context, PhoneAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return enabledServices.split(':').any { it.equals(component.flattenToString(), ignoreCase = true) }
        }
    }
}
