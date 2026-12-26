package io.github.romanvrable.localskydive.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import io.github.romanvrable.localskydive.MainActivity
import io.github.romanvrable.localskydive.R
import io.github.romanvrable.localskydive.model.InsufficientStorageException
import io.github.romanvrable.localskydive.model.ModelDownloadProgress
import io.github.romanvrable.localskydive.speech.FluidSpeechModel
import io.github.romanvrable.localskydive.speech.FluidSpeechModelStore
import io.github.romanvrable.localskydive.ui.EtaEstimator
import io.github.romanvrable.localskydive.ui.formatBytes
import io.github.romanvrable.localskydive.ui.formatDuration
import io.github.romanvrable.localskydive.vision.SicoVisionModel
import io.github.romanvrable.localskydive.vision.SicoVisionModelStore
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class ModelKind(val title: Int, val totalBytes: Long) {
    SCREEN(R.string.model_screen, SicoVisionModel.totalBytes),
    VOICE(R.string.model_voice, FluidSpeechModel.totalBytes),
    ;

    fun isInstalled(context: Context): Boolean = when (this) {
        SCREEN -> SicoVisionModelStore(context).isInstalled()
        VOICE -> FluidSpeechModelStore(context).isInstalled()
    }
}

internal enum class DownloadPhase { IDLE, QUEUED, RUNNING, PAUSED, FAILED, DONE }

internal data class DownloadState(
    val phase: DownloadPhase = DownloadPhase.IDLE,
    val downloadedBytes: Long = 0,
    val etaSeconds: Long? = null,
    /** Why it failed or is waiting; blank otherwise. */
    val message: String = "",
) {
    val active get() = phase == DownloadPhase.QUEUED || phase == DownloadPhase.RUNNING
}

/** Download progress, shared by the screens and the service that does the work. */
internal object ModelDownloads {
    private val mutableState = MutableStateFlow(ModelKind.entries.associateWith { DownloadState() })
    val state: StateFlow<Map<ModelKind, DownloadState>> = mutableState

    fun update(kind: ModelKind, change: (DownloadState) -> DownloadState) =
        mutableState.update { it + (kind to change(it.getValue(kind))) }

    /** [allowMetered] is set once the user agreed to use mobile data for this download. */
    fun start(context: Context, kind: ModelKind, allowMetered: Boolean) {
        update(kind) { it.copy(phase = DownloadPhase.QUEUED, message = "") }
        context.startForegroundService(
            ModelDownloadService.intent(context, ModelDownloadService.START, kind)
                .putExtra(ModelDownloadService.ALLOW_METERED, allowMetered),
        )
    }

    fun pause(context: Context, kind: ModelKind) {
        context.startService(ModelDownloadService.intent(context, ModelDownloadService.PAUSE, kind))
    }
}

