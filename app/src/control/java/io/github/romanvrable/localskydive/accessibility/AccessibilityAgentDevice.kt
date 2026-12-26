package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import io.github.romanvrable.localskydive.agent.ActionTarget
import io.github.romanvrable.localskydive.agent.AgentAction
import io.github.romanvrable.localskydive.agent.AgentDevice
import io.github.romanvrable.localskydive.agent.ScreenCapture
import io.github.romanvrable.localskydive.agent.ScreenPoint
import io.github.romanvrable.localskydive.agent.ScrollDirection
import io.github.romanvrable.localskydive.agent.SubmitKind
import io.github.romanvrable.localskydive.agent.screenshotSize
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Operates the phone for one task through the Accessibility service. */
internal class AccessibilityAgentDevice(
    private val service: PhoneAccessibilityService,
    private val overlay: AgentOverlay,
) : AgentDevice {

    override fun isLocked(): Boolean =
        service.getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !service.getSystemService(PowerManager::class.java).isInteractive

    override suspend fun capture(): ScreenCapture = withContext(Dispatchers.Main) {
        overlay.hidden {
            var packageName = activePackage()
            // The active window can be briefly unavailable during app transitions.
            repeat(4) {
                if (packageName != null) return@repeat
                delay(500)
                packageName = activePackage()
            }
            val screenshot = screenshot()
            withContext(Dispatchers.Default) { encode(screenshot, packageName) }
        }
    }

    override suspend fun target(action: AgentAction, screen: ScreenCapture): ActionTarget =
        withContext(Dispatchers.Main) {
            val packageName = activePackage()
            fun touch(point: ScreenPoint): ActionTarget {
                val (x, y) = pixel(point, screen)
                return nodeTarget(packageName, x.toInt(), y.toInt(), screen)
            }
            when (action) {
                is AgentAction.Click -> touch(action.point)
                is AgentAction.DoubleTap -> touch(action.point)
                is AgentAction.LongPress -> touch(action.point)
                is AgentAction.Drag -> {
                    val from = touch(action.from)
                    from.copy(labels = from.labels + touch(action.to).labels)
                }
                is AgentAction.InputText, AgentAction.KeyboardEnter -> ActionTarget(
                    packageName,
                    isPassword = focusedField()?.isPassword == true || editorIsPassword(),
                    submit = submitKind(),
                )
                else -> ActionTarget(packageName)
            }
        }

    override suspend fun perform(action: AgentAction, screen: ScreenCapture): String? =
        withContext(Dispatchers.Main) {
            val failed = "Android did not perform the gesture"
            when (action) {
                is AgentAction.Click -> touchGesture { tap(pixel(action.point, screen)) }
                is AgentAction.DoubleTap -> touchGesture {
                    val at = pixel(action.point, screen)
                    gesture(stroke(at, at, 0, 60), stroke(at, at, 150, 60))
                }
                is AgentAction.LongPress -> touchGesture {
                    val at = pixel(action.point, screen)
                    gesture(stroke(at, at, 0, 1_000))
                }
                is AgentAction.Drag -> touchGesture {
                    gesture(stroke(pixel(action.from, screen), pixel(action.to, screen), 0, 400))
                }
                is AgentAction.Scroll -> touchGesture { scroll(action.direction, screen) }
                is AgentAction.InputText -> type(action.text)
                AgentAction.KeyboardEnter -> pressEnter()
                AgentAction.NavigateBack ->
                    failed.takeUnless { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
                AgentAction.NavigateHome ->
                    failed.takeUnless { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
                AgentAction.Wait -> {
                    delay(2_000)
                    null
                }
                is AgentAction.Answer, is AgentAction.Status -> null
            }
        }

    override suspend fun confirm(question: String): Boolean =
        withContext(Dispatchers.Main) { overlay.confirm(question) }

    /** Waits for the app's Accessibility events to go quiet rather than guessing a delay. */
    override suspend fun settle() {
        val started = SystemClock.uptimeMillis()
        delay(800)
        while (SystemClock.uptimeMillis() - service.lastScreenEvent < 700 &&
            SystemClock.uptimeMillis() - started < 6_000
        ) {
            delay(100)
        }
    }

    private suspend fun touchGesture(block: suspend () -> Boolean): String? =
        if (overlay.hidden(block)) null else "Android did not perform the gesture"

    private fun activePackage(): String? = service.rootInActiveWindow?.packageName?.toString()

    private fun pixel(point: ScreenPoint, screen: ScreenCapture): Pair<Float, Float> =
        (point.x * screen.width / 1000f).coerceIn(0f, screen.width - 1f) to
            (point.y * screen.height / 1000f).coerceIn(0f, screen.height - 1f)

    private suspend fun tap(at: Pair<Float, Float>): Boolean = gesture(stroke(at, at, 0, 60))

    private suspend fun scroll(direction: ScrollDirection, screen: ScreenCapture): Boolean {
        // Same finger travel as the Sico harness: scrolling down swipes up.
        val unit = screen.width / 10f
        val (dx, dy) = when (direction) {
            ScrollDirection.DOWN -> 0f to -4f
            ScrollDirection.UP -> 0f to 4f
            ScrollDirection.LEFT -> -2f to 0f
            ScrollDirection.RIGHT -> 2f to 0f
        }
        val from = screen.width / 2f to screen.height / 2f
        val to = (from.first + dx * unit).coerceIn(0f, screen.width - 1f) to
            (from.second + dy * unit).coerceIn(0f, screen.height - 1f)
        return gesture(stroke(from, to, 0, 400))
    }

    private fun stroke(
        from: Pair<Float, Float>,
        to: Pair<Float, Float>,
        start: Long,
        duration: Long,
    ): GestureDescription.StrokeDescription {
        val path = Path().apply {
            moveTo(from.first, from.second)
            if (from != to) lineTo(to.first, to.second)
        }
        return GestureDescription.StrokeDescription(path, start, duration)
    }

    private suspend fun gesture(vararg strokes: GestureDescription.StrokeDescription): Boolean =
        suspendCancellableCoroutine { continuation ->
            val description = GestureDescription.Builder()
                .apply { strokes.forEach(::addStroke) }
                .build()
            val accepted = service.dispatchGesture(
                description,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                },
                null,
            )
            if (!accepted && continuation.isActive) continuation.resume(false)
        }

    private fun focusedField(): AccessibilityNodeInfo? =
        service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    private fun type(text: String): String? {
        if (Build.VERSION.SDK_INT >= 33) {
            val inputMethod = service.inputMethod
            val connection = inputMethod?.currentInputConnection
            if (connection != null && inputMethod.currentInputStarted) {
                connection.commitText(text, 1, null)
                return null
            }
        }
        val field = focusedField()
        if (field == null || !field.isEditable) return "No text field is focused"
        val existing = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val start = field.textSelectionStart.takeIf { it in 0..existing.length } ?: existing.length
        val end = field.textSelectionEnd.takeIf { it in start..existing.length } ?: start
        val value = existing.substring(0, start) + text + existing.substring(end)
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
            return "Android could not type into this field"
        }
        field.performAction(
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + text.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + text.length)
            },
        )
        return null
    }

    private fun pressEnter(): String? {
        if (Build.VERSION.SDK_INT >= 33) {
            val inputMethod = service.inputMethod
            val editor = inputMethod?.currentInputEditorInfo
            val connection = inputMethod?.currentInputConnection
            if (editor != null && connection != null && inputMethod.currentInputStarted) {
                val action = editor.imeOptions and EditorInfo.IME_MASK_ACTION
                if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                    connection.performEditorAction(action)
                } else {
                    connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
                return null
            }
        }
        val entered = focusedField()?.performAction(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id,
        ) == true
        return if (entered) null else "No text field accepted Enter"
    }

    private fun editorInfo(): EditorInfo? =
        if (Build.VERSION.SDK_INT >= 33) service.inputMethod?.currentInputEditorInfo else null

    private fun submitKind(): SubmitKind =
        when (editorInfo()?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)) {
            EditorInfo.IME_ACTION_SEND -> SubmitKind.SEND
            EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_DONE,
            -> SubmitKind.HARMLESS
            else -> SubmitKind.UNKNOWN
        }

    private fun editorIsPassword(): Boolean {
        val inputType = editorInfo()?.inputType ?: return false
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** Labels of the element a touch at (x, y) would activate, from the topmost window there. */
    private fun nodeTarget(packageName: String?, x: Int, y: Int, screen: ScreenCapture): ActionTarget {
        val root = service.windows
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .firstOrNull { window -> Rect().also(window::getBoundsInScreen).contains(x, y) }
            ?.root
            ?: service.rootInActiveWindow
            ?: return ActionTarget(packageName)

        fun area(node: AccessibilityNodeInfo): Long {
            val bounds = Rect().also(node::getBoundsInScreen)
            return bounds.width().toLong() * bounds.height()
        }

        var leaf: AccessibilityNodeInfo? = null
        var leafArea = Long.MAX_VALUE
        var visited = 0
        fun find(node: AccessibilityNodeInfo, depth: Int) {
            if (++visited > 3_000 || depth > 40 || !node.isVisibleToUser) return
            if (!Rect().also(node::getBoundsInScreen).contains(x, y)) return
            // Later siblings and children are drawn on top, so they win ties.
            val size = area(node)
            if (size <= leafArea) {
                leaf = node
                leafArea = size
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it, depth + 1) }
        }
        find(root, 0)
        val found = leaf ?: return ActionTarget(packageName)

        // A row or button's text describes what a tap on any part of it does.
        var clickable: AccessibilityNodeInfo? = found
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        val screenArea = screen.width.toLong() * screen.height
        val element = clickable?.takeIf { area(it) <= screenArea / 4 } ?: found

        val labels = mutableListOf<String>()
        var password = false
        var collected = 0
        fun collect(node: AccessibilityNodeInfo, depth: Int) {
            if (++collected > 200 || depth > 10 || !node.isVisibleToUser) return
            if (node.isPassword) {
                password = true
            } else {
                val text = if (node.isEditable) node.hintText else node.text
                listOfNotNull(text, node.contentDescription)
                    .map { it.toString().trim() }
                    .filter { it.isNotEmpty() && labels.size < 20 }
                    .forEach { labels += it.take(160) }
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let { collect(it, depth + 1) }
        }
        collect(element, 0)
        return ActionTarget(packageName, labels, password)
    }

    private suspend fun screenshot(): ScreenshotResult = suspendCancellableCoroutine { continuation ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    if (continuation.isActive) {
                        continuation.resume(screenshot)
                    } else {
                        screenshot.hardwareBuffer.close()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    val reason = if (Build.VERSION.SDK_INT >= 34 &&
                        errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                    ) {
                        "This screen blocks screenshots"
                    } else {
                        "Android screen capture failed (code $errorCode)"
                    }
                    if (continuation.isActive) {
                        continuation.resumeWithException(IllegalStateException(reason))
                    }
                }
            },
        )
    }

    private fun encode(screenshot: ScreenshotResult, packageName: String?): ScreenCapture {
        val buffer = screenshot.hardwareBuffer
        try {
            val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                ?: throw IllegalStateException("Could not read the screen capture")
            val width = hardware.width
            val height = hardware.height
            val software = hardware.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Could not prepare the screen capture")
            hardware.recycle()
            val (targetWidth, targetHeight) = screenshotSize(width, height)
            val scaled = Bitmap.createScaledBitmap(software, targetWidth, targetHeight, true)
            val jpeg = ByteArrayOutputStream().use { output ->
                check(scaled.compress(Bitmap.CompressFormat.JPEG, 85, output)) {
                    "Could not encode the screen capture"
                }
                output.toByteArray()
            }
            if (scaled !== software) scaled.recycle()
            val fingerprint = fingerprint(software)
            software.recycle()
            return ScreenCapture(jpeg, width, height, packageName, fingerprint)
        } finally {
            buffer.close()
        }
    }

    private fun fingerprint(bitmap: Bitmap): ByteArray {
        val width = 108
        val height = (bitmap.height * width / bitmap.width).coerceAtLeast(20)
        val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        // Skip the status bar, whose clock changes on its own.
        val skipped = width * (height / 20)
        return ByteArray(pixels.size - skipped) { index ->
            val color = pixels[index + skipped]
            ((Color.red(color) * 77 + Color.green(color) * 150 + Color.blue(color) * 29) shr 8).toByte()
        }
    }
}
