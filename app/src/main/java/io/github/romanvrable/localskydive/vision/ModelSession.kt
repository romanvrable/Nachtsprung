package io.github.romanvrable.localskydive.vision

import android.content.Context
import io.github.romanvrable.localskydive.agent.AgentRunStore
import io.github.romanvrable.localskydive.diagnostics.CrashReports
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** How the app runs the model, for tasks and screen questions alike. */
internal fun engineOptions(context: Context): EngineOptions {
    // The loaded model outlives screens, so only the application is held.
    val app = context.applicationContext
    return EngineOptions(
        useGpu = Acceleration.useGpu(app),
        stateCache = stateCache(app),
        onGpuUse = { Acceleration.markUsing(app, it) },
        keepLoadedMillis = EngineOptions.KEEP_LOADED_MILLIS,
    )
}

private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private var preloading: Job? = null

/** Starts loading the model ahead of a likely request, so it is ready by the time it is needed. */
internal fun preloadModel(context: Context) {
    // A running task loads it itself.
    if (preloading?.isActive == true || AgentRunStore.state.value.running) return
    val app = context.applicationContext
    preloading = preloadScope.launch {
        val models = SicoVisionModelStore(app)
        if (!models.isInstalled()) return@launch
        try {
            CrashReports.doingInBackground(app, "loading the model ahead")
            SicoVisionEngine.preload(
                models.modelPath(SicoVisionModel.modelFileName),
                models.modelPath(SicoVisionModel.projectorFileName),
                app.applicationInfo.nativeLibraryDir,
                engineOptions(app),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The request that needs the model reports why it could not load.
        } catch (error: LinkageError) {
        } finally {
            CrashReports.doingInBackground(app, null)
        }
    }
}
