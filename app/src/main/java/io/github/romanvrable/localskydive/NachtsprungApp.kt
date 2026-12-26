package io.github.romanvrable.localskydive

import android.app.Application
import io.github.romanvrable.localskydive.diagnostics.CrashReports
import io.github.romanvrable.localskydive.vision.SicoVisionEngine

class NachtsprungApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReports.install(this)
    }

    // A loaded model is several gigabytes: give it up when Android needs memory.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) SicoVisionEngine.releaseSoon()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        SicoVisionEngine.releaseSoon()
    }
}
