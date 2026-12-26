package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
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
import io.github.romanvrable.localskydive.agent.Approval
import io.github.romanvrable.localskydive.agent.ScreenArea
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

/** Whether the screen is off or locked, where nothing private should show. */
internal fun Context.isLockedOrOff(): Boolean =
    getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
        !getSystemService(PowerManager::class.java).isInteractive

/** Windows other than our own overlay, topmost first. */
private fun AccessibilityService.appWindows(): List<AccessibilityWindowInfo> =
    windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }

/** Apps with a window on screen. */
internal fun AccessibilityService.visiblePackages(): Set<String> =
    appWindows().mapNotNullTo(mutableSetOf()) { it.root?.packageName?.toString() }

/** Operates the phone for one task through the Accessibility service. */
internal class AccessibilityAgentDevice(
    private val service: PhoneAccessibilityService,
    private val overlay: AgentOverlay,
) : AgentDevice {
    private var lastScreenshot = 0L

    private companion object {
        /** Percent of the screen height holding the status bar, whose clock and icons change. */
        const val STATUS_BAR = 8
    }

    override fun isLocked(): Boolean = service.isLockedOrOff()

    override suspend fun capture(): ScreenCapture = withContext(Dispatchers.Main) {
        overlay.hidden { captureShown() }
    }

    /** A screenshot of the screen as it is, including the run panel if it is showing. */
    private suspend fun captureShown(): ScreenCapture {
        var packageName = activePackage()
        // The active window can be briefly unavailable during app transitions.
        repeat(4) {
            if (packageName != null) return@repeat
            delay(500)
            packageName = activePackage()
        }
        val visible = service.visiblePackages()
        // Accessibility screenshots must be at least 333 ms apart.
        delay(lastScreenshot + 400 - SystemClock.uptimeMillis())
        lastScreenshot = SystemClock.uptimeMillis()
        val areasBefore = overlay.areas()
        val screenshot = screenshot()
        // The panel can resize while the picture is taken, so leave out both.
        val covered = areasBefore + overlay.areas()
        return withContext(Dispatchers.Default) { encode(screenshot, packageName, visible, covered) }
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
                    val to = touch(action.to)
                    ActionTarget(
                        packageName,
                        touchedPackages = from.touchedPackages + to.touchedPackages,
                        readable = from.readable && to.readable,
                        labels = from.labels + to.labels,
                        isPassword = from.isPassword || to.isPassword,
                        isToggle = from.isToggle || to.isToggle,
                        element = "${from.element} ${to.element}",
                    )
                }
                is AgentAction.InputText, AgentAction.KeyboardEnter -> {
                    val field = focusedField()
                    ActionTarget(
                        packageName,
                        isPassword = field?.isPassword == true || editorIsPassword(),
                        submit = submitKind(),
                        element = field?.let { "${it.windowId}:${bounds(it).toShortString()}" }.orEmpty(),
                    )
                }
                is AgentAction.Scroll -> ActionTarget(
                    packageName,
                    touchedPackages = setOfNotNull(
                        packageName,
                        windowAt(screen.width / 2, screen.height / 2)?.root?.packageName?.toString(),
                    ),
                )
                else -> ActionTarget(packageName)
            }
        }

    override suspend fun show(action: AgentAction, screen: ScreenCapture) = withContext(Dispatchers.Main) {
        val point = touchPoints(action, screen).firstOrNull() ?: fieldPoint(action)
        point?.let { (x, y) -> overlay.pointAt(x, y) }
        Unit
    }

    override suspend fun perform(action: AgentAction, screen: ScreenCapture): String? =
        withContext(Dispatchers.Main) {
            val failed = "Android did not perform the gesture"
            when (action) {
                is AgentAction.Click -> touchGesture {
                    overlay.tapped()
                    tap(pixel(action.point, screen))
                }
                is AgentAction.DoubleTap -> touchGesture {
                    overlay.tapped(2)
                    val at = pixel(action.point, screen)
                    gesture(stroke(at, at, 0, 60), stroke(at, at, 150, 60))
                }
                is AgentAction.LongPress -> touchGesture {
                    overlay.tapped()
                    val at = pixel(action.point, screen)
                    gesture(stroke(at, at, 0, 1_000))
                }
                is AgentAction.Drag -> touchGesture { swipe(pixel(action.from, screen), pixel(action.to, screen), 400) }
                is AgentAction.Scroll -> touchGesture { scroll(action.direction, screen) }
                is AgentAction.InputText -> type(action.text).also { overlay.tapped() }
                AgentAction.KeyboardEnter -> pressEnter().also { overlay.tapped() }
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

    override suspend fun confirm(question: String, action: AgentAction, screen: ScreenCapture): Approval =
        withContext(Dispatchers.Main) {
            val marks = touchPoints(action, screen).ifEmpty { listOfNotNull(fieldPoint(action)) }
            val app = activePackage()?.let(::appName)
            overlay.confirm(if (app != null) "$app: $question" else question, marks)
        }

    /**
     * Compares pictures, because a slow app can take seconds to react without any event. The
     * run panel stays up so Stop stays usable; comparisons leave it and the status bar out.
     */
    override suspend fun settle(before: ScreenCapture, patienceMillis: Long) = withContext(Dispatchers.Main) {
        val started = SystemClock.uptimeMillis()
        fun elapsed() = SystemClock.uptimeMillis() - started
        delay(700)
        var last = captureShown()
        while (elapsed() < patienceMillis && last.looksLike(before, STATUS_BAR)) {
            delay(500)
            last = captureShown()
        }
        // Then until the transition has finished.
        while (elapsed() < patienceMillis + 6_000) {
            delay(500)
            val next = captureShown()
            val still = next.looksLike(last, STATUS_BAR) &&
                SystemClock.uptimeMillis() - service.lastScreenEvent > 500
            last = next
            if (still) break
        }
    }

    private suspend fun touchGesture(block: suspend () -> Boolean): String? =
        if (overlay.hidden(keepCursor = true, block = block)) null else "Android did not perform the gesture"

    private suspend fun swipe(from: Pair<Float, Float>, to: Pair<Float, Float>, millis: Long): Boolean {
        overlay.swiping(from, to, millis)
        return gesture(stroke(from, to, 0, millis))
    }

    /** Where typing goes, for the actions that type. */
    private fun fieldPoint(action: AgentAction): Pair<Float, Float>? = focusedField()
        ?.takeIf { action is AgentAction.InputText || action == AgentAction.KeyboardEnter }
        ?.let(::bounds)
        ?.let { it.exactCenterX() to it.exactCenterY() }

    private fun activePackage(): String? = service.rootInActiveWindow?.packageName?.toString()

    private fun appName(packageName: String): String? = try {
        val packages = service.packageManager
        packages.getApplicationInfo(packageName, 0).loadLabel(packages).toString()
    } catch (error: PackageManager.NameNotFoundException) {
        null
    }

    private fun windowAt(x: Int, y: Int): AccessibilityWindowInfo? =
        service.appWindows().firstOrNull { window -> Rect().also(window::getBoundsInScreen).contains(x, y) }

    private fun bounds(node: AccessibilityNodeInfo): Rect = Rect().also(node::getBoundsInScreen)

    private fun touchPoints(action: AgentAction, screen: ScreenCapture): List<Pair<Float, Float>> =
        when (action) {
            is AgentAction.Click -> listOf(pixel(action.point, screen))
            is AgentAction.DoubleTap -> listOf(pixel(action.point, screen))
            is AgentAction.LongPress -> listOf(pixel(action.point, screen))
            is AgentAction.Drag -> listOf(pixel(action.from, screen), pixel(action.to, screen))
            else -> emptyList()
        }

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
        // Sideways swipes are slow, so they scroll without flinging a row or notification away.
        val duration = if (dx == 0f) 400L else 800L
        return swipe(from, to, duration)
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
            // "Go" and "Done" often submit web forms, so only searching and moving on are harmless.
            EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_NEXT -> SubmitKind.HARMLESS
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
        // Never read a window underneath: if the one hit cannot be read, the user decides.
        val window = windowAt(x, y)
        val root = window?.root ?: return ActionTarget(packageName, readable = false)
        val touched = setOfNotNull(root.packageName?.toString())

        fun hits(node: AccessibilityNodeInfo) = node.isVisibleToUser && bounds(node).contains(x, y)
        fun area(node: AccessibilityNodeInfo): Long = bounds(node).let { it.width().toLong() * it.height() }

        var complete = true
        var smallest: AccessibilityNodeInfo? = null
        var smallestArea = Long.MAX_VALUE
        var visited = 0
        fun find(node: AccessibilityNodeInfo, depth: Int) {
            if (++visited > 5_000 || depth > 80) {
                complete = false
                return
            }
            if (!hits(node)) return
            val size = area(node)
            if (size <= smallestArea) {
                smallest = node
                smallestArea = size
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it, depth + 1) }
        }
        find(root, 0)

        // The deepest hit in the branch drawn last, which may cover a smaller element elsewhere.
        var topmost: AccessibilityNodeInfo = root
        for (depth in 0 until 80) {
            topmost = (0 until topmost.childCount).mapNotNull(topmost::getChild)
                .filter(::hits)
                .sortedBy { it.drawingOrder }
                .lastOrNull() ?: break
        }
        // Neither is reliable on its own, so judge both and let the stricter labels decide.
        val candidates = listOfNotNull(smallest, topmost.takeIf(::hits)).distinct()
        if (candidates.isEmpty()) return ActionTarget(packageName, touched, readable = false)

        val limit = screen.width.toLong() * screen.height / 4
        val labels = mutableListOf<String>()
        var password = false
        var toggle = false
        var element = ""
        var collected = 0
        for (candidate in candidates) {
            var clickable: AccessibilityNodeInfo? = candidate
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            // A row or button's text describes a tap on any part of it; a larger container's does not.
            val chosen = clickable?.takeIf { area(it) <= limit } ?: candidate
            val readChildren = area(chosen) <= limit
            val found = mutableListOf<String>()
            fun collect(node: AccessibilityNodeInfo, depth: Int) {
                if (++collected > 400 || depth > 10 || found.size >= 20) {
                    complete = false
                    return
                }
                if (!node.isVisibleToUser) return
                toggle = toggle || node.isCheckable
                if (node.isPassword) {
                    password = true
                } else {
                    val text = if (node.isEditable) node.hintText else node.text
                    listOfNotNull(text, node.contentDescription)
                        .map { it.toString().trim() }
                        .filter(String::isNotEmpty)
                        .forEach { found += it.take(160) }
                }
                if (!readChildren) return
                for (index in 0 until node.childCount) node.getChild(index)?.let { collect(it, depth + 1) }
            }
            collect(chosen, 0)
            toggle = toggle || clickable?.isCheckable == true
            // An empty, unclickable layer passes touches through and says nothing.
            if (found.isEmpty() && clickable == null && candidates.size > 1) continue
            // A large element's own text could be a page title, not what the tap hits.
            if (!readChildren) complete = false
            labels += found
            element += "${window.id}:${bounds(chosen).toShortString()} "
        }
        return ActionTarget(
            packageName,
            touchedPackages = touched,
            readable = complete,
            labels = labels.distinct(),
            isPassword = password,
            isToggle = toggle,
            element = element,
        )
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

    private fun encode(
        screenshot: ScreenshotResult,
        packageName: String?,
        visible: Set<String>,
        covered: List<ScreenArea>,
    ): ScreenCapture {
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
            val thumbnail = thumbnail(software)
            software.recycle()
            return ScreenCapture(jpeg, width, height, packageName, visible, thumbnail, covered)
        } finally {
            buffer.close()
        }
    }

    private fun thumbnail(bitmap: Bitmap): ByteArray {
        val width = ScreenCapture.THUMBNAIL_WIDTH
        val height = (bitmap.height * width / bitmap.width).coerceAtLeast(20)
        val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        return ByteArray(pixels.size) { index ->
            val color = pixels[index]
            ((Color.red(color) * 77 + Color.green(color) * 150 + Color.blue(color) * 29) shr 8).toByte()
        }
    }
}
