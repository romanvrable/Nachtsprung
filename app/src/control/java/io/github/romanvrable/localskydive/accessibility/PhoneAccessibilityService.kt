package io.github.romanvrable.localskydive.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.github.romanvrable.localskydive.MainActivity
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.agent.AgentOutcome
import io.github.romanvrable.localskydive.agent.AgentRunStore
import io.github.romanvrable.localskydive.agent.AgentRunner
import io.github.romanvrable.localskydive.agent.AgentSafetyPolicy
import io.github.romanvrable.localskydive.agent.OpenAppRequest
import io.github.romanvrable.localskydive.agent.ScreenElement
import io.github.romanvrable.localskydive.agent.ScreenObservation
import io.github.romanvrable.localskydive.agent.ScreenObservationRepository
import io.github.romanvrable.localskydive.agent.SicoProtocol
import io.github.romanvrable.localskydive.agent.screenshotSize
import io.github.romanvrable.localskydive.ui.RunHistory
import io.github.romanvrable.localskydive.ui.plainMessage
import io.github.romanvrable.localskydive.vision.SicoRequest
import io.github.romanvrable.localskydive.vision.SicoVisionEngine
import io.github.romanvrable.localskydive.vision.SicoVisionModel
import io.github.romanvrable.localskydive.vision.SicoVisionModelStore
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhoneAccessibilityService : AccessibilityService() {
    private var capturePill: TextView? = null
    private var currentTask = ""
    private var overlay: AgentOverlay? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var run: Job? = null
    private var requestId = 0L

    /** Uptime of the last screen change reported by another app. */
    @Volatile
    var lastScreenEvent = 0L
        private set
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            stopRun()
            overlay?.concealResult()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connectedService = WeakReference(this)
        overlay = AgentOverlay(this, ::stopRun)
        ContextCompat.registerReceiver(
            this,
            screenOff,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != packageName) {
            lastScreenEvent = SystemClock.uptimeMillis()
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (overlay != null) unregisterReceiver(screenOff)
        stopRun()
        overlay?.remove()
        overlay = null
        scope.cancel()
        removeCapturePill()
        if (connectedService?.get() === this) connectedService = null
        super.onDestroy()
    }

    private fun startRun(task: String): Boolean {
        val overlay = overlay ?: return false
        if (run?.isActive == true) return false
        val id = SicoVisionEngine.nextRequestId()
        requestId = id
        removeCapturePill()
        currentTask = task
        val preparing = getString(R.string.ask_preparing)
        AgentRunStore.start(preparing)
        overlay.startRun(task)
        overlay.showRunning(preparing)
        run = scope.launch {
            var outcome: AgentOutcome = AgentOutcome.Stopped("You stopped the task")
            try {
                delay(1_000) // Let the app behind Nachtsprung come back to the front.
                outcome = runAgent(id, task, overlay)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isActive) outcome = AgentOutcome.Stopped(error.message ?: error.javaClass.simpleName)
            } catch (error: LinkageError) {
                outcome = AgentOutcome.Stopped(getString(R.string.runtime_unavailable))
            } finally {
                finishRun(outcome)
            }
        }
        return true
    }

    private suspend fun runAgent(id: Long, task: String, overlay: AgentOverlay): AgentOutcome {
        val models = SicoVisionModelStore(applicationContext)
        check(models.isInstalled()) { "Open Nachtsprung and finish the download first" }
        val systemPrompt = assets.open(SicoProtocol.SYSTEM_PROMPT_ASSET).bufferedReader().use {
            it.readText()
        }
        return SicoVisionEngine.withModel(
            id,
            models.modelPath(SicoVisionModel.modelFileName),
            models.modelPath(SicoVisionModel.projectorFileName),
            applicationInfo.nativeLibraryDir,
        ) { session ->
            val device = AccessibilityAgentDevice(this, overlay)
            // Starting a named app directly saves several slow model steps.
            val before = device.capture()
            val opened = withContext(Dispatchers.Main) { openRequestedApp(task) }
            val recordStep: suspend (String) -> Unit = { line ->
                AgentRunStore.step(line)
                withContext(Dispatchers.Main) { overlay.noteStep(line) }
            }
            if (opened != null) {
                recordStep("Opened $opened")
                device.settle(before, 6_000)
            }
            AgentRunner(
                device = device,
                model = { prompt, screenshot ->
                    val request = SicoRequest(
                        systemPrompt,
                        textBeforeImage = prompt,
                        thinking = true,
                        maxTokens = MAX_REPLY_TOKENS,
                    )
                    session.generate(screenshot, request)
                },
            ).run(
                task,
                onStatus = { status ->
                    withContext(Dispatchers.Main) {
                        overlay.showRunning(status)
                        AgentRunStore.status(status)
                    }
                },
                onStep = recordStep,
                earlierSteps = listOfNotNull(opened?.let { "Opened $it." }),
            )
        }
    }

    private fun openRequestedApp(task: String): String? {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0).associateBy {
            it.loadLabel(packageManager).toString()
        }
        val name = OpenAppRequest.match(task, apps.keys) ?: return null
        val activity = apps.getValue(name).activityInfo
        if (AgentSafetyPolicy.isSensitiveApp(activity.packageName)) return null
        return try {
            startActivity(
                Intent(launcher)
                    .setClassName(activity.packageName, activity.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
            )
            name
        } catch (error: ActivityNotFoundException) {
            null
        } catch (error: SecurityException) {
            null
        }
    }

    private fun finishRun(outcome: AgentOutcome) {
        val result = when (outcome) {
            is AgentOutcome.Answer -> outcome.message
            // The model's word is not proof, so say who reported it.
            is AgentOutcome.Completed -> "Reported done, please check. ${outcome.message}"
            is AgentOutcome.Infeasible -> "Could not do it. ${outcome.message}"
            is AgentOutcome.Stopped -> "Stopped: ${plainMessage(outcome.message)}"
        }
        AgentRunStore.finish(result)
        RunHistory.add(currentTask, result, AgentRunStore.state.value.steps)
        overlay?.showResult(result)
    }

    private fun stopRun() {
        val job = run?.takeIf { it.isActive } ?: return
        overlay?.showRunning("Stopping…")
        SicoVisionEngine.cancel(requestId)
        job.cancel()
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
                        }
                        callback(result)
                    }

                    override fun onFailure(errorCode: Int) {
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
            callback(Result.failure(error))
        }
    }

    private fun copyScreenshot(hardwareBitmap: Bitmap): Bitmap {
        val (width, height) = screenshotSize(hardwareBitmap.width, hardwareBitmap.height)
        val sizedBitmap = Bitmap.createScaledBitmap(hardwareBitmap, width, height, true)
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

    private fun removeCapturePill() {
        capturePill?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        capturePill = null
    }

    /** Shown only after "Capture another screen"; one capture, then back to the app. */
    private fun showCapturePill() {
        if (capturePill != null) return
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
                    removeCapturePill()
                    scope.launch {
                        // Give the screen a few frames so the pill is not in the picture.
                        delay(150)
                        captureCurrentScreen {
                            ScreenObservationRepository.completeCapture(requestId, it)
                            startActivity(
                                Intent(this@PhoneAccessibilityService, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                            )
                        }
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
        capturePill = pill
    }

    companion object {
        private const val MAX_SCREEN_ELEMENTS = 300
        private const val MAX_VISITED_NODES = 2_000
        private const val MAX_TREE_DEPTH = 20
        private const val MAX_ELEMENT_TEXT = 160
        private const val MAX_TOTAL_TEXT = 8_000
        private const val MAX_REPLY_TOKENS = 1_536
        @Volatile
        private var connectedService: WeakReference<PhoneAccessibilityService>? = null

        /** Returns false when the service is not connected or a task is running. */
        fun offerCapture(): Boolean {
            val service = connectedService?.get() ?: return false
            if (service.run?.isActive == true) return false
            service.showCapturePill()
            return true
        }

        fun withdrawCapture() {
            connectedService?.get()?.removeCapturePill()
        }

        /** Returns false when the service is not connected or a task is already running. */
        fun startTask(task: String): Boolean = connectedService?.get()?.startRun(task) == true

        fun stopTask() {
            connectedService?.get()?.stopRun()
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
