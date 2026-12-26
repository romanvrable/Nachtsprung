package io.github.romanvrable.localskydive.vision

import android.content.Context
import android.content.SharedPreferences

/**
 * The experimental GPU setting. A marker is kept on disk while the GPU is in use; if it is still
 * there at the next start, the app died while using the GPU and the setting is switched off.
 */
internal object Acceleration {
    private var recovered = false
    private var crashed = false

    fun useGpu(context: Context): Boolean = preferences(context).getBoolean(USE_GPU, false)

    fun setGpu(context: Context, on: Boolean) {
        crashed = false
        preferences(context).edit().putBoolean(USE_GPU, on).apply()
    }

    /** Whether the GPU was switched off because the app died while using it. */
    fun turnedOffAfterCrash(context: Context): Boolean {
        preferences(context)
        return crashed
    }

    /** Runs [block], noting on disk that it uses the GPU if [usingGpu], in case native code crashes. */
    inline fun <T> guard(context: Context, usingGpu: Boolean, block: () -> T): T {
        if (!usingGpu) return block()
        markUsing(context, true)
        return try {
            block()
        } finally {
            markUsing(context, false)
        }
    }

    // Written synchronously: it must be on disk before native code can take the process down.
    fun markUsing(context: Context, using: Boolean) {
        preferences(context).edit().putBoolean(USING_GPU, using).commit()
    }

    @Synchronized
    private fun preferences(context: Context): SharedPreferences {
        val preferences = context.getSharedPreferences("acceleration", Context.MODE_PRIVATE)
        if (!recovered) {
            recovered = true
            if (preferences.getBoolean(USING_GPU, false)) {
                crashed = true
                preferences.edit().putBoolean(USING_GPU, false).putBoolean(USE_GPU, false).commit()
            }
        }
        return preferences
    }

    private const val USE_GPU = "use_gpu"
    private const val USING_GPU = "using_gpu"
}
