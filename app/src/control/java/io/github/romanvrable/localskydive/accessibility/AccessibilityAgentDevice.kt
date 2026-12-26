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
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import io.github.romanvrable.localskydive.agent.ActionTarget
import io.github.romanvrable.localskydive.agent.AgentAction
import io.github.romanvrable.localskydive.agent.AgentDevice
import io.github.romanvrable.localskydive.agent.Approval
import io.github.romanvrable.localskydive.agent.ElementText
import io.github.romanvrable.localskydive.agent.LabelFinder
import io.github.romanvrable.localskydive.agent.ScreenArea
import io.github.romanvrable.localskydive.agent.ScreenCapture
import io.github.romanvrable.localskydive.agent.ScreenPoint
import io.github.romanvrable.localskydive.agent.ScrollDirection
import io.github.romanvrable.localskydive.agent.SubmitKind
import io.github.romanvrable.localskydive.agent.controlLabels
import io.github.romanvrable.localskydive.agent.elementNames
import io.github.romanvrable.localskydive.agent.labelScore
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
) : AgentDevice, LabelFinder {
    private var lastScreenshot = 0L

    private companion object {
        /** Percent of the screen height holding the status bar, whose clock and icons change. */
        const val STATUS_BAR = 8
        val searchName = Regex("""(?<!\p{L})(?:search|suchen?|durchsuchen)(?!\p{L})""", RegexOption.IGNORE_CASE)
        val upName = Regex("""navigate up|back|zurück|nach oben""", RegexOption.IGNORE_CASE)
    }

    override fun isLocked(): Boolean = service.isLockedOrOff()

    override suspend fun capture(): ScreenCapture {
        // Only the screenshot needs the overlay out of the way; it can return while encoding.
        val shot = withContext(Dispatchers.Main) { overlay.hidden { shoot() } }
        return withContext(Dispatchers.Default) { encode(shot, picture = true) }
    }

    /** For watching the screen settle: the overlay stays up and no picture is kept. */
    private suspend fun captureShown(): ScreenCapture {
        val shot = shoot()
        return withContext(Dispatchers.Default) { encode(shot, picture = false) }
    }

    private class Shot(
        val screenshot: ScreenshotResult,
        val packageName: String?,
        val visiblePackages: Set<String>,
        val covered: List<ScreenArea>,
    )

    /** A screenshot of the screen as it is, including the bubble and cursor if they are showing. */
    private suspend fun shoot(): Shot {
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
        // The bubble can resize while the picture is taken, so leave out both.
        return Shot(screenshot, packageName, visible, areasBefore + overlay.areas())
    }

    // Reading another app's elements takes a call per element, so it stays off the main thread.
    override suspend fun glance(): ScreenCapture = withContext(Dispatchers.Default) {
        val screen = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        ScreenCapture(
            ByteArray(0),
            screen.width(),
            screen.height(),
            activePackage(),
            service.visiblePackages(),
            ByteArray(0),
        )
    }

    override suspend fun calm() {
        val started = SystemClock.uptimeMillis()
        delay(150)
        while (SystemClock.uptimeMillis() - service.lastScreenEvent < 300 &&
            SystemClock.uptimeMillis() - started < 2_000
        ) {
            delay(50)
        }
    }

    override suspend fun target(action: AgentAction, screen: ScreenCapture): ActionTarget =
        withContext(Dispatchers.Default) {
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
                is AgentAction.Click -> pixel(action.point, screen).let { at ->
                    touchGesture(at) {
                        overlay.tapped()
                        tap(at)
                    }
                }
                is AgentAction.DoubleTap -> pixel(action.point, screen).let { at ->
                    touchGesture(at) {
                        overlay.tapped(2)
                        gesture(stroke(at, at, 0, 60), stroke(at, at, 150, 60))
                    }
                }
                is AgentAction.LongPress -> pixel(action.point, screen).let { at ->
                    touchGesture(at) {
                        overlay.tapped()
                        gesture(stroke(at, at, 0, 1_000))
                    }
                }
                is AgentAction.Drag -> {
                    val from = pixel(action.from, screen)
                    val to = pixel(action.to, screen)
                    touchGesture(from, to) { swipe(from, to, 400) }
                }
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

    /** Keeps the bubble where it is unless the gesture along [path] would touch it. */
    private suspend fun touchGesture(vararg path: Pair<Float, Float>, block: suspend () -> Boolean): String? =
        if (overlay.touching(path.toList(), block)) null else "Android did not perform the gesture"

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

    override suspend fun isOpen(label: String, screen: ScreenCapture): Boolean = withContext(Dispatchers.Default) {
        // A title in the top bar, such as that person's name above their chat. Entries, buttons
        // and boxes with the same words, such as a search just typed, do not count.
        var titled = false
        visitApp(screen) { node, box ->
            if (!titled && box.bottom < screen.height * 0.15 && !node.isClickable && !node.isEditable &&
                node.text?.let { labelScore(it.toString(), label) >= 2 } == true && !isListRow(node) &&
                !isInControl(node)
            ) {
                titled = true
            }
        }
        titled
    }

    /** Whether text is on a list row or button, which it then names rather than the page. */
    private fun isInControl(node: AccessibilityNodeInfo): Boolean {
        var parent = node.parent
        repeat(6) {
            val current = parent ?: return false
            if (current.isClickable && (isListRow(current) || current.className?.endsWith("Button") == true)) {
                return true
            }
            parent = current.parent
        }
        return false
    }

    override suspend fun find(label: String, screen: ScreenCapture): ScreenPoint? = withContext(Dispatchers.Default) {
        var best: Rect? = null
        var bestScore = 0
        var bestArea = Long.MAX_VALUE
        visitApp(screen) { node, box ->
            val size = box.width().toLong() * box.height()
            if (!node.isClickable || node.isEditable || size > screen.width.toLong() * screen.height / 4) return@visitApp
            for ((judged, at) in namesOf(node)) {
                val score = labelScore(judged, label)
                if (score > bestScore || score > 0 && score == bestScore && size < bestArea) {
                    best = at
                    bestScore = score
                    bestArea = size
                }
            }
        }
        best?.let { normalizedPoint(it, screen) }
    }

    override suspend fun findSearch(screen: ScreenCapture): ScreenPoint? = withContext(Dispatchers.Default) {
        var box: Rect? = null
        var rank = 0
        visitApp(screen) { node, at ->
            if (!(node.isClickable || node.isEditable)) return@visitApp
            val found = when {
                node.isEditable -> if (isSearchField(node)) 3 else 0
                // Short, so a message that mentions searching does not count.
                listOfNotNull(node.text, node.contentDescription).any(::namesSearch) -> 2
                // A search bar is often a button around its text, at the top of the screen.
                at.bottom < screen.height / 4 && namesOf(node).any { namesSearch(it.first) } -> 1
                else -> 0
            }
            if (found > rank) {
                box = at
                rank = found
            }
        }
        box?.let { normalizedPoint(it, screen) }
    }

    private fun namesSearch(text: CharSequence) = text.length <= 40 && searchName.containsMatchIn(text)

    /** Whether a field says it searches. What it holds was typed by someone and is not asked. */
    private fun isSearchField(field: AccessibilityNodeInfo) =
        listOfNotNull(field.hintText, field.contentDescription).any(searchName::containsMatchIn)

    override suspend fun findUp(screen: ScreenCapture): ScreenPoint? = withContext(Dispatchers.Default) {
        var arrow: Rect? = null
        visitApp(screen) { node, at ->
            val named = node.contentDescription?.let { upName.matches(it.trim()) } == true
            if (arrow == null && named && node.isClickable && at.bottom < screen.height / 5) arrow = at
        }
        arrow?.let { normalizedPoint(it, screen) }
    }

    override suspend fun readySearch(screen: ScreenCapture): Boolean = withContext(Dispatchers.Default) {
        val field = focusedField()?.takeIf { it.isEditable && !it.isPassword } ?: return@withContext false
        val empty = field.isShowingHintText || field.text.isNullOrEmpty()
        // Only a field that says it searches has its text replaced. Any other must be at the top
        // and empty, so typing into it overwrites nothing.
        if (!isSearchField(field)) return@withContext empty && bounds(field).centerY() <= screen.height / 3
        if (!empty) {
            val selection = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, field.text.length)
            }
            field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection)
        }
        true
    }

    /** Every visible element of the app in front, topmost window first. */
    private fun visitApp(screen: ScreenCapture, visit: (AccessibilityNodeInfo, Rect) -> Unit) {
        var visited = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (++visited > 3_000 || depth > 60 || !node.isVisibleToUser) return
            visit(node, bounds(node))
            for (index in 0 until node.childCount) node.getChild(index)?.let { walk(it, depth + 1) }
        }
        appRoots(screen).forEach { walk(it, 0) }
    }

    /** The windows of the app in front, topmost first. */
    private fun appRoots(screen: ScreenCapture): List<AccessibilityNodeInfo> = service.appWindows()
        .mapNotNull { it.root }
        .filter { it.packageName?.toString() == screen.packageName }

    /** The texts that name a tappable element, each with where it is. */
    private fun namesOf(node: AccessibilityNodeInfo): List<Pair<String, Rect>> {
        val texts = mutableListOf<Pair<ElementText, Rect>>()
        var visited = 0
        fun collect(child: AccessibilityNodeInfo, depth: Int) {
            if (++visited > 60 || depth > 8 || !child.isVisibleToUser || child.isPassword) return
            val box = bounds(child)
            listOf(child.text to false, child.contentDescription to true).forEach { (value, isDescription) ->
                val text = value?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    texts += ElementText(text.take(160), isDescription, box.left, box.top, box.bottom) to box
                }
            }
            for (index in 0 until child.childCount) child.getChild(index)?.let { collect(it, depth + 1) }
        }
        collect(node, 0)
        return elementNames(texts.map { it.first }, isListRow(node))
            .map { label -> label to texts.first { it.first.text == label }.second }
    }

    private fun normalizedPoint(box: Rect, screen: ScreenCapture) = ScreenPoint(
        (box.centerX() * 1000 / screen.width).coerceIn(0, 1000),
        (box.centerY() * 1000 / screen.height).coerceIn(0, 1000),
    )

    private fun windowAt(x: Int, y: Int): AccessibilityWindowInfo? =
        service.appWindows().firstOrNull { window -> Rect().also(window::getBoundsInScreen).contains(x, y) }

    /** Whether the element is an entry of a list, whose title names it. */
    private fun isListRow(node: AccessibilityNodeInfo): Boolean {
        if (node.className?.endsWith("Button") == true) return false
        if (node.collectionItemInfo != null) return true
        var parent = node.parent
        repeat(3) {
            val current = parent ?: return false
            if (current.collectionInfo != null) return true
            parent = current.parent
        }
        return false
    }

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
            val found = mutableListOf<ElementText>()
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
                    val box = bounds(node)
                    fun add(value: CharSequence?, isDescription: Boolean) {
                        val trimmed = value?.toString()?.trim().orEmpty()
                        if (trimmed.isEmpty()) return
                        found += ElementText(trimmed.take(160), isDescription, box.left, box.top, box.bottom)
                    }
                    add(if (node.isEditable) node.hintText else node.text, isDescription = false)
                    add(node.contentDescription, isDescription = true)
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
            labels += controlLabels(found, chosen === clickable && isListRow(chosen))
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

    private fun encode(shot: Shot, picture: Boolean): ScreenCapture {
        val buffer = shot.screenshot.hardwareBuffer
        try {
            val hardware = Bitmap.wrapHardwareBuffer(buffer, shot.screenshot.colorSpace)
                ?: throw IllegalStateException("Could not read the screen capture")
            val width = hardware.width
            val height = hardware.height
            val software = hardware.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Could not prepare the screen capture")
            hardware.recycle()
            val jpeg = if (picture) jpeg(software) else ByteArray(0)
            val thumbnail = thumbnail(software)
            software.recycle()
            return ScreenCapture(jpeg, width, height, shot.packageName, shot.visiblePackages, thumbnail, shot.covered)
        } finally {
            buffer.close()
        }
    }

    private fun jpeg(screen: Bitmap): ByteArray {
        val (width, height) = screenshotSize(screen.width, screen.height)
        val scaled = Bitmap.createScaledBitmap(screen, width, height, true)
        val bytes = ByteArrayOutputStream().use { output ->
            check(scaled.compress(Bitmap.CompressFormat.JPEG, 85, output)) {
                "Could not encode the screen capture"
            }
            output.toByteArray()
        }
        if (scaled !== screen) scaled.recycle()
        return bytes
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
