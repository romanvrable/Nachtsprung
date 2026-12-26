package io.github.romanvrable.localskydive.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import io.github.romanvrable.localskydive.vision.Acceleration
import java.io.File
import java.time.Instant

internal data class CrashReport(
    val time: Long,
    /** Why the process ended, in words. */
    val cause: String,
    /** What it was doing, or empty if nothing was running. */
    val doing: String,
    /** The whole report to copy. It holds no task text or screen content. */
    val details: String,
)

/**
 * Why the app last stopped unexpectedly, from Android's own record. Phones give no other way to
 * learn this without a computer.
 */
internal object CrashReports {
    private const val IDLE = "idle"
    private var taskStage: String? = null
    private var backgroundStage: String? = null

    /** Notes what a task is doing, so a later report can say when it stopped. Never content. */
    @Synchronized
    fun doing(context: Context, stage: String?) {
        taskStage = stage
        note(context)
    }

    /** Like [doing], for work beside a task, which the task's own stage outranks. */
    @Synchronized
    fun doingInBackground(context: Context, stage: String?) {
        backgroundStage = stage
        note(context)
    }

    private fun note(context: Context) {
        context.getSystemService(ActivityManager::class.java)
            .setProcessStateSummary((taskStage ?: backgroundStage ?: IDLE).take(120).encodeToByteArray())
    }

    /** Keeps the stack of a Java crash, without messages, which could quote a task or screen. */
    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { crashFile(context).writeText(stackOf(error)) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun latest(context: Context): CrashReport? {
        val seen = preferences(context).getLong(SEEN, 0)
        val exit = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(null, 0, 16)
            .firstOrNull { it.timestamp > seen && isUnexpected(it.reason, stageOf(it)) }
            ?: return null
        val doing = stageOf(exit).takeIf { it != IDLE }.orEmpty()
        return CrashReport(exit.timestamp, causeOf(exit.reason), doing, describe(context, exit))
    }

    fun dismiss(context: Context, report: CrashReport) {
        preferences(context).edit().putLong(SEEN, report.time).apply()
    }

    fun isUnexpected(reason: Int, stage: String): Boolean = when (reason) {
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_ANR,
        -> true
        // Android reclaiming an idle app is normal; during a task it is not.
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        ApplicationExitInfo.REASON_OTHER,
        -> stage.isNotEmpty() && stage != IDLE
        else -> false
    }

    private fun causeOf(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "Android closed it to free memory"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "its native code crashed"
        ApplicationExitInfo.REASON_CRASH -> "it crashed"
        ApplicationExitInfo.REASON_ANR -> "it stopped responding"
        else -> "Android closed it"
    }

    private fun stageOf(exit: ApplicationExitInfo) = exit.processStateSummary?.decodeToString().orEmpty()

    private fun describe(context: Context, exit: ApplicationExitInfo): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return listOfNotNull(
            "Nachtsprung ${info.versionName} (${info.longVersionCode})",
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "stopped ${Instant.ofEpochMilli(exit.timestamp)}: ${causeOf(exit.reason)}",
            "reason ${exit.reason}, status ${exit.status}, importance ${exit.importance}",
            "memory: ${exit.pss / 1024} MB PSS, ${exit.rss / 1024} MB RSS",
            exit.description?.let { "description: ${it.take(200)}" },
            "doing: ${stageOf(exit).ifEmpty { "unknown" }}",
            "GPU: ${if (Acceleration.useGpu(context)) "on" else "off"}",
            traceOf(context, exit).takeIf(String::isNotEmpty),
        ).joinToString("\n")
    }

    private fun traceOf(context: Context, exit: ApplicationExitInfo): String = runCatching {
        when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE ->
                exit.traceInputStream?.use { tombstoneSummary(it.readBytes()) }.orEmpty()
            // The main thread is the one that stopped responding.
            ApplicationExitInfo.REASON_ANR -> exit.traceInputStream?.bufferedReader()?.useLines { lines ->
                lines.dropWhile { !it.startsWith("\"main\"") }
                    .takeWhile(String::isNotBlank).take(40).joinToString("\n")
            }.orEmpty()
            ApplicationExitInfo.REASON_CRASH -> crashFile(context)
                .takeIf { it.isFile && it.lastModified() in exit.timestamp - 60_000..exit.timestamp + 10_000 }
                ?.readText().orEmpty()
            else -> ""
        }
    }.getOrDefault("")

    private fun stackOf(error: Throwable) = generateSequence(error) { it.cause }.take(4).joinToString("\n") { cause ->
        cause.javaClass.name + cause.stackTrace.take(30).joinToString("") { "\n  at $it" }
    }

    private fun crashFile(context: Context) = File(context.filesDir, "last-crash.txt")

    private fun preferences(context: Context) = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)

    private const val SEEN = "seen_exit"
}
