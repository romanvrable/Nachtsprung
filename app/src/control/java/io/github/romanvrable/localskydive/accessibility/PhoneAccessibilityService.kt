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
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.provider.AlarmClock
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
import io.github.romanvrable.localskydive.agent.AgentAction
import io.github.romanvrable.localskydive.agent.AgentOutcome
import io.github.romanvrable.localskydive.agent.AgentRunStore
import io.github.romanvrable.localskydive.agent.AgentRunner
import io.github.romanvrable.localskydive.agent.AgentSafetyPolicy
import io.github.romanvrable.localskydive.agent.InstantCommand
import io.github.romanvrable.localskydive.agent.OpenAppRequest
import io.github.romanvrable.localskydive.agent.SafetyDecision
import io.github.romanvrable.localskydive.agent.ScreenElement
import io.github.romanvrable.localskydive.agent.ScreenObservation
import io.github.romanvrable.localskydive.agent.ScreenObservationRepository
import io.github.romanvrable.localskydive.agent.ScrollDirection
import io.github.romanvrable.localskydive.agent.SicoProtocol
import io.github.romanvrable.localskydive.agent.StepPlan
import io.github.romanvrable.localskydive.agent.StepRunner
import io.github.romanvrable.localskydive.agent.screenshotSize
import io.github.romanvrable.localskydive.diagnostics.CrashReports
import io.github.romanvrable.localskydive.ui.RunHistory
import io.github.romanvrable.localskydive.ui.plainMessage
import io.github.romanvrable.localskydive.vision.SicoProgress
import io.github.romanvrable.localskydive.vision.SicoRequest
import io.github.romanvrable.localskydive.vision.SicoVisionEngine
import io.github.romanvrable.localskydive.vision.SicoVisionModel
import io.github.romanvrable.localskydive.vision.SicoVisionModelStore
import io.github.romanvrable.localskydive.vision.engineOptions
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
    /** Installed apps by name, read ahead because reading every name can take seconds. */
    private var installedApps: Deferred<Map<String, ActivityInfo>>? = null
    private var requestId = 0L
    /** The run whose result has not been shown yet, or 0. */
    private var activeRun = 0L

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
    private val appsChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            loadApps()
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
        val packageChanges = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, appsChanged, packageChanges, ContextCompat.RECEIVER_NOT_EXPORTED)
        loadApps()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != packageName) {
            lastScreenEvent = SystemClock.uptimeMillis()
        } else if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.className == MainActivity::class.java.name && activeRun == 0L
        ) {
            // The app shows the result itself.
            overlay?.dismissResult()
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (overlay != null) {
            unregisterReceiver(screenOff)
            unregisterReceiver(appsChanged)
        }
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
        activeRun = id
        removeCapturePill()
        currentTask = task
        val preparing = getString(R.string.ask_preparing)
        AgentRunStore.start(preparing)
        overlay.startRun(task)
        run = scope.launch {
            var outcome: AgentOutcome = AgentOutcome.Stopped("You stopped the task")
            val apps = suspend { (installedApps ?: loadApps()).await() }
            try {
                // The cursor appears at once, except for commands done before anyone could see it.
                if (InstantCommand.parse(task) == null) overlay.showRunning(preparing)
                val done = runInstantly(task, apps)
                outcome = if (done != null) AgentOutcome.Done(done) else runAgent(id, task, overlay, apps())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isActive) outcome = AgentOutcome.Stopped(error.message ?: error.javaClass.simpleName)
            } catch (error: LinkageError) {
                outcome = AgentOutcome.Stopped(getString(R.string.runtime_unavailable))
            } finally {
                report(id, outcome)
            }
        }
        return true
    }

    private suspend fun runAgent(
        id: Long,
        task: String,
        overlay: AgentOverlay,
        apps: Map<String, ActivityInfo>,
    ): AgentOutcome {
        val device = AccessibilityAgentDevice(this, overlay)
        val plan = StepPlan.parse(task, apps.keys)
        // Opening a named app directly saves several slow model steps, and shows at once that the
        // task is under way.
        val name = OpenAppRequest.match(task, apps.keys)?.label ?: plan?.app
        // Otherwise the app behind Nachtsprung, or behind its task box, takes a moment to return.
        if (name == null) awaitFront { it != packageName }
        val before = if (name != null && plan == null) device.capture() else null
        val app = name?.let(apps::getValue)?.takeIf { !isSensitive(it) }
        val onStatus: suspend (String) -> Unit = { status ->
            withContext(Dispatchers.Main) {
                overlay.showRunning(status)
                AgentRunStore.status(status)
            }
        }
        // A cold app can take seconds to appear.
        if (app != null) onStatus(getString(R.string.app_opening, name))
        val opened = name?.takeIf { app != null && openApp(app) }
        // Named things are tapped by their labels on screen, without the slow model.
        val named = plan?.takeIf { it.app == null || it.app == opened }
        // The bubble keeps saying it is opening the app until the app is there.
        if (named != null && app != null && opened != null) awaitFront { it == app.packageName }
        val done = mutableListOf<String>()
        if (opened != null) {
            AgentRunStore.step("Opened $opened")
            overlay.noteStep("Opened $opened")
            done += "Opened $opened."
        }
        val onStep: suspend (String) -> Unit = { line ->
            AgentRunStore.step(line)
            withContext(Dispatchers.Main) { overlay.noteStep(line) }
        }
        if (named != null) {
            CrashReports.doing(this, "tapping a named item")
            val outcome = StepRunner(device, device)
                .run(named.targets, done, onStatus, onStep, appOpened = opened != null)
            if (outcome is AgentOutcome.Done && opened != null) {
                return AgentOutcome.Done(getString(R.string.opened_then, opened, outcome.message))
            }
            if (outcome != null) return outcome
        }
        val models = SicoVisionModelStore(applicationContext)
        check(models.isInstalled()) { "Open Nachtsprung and finish the download first" }
        val systemPrompt = assets.open(SicoProtocol.SYSTEM_PROMPT_ASSET).bufferedReader().use {
            it.readText()
        }
        val loading = getString(R.string.run_loading)
        onStatus(loading)
        val options = engineOptions(this)
        CrashReports.doing(this, if (options.useGpu) "loading the model on the GPU" else "loading the model")
        val loadStarted = SystemClock.elapsedRealtime()
        return SicoVisionEngine.withModel(
            id,
            models.modelPath(SicoVisionModel.modelFileName),
            models.modelPath(SicoVisionModel.projectorFileName),
            applicationInfo.nativeLibraryDir,
            options,
        ) { session ->
            val features = Regex("""(\w+) = 1""").findAll(SicoVisionEngine.systemInfo())
                .map { it.groupValues[1] }.distinct().joinToString(" ")
            AgentRunStore.step(
                "    Model ready in ${seconds(SystemClock.elapsedRealtime() - loadStarted)} on " +
                    "${session.device}, ${options.threads} threads ($features)",
            )
            if (before != null) device.settle(before, 6_000)
            AgentRunner(
                device = device,
                model = { prompt, screenshot ->
                    val request = SicoRequest(
                        systemPrompt,
                        textBeforeImage = prompt,
                        thinking = true,
                        maxTokens = MAX_REPLY_TOKENS,
                    )
                    val progress = StepProgress(id, overlay)
                    val reply = session.generate(screenshot, request, progress)
                    AgentRunStore.step(progress.timings)
                    reply
                },
            ).run(
                task,
                onStatus = { status ->
                    // "Step 2: reading the screen…" is noted as "reading the screen, step 2".
                    CrashReports.doing(this@PhoneAccessibilityService, status.removeSuffix("…").replace(stepStatus, "$2, step $1"))
                    onStatus(status)
                },
                onStep = onStep,
                earlierSteps = done,
            )
        }
    }

    /** Shows what a model step is doing now and keeps how long each part took. */
    private inner class StepProgress(private val id: Long, private val overlay: AgentOverlay) : SicoProgress {
        private var image = ""
        var timings = ""
            private set

        override fun onImageRead(millis: Long, tokens: Int) {
            image = "screen ${seconds(millis)} ($tokens tokens)"
            show(getString(R.string.run_thinking))
        }

        override fun onReply(text: String) = show(SicoProtocol.preview(text))

        override fun onFinished(promptMillis: Long, replyMillis: Long, tokens: Int) {
            timings = "    $image, reading ${seconds(promptMillis)}, reply ${seconds(replyMillis)} ($tokens tokens)"
        }

        private fun show(activity: String) {
            scope.launch { if (activeRun == id) overlay.showActivity(activity) }
        }
    }

    private fun seconds(millis: Long) = "%.1f s".format(millis / 1000f)

    /** Carries out a request that needs no model. Returns what was done, or null to use the model. */
    private suspend fun runInstantly(task: String, apps: suspend () -> Map<String, ActivityInfo>): String? {
        val command = InstantCommand.parse(task)
        if (command == null) {
            val installed = apps()
            val match = OpenAppRequest.match(task, installed.keys)?.takeIf { it.onlyOpening } ?: return null
            val app = installed.getValue(match.label)
            return getString(R.string.app_opened, match.label).takeIf { !isSensitive(app) && openApp(app) }
        }
        return when (command) {
            is InstantCommand.Torch ->
                getString(if (command.on) R.string.torch_on else R.string.torch_off).takeIf { setTorch(command.on) }
            // The clock app shows itself: sending the request is not proof it was set.
            is InstantCommand.Timer -> getString(R.string.timer_set, durationText(command.seconds)).takeIf {
                open(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, command.seconds))
            }
            is InstantCommand.Alarm ->
                getString(R.string.alarm_set, "%02d:%02d".format(command.hour, command.minute)).takeIf {
                    open(
                        Intent(AlarmClock.ACTION_SET_ALARM)
                            .putExtra(AlarmClock.EXTRA_HOUR, command.hour)
                            .putExtra(AlarmClock.EXTRA_MINUTES, command.minute),
                    )
                }
            is InstantCommand.SettingsPage ->
                getString(R.string.settings_opened).takeIf { open(Intent(settingsAction(command.page))) }
            InstantCommand.Home -> global(GLOBAL_ACTION_HOME, R.string.went_home)
            InstantCommand.Notifications -> global(GLOBAL_ACTION_NOTIFICATIONS, R.string.opened_notifications)
            InstantCommand.Screenshot -> {
                delay(800) // Let Nachtsprung's own screen leave first.
                // The picture lands in the gallery, so the apps the agent may not see stay off limits.
                check(visiblePackages().none(AgentSafetyPolicy::isSensitiveApp)) {
                    getString(R.string.screenshot_sensitive)
                }
                global(GLOBAL_ACTION_TAKE_SCREENSHOT, R.string.took_screenshot)
            }
            InstantCommand.Back -> {
                delay(800)
                global(GLOBAL_ACTION_BACK, R.string.went_back)
            }
            is InstantCommand.Scroll -> {
                delay(800)
                scroll(command.down)
            }
        }
    }

    /** One swipe on the screen in front, under the same checks as the agent's. */
    private suspend fun scroll(down: Boolean): String? {
        val device = AccessibilityAgentDevice(this, overlay ?: return null)
        val screen = device.capture()
        val action = AgentAction.Scroll(if (down) ScrollDirection.DOWN else ScrollDirection.UP)
        val decision = AgentSafetyPolicy.evaluate(action, device.target(action, screen))
        check(decision == SafetyDecision.Allow) { (decision as? SafetyDecision.Block)?.reason.orEmpty() }
        val done = getString(if (down) R.string.scrolled_down else R.string.scrolled_up)
        return done.takeIf { device.perform(action, screen) == null }
    }

    private fun setTorch(on: Boolean): Boolean {
        val cameras = getSystemService(CameraManager::class.java)
        return try {
            val camera = cameras.cameraIdList.firstOrNull {
                val camera = cameras.getCameraCharacteristics(it)
                camera.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    camera.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: return false
            cameras.setTorchMode(camera, on)
            true
        } catch (error: CameraAccessException) {
            false
        } catch (error: IllegalArgumentException) {
            false
        }
    }

    private fun open(intent: Intent): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (error: ActivityNotFoundException) {
        false
    } catch (error: SecurityException) {
        false
    }

    private fun global(action: Int, done: Int): String? =
        getString(done).takeIf { performGlobalAction(action) }

    private fun settingsAction(page: InstantCommand.Page) = when (page) {
        InstantCommand.Page.ALL -> Settings.ACTION_SETTINGS
        InstantCommand.Page.WIFI -> Settings.ACTION_WIFI_SETTINGS
        InstantCommand.Page.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
        InstantCommand.Page.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
        InstantCommand.Page.SOUND -> Settings.ACTION_SOUND_SETTINGS
        InstantCommand.Page.BATTERY -> Intent.ACTION_POWER_USAGE_SUMMARY
        InstantCommand.Page.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
        InstantCommand.Page.AIRPLANE -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
        InstantCommand.Page.HOTSPOT -> Settings.ACTION_WIRELESS_SETTINGS
        InstantCommand.Page.NFC -> Settings.ACTION_NFC_SETTINGS
    }

    private fun durationText(seconds: Int) = listOfNotNull(
        (seconds / 3600).takeIf { it > 0 }?.let { "$it h" },
        (seconds % 3600 / 60).takeIf { it > 0 }?.let { "$it min" },
        (seconds % 60).takeIf { it > 0 }?.let { "$it s" },
    ).joinToString(" ")

    /** Reads the installed apps with a launcher icon, by name. */
    private fun loadApps(): Deferred<Map<String, ActivityInfo>> = scope.async(Dispatchers.Default) {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        packageManager.queryIntentActivities(launcher, 0).associate {
            it.loadLabel(packageManager).toString() to it.activityInfo
        }
    }.also { installedApps = it }

    private fun isSensitive(app: ActivityInfo) = AgentSafetyPolicy.isSensitiveApp(app.packageName)

    /** Waits a few seconds at most for the app in front to be one that [wanted] accepts. */
    private suspend fun awaitFront(wanted: (String?) -> Boolean) {
        repeat(60) {
            if (wanted(rootInActiveWindow?.packageName?.toString())) return
            delay(100)
        }
    }

    private fun openApp(activity: ActivityInfo): Boolean = open(
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(activity.packageName, activity.name)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
    )

    /** Shows a run's result once, unless it was already stopped. */
    private fun report(id: Long, outcome: AgentOutcome) {
        if (activeRun != id) return
        activeRun = 0
        finishRun(outcome)
    }

    private fun finishRun(outcome: AgentOutcome) {
        val result = when (outcome) {
            is AgentOutcome.Answer -> outcome.message
            is AgentOutcome.Done -> outcome.message
            // The model's word is not proof, so say who reported it.
            is AgentOutcome.Completed -> "Reported done, please check. ${outcome.message}"
            is AgentOutcome.Infeasible -> "Could not do it. ${outcome.message}"
            is AgentOutcome.Stopped -> "Stopped: ${plainMessage(outcome.message)}"
        }
        AgentRunStore.finish(result)
        RunHistory.add(currentTask, result, AgentRunStore.state.value.steps)
        CrashReports.doing(this, null)
        overlay?.showResult(
            // The bubble's own header already says it stopped.
            if (outcome is AgentOutcome.Stopped) plainMessage(outcome.message) else result,
            succeeded = outcome !is AgentOutcome.Stopped && outcome !is AgentOutcome.Infeasible,
            closeAfterMillis = 4_000L.takeIf { outcome is AgentOutcome.Done },
        )
    }

    private fun stopRun() {
        val job = run?.takeIf { it.isActive } ?: return
        val id = activeRun
        SicoVisionEngine.cancel(requestId)
        // This can run the job's own cleanup, and its report, right here.
        job.cancel()
        // The native code may need a moment to stop; the user does not wait for it.
        report(id, AgentOutcome.Stopped("You stopped the task"))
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
        private val stepStatus = Regex("""^Step (\d+): (.*)""")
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