/** Keeps model downloads running while the phone is folded, locked or used for something else. */
class ModelDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<ModelKind, Job>()
    private val meteredAllowed = mutableSetOf<ModelKind>()
    private val oneAtATime = Mutex()
    private var wakeLock: PowerManager.WakeLock? = null
    private var latestStartId = 0
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.download_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nachtsprung:download")
            .apply { acquire(WAKE_LOCK_LIMIT_MILLIS) }
    }

    // Lint only reads the Control flavor's manifest; the type is declared in the main one.
    @SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val kind = ModelKind.entries.firstOrNull { it.name == intent?.getStringExtra(KIND) }
        if (intent?.action == START && kind != null) {
            val notification = notification(getString(R.string.download_starting), null)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(PROGRESS_ID, notification)
            }
            if (intent.getBooleanExtra(ALLOW_METERED, false)) meteredAllowed += kind else meteredAllowed -= kind
            if (jobs[kind]?.isActive != true) {
                // Lazy, so the job is registered before it can finish.
                val job = scope.launch(start = CoroutineStart.LAZY) { download(kind) }
                jobs[kind] = job
                job.invokeOnCompletion {
                    scope.launch {
                        if (jobs[kind] === job) jobs -= kind
                        stopWhenIdle()
                    }
                }
                job.start()
            }
        } else {
            if (intent?.action == PAUSE && kind != null) pause(kind)
            stopWhenIdle()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        ModelKind.entries.filter { jobs[it] != null }.forEach(::pause)
        stopSelf()
    }

    override fun onDestroy() {
        jobs.keys.toList().forEach(::pause)
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun pause(kind: ModelKind) {
        jobs.remove(kind)?.cancel()
        ModelDownloads.update(kind) {
            if (it.active) it.copy(phase = DownloadPhase.PAUSED, etaSeconds = null, message = "") else it
        }
    }

    private fun stopWhenIdle() {
        if (jobs.isNotEmpty()) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(latestStartId)
    }

    private suspend fun download(kind: ModelKind) = oneAtATime.withLock {
        var failures = 0
        var furthest = 0L
        while (true) {
            // Wi-Fi can drop mid-download; never continue on mobile data unasked.
            if (kind !in meteredAllowed && onMeteredNetwork()) {
                val message = getString(R.string.download_paused_metered)
                ModelDownloads.update(kind) {
                    it.copy(phase = DownloadPhase.PAUSED, etaSeconds = null, message = message)
                }
                announce(kind, message)
                return@withLock
            }
            val eta = EtaEstimator()
            var shownAt = 0L
            val report: suspend (ModelDownloadProgress) -> Unit = { progress ->
                withContext(Dispatchers.Main) {
                    val now = SystemClock.elapsedRealtime()
                    val seconds = eta.add(now, progress.downloadedBytes, progress.totalBytes)
                    if (progress.downloadedBytes > furthest) {
                        furthest = progress.downloadedBytes
                        failures = 0
                    }
                    ModelDownloads.update(kind) {
                        it.copy(
                            phase = DownloadPhase.RUNNING,
                            downloadedBytes = progress.downloadedBytes,
                            etaSeconds = seconds,
                            message = "",
                        )
                    }
                    if (now - shownAt >= 1_000) {
                        shownAt = now
                        showProgress(kind, progress, seconds)
                    }
                }
            }
            try {
                ModelDownloads.update(kind) {
                    it.copy(phase = DownloadPhase.RUNNING, message = getString(R.string.download_checking))
                }
                when (kind) {
                    ModelKind.SCREEN -> SicoVisionModelStore(applicationContext).download(report)
                    ModelKind.VOICE -> FluidSpeechModelStore(applicationContext).download(report)
                }
                ModelDownloads.update(kind) {
                    DownloadState(DownloadPhase.DONE, downloadedBytes = kind.totalBytes)
                }
                announce(kind, getString(R.string.download_ready, getString(kind.title)))
                return@withLock
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: InsufficientStorageException) {
                fail(kind, getString(R.string.download_no_space, formatBytes(error.shortfallBytes)))
                return@withLock
            } catch (error: IOException) {
                if (++failures > MAX_RETRIES) {
                    fail(kind, getString(R.string.download_failed, error.message.orEmpty()))
                    return@withLock
                }
                ModelDownloads.update(kind) {
                    it.copy(etaSeconds = null, message = getString(R.string.download_retrying))
                }
                delay(5_000L * failures)
            } catch (error: Exception) {
                fail(kind, getString(R.string.download_failed, error.message.orEmpty()))
                return@withLock
            }
        }
    }

    private fun onMeteredNetwork(): Boolean {
        val network = getSystemService(ConnectivityManager::class.java)
        // With no network at all, the attempt just fails and is retried.
        return network.activeNetwork != null && network.isActiveNetworkMetered
    }

    private fun fail(kind: ModelKind, message: String) {
        ModelDownloads.update(kind) {
            it.copy(phase = DownloadPhase.FAILED, etaSeconds = null, message = message)
        }
        announce(kind, message)
    }

    private fun showProgress(kind: ModelKind, progress: ModelDownloadProgress, eta: Long?) {
        if (!mayNotify()) return
        val text = buildString {
            append(formatBytes(progress.downloadedBytes)).append(" / ")
            append(formatBytes(progress.totalBytes))
            eta?.let { append(" · ").append(getString(R.string.download_eta, formatDuration(it))) }
        }
        val percent = (progress.downloadedBytes * 100 / progress.totalBytes).toInt()
        notifications.notify(PROGRESS_ID, notification(text, percent, getString(kind.title)))
    }

    private fun announce(kind: ModelKind, text: String) {
        if (!mayNotify()) return
        notifications.notify(RESULT_ID + kind.ordinal, builder(getString(kind.title), text).build())
    }

    private fun mayNotify() = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun notification(
        text: String,
        percent: Int?,
        title: String = getString(R.string.app_name),
    ): Notification = builder(title, text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setProgress(100, percent ?: 0, percent == null)
        .build()

    private fun builder(title: String, text: String) = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_assistant)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )

    internal companion object {
        const val START = "io.github.romanvrable.localskydive.DOWNLOAD"
        const val PAUSE = "io.github.romanvrable.localskydive.PAUSE_DOWNLOAD"
        const val ALLOW_METERED = "allow_metered"
        private const val KIND = "kind"
        private const val CHANNEL = "downloads"
        private const val PROGRESS_ID = 1
        private const val RESULT_ID = 2
        private const val MAX_RETRIES = 5
        private const val WAKE_LOCK_LIMIT_MILLIS = 6L * 60 * 60 * 1000

        fun intent(context: Context, action: String, kind: ModelKind): Intent =
            Intent(context, ModelDownloadService::class.java).setAction(action).putExtra(KIND, kind.name)
    }
}
