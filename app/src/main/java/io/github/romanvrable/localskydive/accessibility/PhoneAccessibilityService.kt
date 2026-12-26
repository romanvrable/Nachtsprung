package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.View
import android.view.Display
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.ScreenElement
import io.github.romanvrable.localskydive.agent.ScreenObservation
import io.github.romanvrable.localskydive.agent.ScreenObservationRepository
import java.lang.ref.WeakReference

class PhoneAccessibilityService : AccessibilityService() {
    private var statusPill: TextView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        connectedService = WeakReference(this)
        showStatusPill()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        statusPill?.let { view ->
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(view)
        }
        statusPill = null
        if (connectedService?.get() === this) connectedService = null
        super.onDestroy()
    }

    private fun captureCurrentScreen(callback: (Result<ScreenObservation>) -> Unit) {
        val root = rootInActiveWindow
        if (root == null) {
            callback(Result.failure(IllegalStateException("No active screen is available")))
            return
        }
        val packageName = root.packageName?.toString().orEmpty()
        val windowId = root.windowId
        val window = root.window
        val displayId = window?.displayId ?: Display.DEFAULT_DISPLAY
        val initialBounds = Rect().also(root::getBoundsInScreen)
        val elements = collectElements(root)
        statusPill?.visibility = View.INVISIBLE

        try {
            takeScreenshot(
                displayId,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        val result = try {
                            val currentRoot = rootInActiveWindow
                            val currentBounds = Rect()
                            currentRoot?.getBoundsInScreen(currentBounds)
                            check(currentRoot != null && currentRoot.windowId == windowId &&
                                currentRoot.packageName?.toString() == packageName &&
                                (currentRoot.window?.displayId ?: Display.DEFAULT_DISPLAY) == displayId &&
                                currentBounds == initialBounds
                            ) { "The active window changed. Capture the screen again." }
                            val hardwareBitmap = Bitmap.wrapHardwareBuffer(
                                buffer,
                                screenshot.colorSpace,
                            ) ?: throw IllegalStateException("Could not read the screen capture")
                            try {
                                Result.success(
                                    ScreenObservation(
                                        packageName = packageName,
                                        displayWidth = hardwareBitmap.width,
                                        displayHeight = hardwareBitmap.height,
                                        screenshot = copyScreenshot(hardwareBitmap),
                                        elements = elements,
                                    ),
                                )
                            } finally {
                                hardwareBitmap.recycle()
                            }
                        } catch (error: RuntimeException) {
                            Result.failure(error)
                        } finally {
                            buffer.close()
                            statusPill?.visibility = View.VISIBLE
                        }
                        callback(result)
                    }

                    override fun onFailure(errorCode: Int) {
                        statusPill?.visibility = View.VISIBLE
                        callback(
                            Result.failure(
                                IllegalStateException(
                                    "Android screen capture failed (code $errorCode)",
                                ),
                            ),
                        )
                    }
                },
            )
        } catch (error: RuntimeException) {
            statusPill?.visibility = View.VISIBLE
            callback(Result.failure(error))
        }
    }

    private fun copyScreenshot(hardwareBitmap: Bitmap): Bitmap {
        val scale = minOf(
            1f,
            MAX_SCREENSHOT_EDGE.toFloat() / maxOf(hardwareBitmap.width, hardwareBitmap.height),
        )
        val sizedBitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                hardwareBitmap,
                (hardwareBitmap.width * scale).toInt().coerceAtLeast(1),
                (hardwareBitmap.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            hardwareBitmap
        }
        return try {
            sizedBitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Could not prepare the screen capture")
        } finally {
            if (sizedBitmap !== hardwareBitmap) sizedBitmap.recycle()
        }
    }

    private fun collectElements(root: AccessibilityNodeInfo): List<ScreenElement> {
        val elements = mutableListOf<ScreenElement>()
        var totalTextLength = 0
        var visitedNodes = 0

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (++visitedNodes > MAX_VISITED_NODES ||
                elements.size >= MAX_SCREEN_ELEMENTS || depth > MAX_TREE_DEPTH
            ) return
            if (!node.isVisibleToUser || node.isPassword) return
            val text = node.text?.toString().orEmpty().take(MAX_ELEMENT_TEXT)
            val description = node.contentDescription?.toString()
                .orEmpty()
                .take(MAX_ELEMENT_TEXT)
            if (text.isNotBlank() || description.isNotBlank()) {
                val remaining = MAX_TOTAL_TEXT - totalTextLength
                if (remaining > 0) {
                    val boundedText = text.take(remaining)
                    val boundedDescription = description.take(
                        (remaining - boundedText.length).coerceAtLeast(0),
                    )
                    totalTextLength += boundedText.length + boundedDescription.length
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    elements += ScreenElement(
                        text = boundedText,
                        contentDescription = boundedDescription,
                        className = node.className?.toString().orEmpty(),
                        left = bounds.left,
                        top = bounds.top,
                        right = bounds.right,
                        bottom = bounds.bottom,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                    )
                }
            }
            for (index in 0 until node.childCount) {
                if (elements.size >= MAX_SCREEN_ELEMENTS || visitedNodes >= MAX_VISITED_NODES) break
                node.getChild(index)?.let { visit(it, depth + 1) }
            }
        }

        visit(root, 0)
        return elements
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
            setOnClickListener {
                val requestId = ScreenObservationRepository.beginCapture()
                if (requestId != null) {
                    captureCurrentScreen {
                        ScreenObservationRepository.completeCapture(requestId, it)
                    }
                }
            }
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
        private const val MAX_SCREENSHOT_EDGE = 1_280
        private const val MAX_SCREEN_ELEMENTS = 300
        private const val MAX_VISITED_NODES = 2_000
        private const val MAX_TREE_DEPTH = 20
        private const val MAX_ELEMENT_TEXT = 160
        private const val MAX_TOTAL_TEXT = 8_000
        @Volatile
        private var connectedService: WeakReference<PhoneAccessibilityService>? = null

        fun captureScreen(callback: (Result<ScreenObservation>) -> Unit): Boolean {
            val service = connectedService?.get() ?: return false
            service.captureCurrentScreen(callback)
            return true
        }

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
