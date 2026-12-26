package io.github.romanvrable.localskydive.vision

import android.content.Context
import java.io.File

/**
 * How the model runs. [imageTokens] caps the screenshot's size in the model's 32 px tokens; the
 * image encoder's time grows roughly with the square of it.
 */
internal data class EngineOptions(
    val threads: Int = defaultThreads(),
    val imageTokens: Int = IMAGE_TOKENS,
    val useGpu: Boolean = false,
    /** Path prefix where the model's state after its instructions is kept; empty keeps none. */
    val stateCache: String = "",
    /** Told true while native code uses the GPU, false after, so a crash there gets noticed. */
    val onGpuUse: (Boolean) -> Unit = {},
    /** How long the model stays loaded after the request, so a following one starts at once. */
    val keepLoadedMillis: Long = 0,
) {
    companion object {
        /** Measured with the 4B model: as accurate on small targets as 1024, and about 30% faster. */
        const val IMAGE_TOKENS = 768

        const val KEEP_LOADED_MILLIS = 3 * 60_000L
    }
}

/**
 * Where the instructions' state is kept, so later tasks skip reading them. Named after the app
 * version and model, and older ones are deleted.
 */
internal fun stateCache(context: Context): String {
    val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
    val prefix = "sico-$version-${SicoVisionModel.revision.take(8)}-"
    context.cacheDir.listFiles { file -> file.name.startsWith("sico-") && !file.name.startsWith(prefix) }
        ?.forEach(File::delete)
    return File(context.cacheDir, prefix).absolutePath
}

private fun defaultThreads(): Int = inferenceThreads(
    File("/sys/devices/system/cpu").listFiles { file -> file.name.matches(Regex("cpu\\d+")) }.orEmpty()
        .mapNotNull {
            File(it, "cpufreq/cpuinfo_max_freq").runCatching { readText().trim().toLong() }.getOrNull()
        },
)

/** One thread per fast core: little cores would hold every step back to their pace. */
internal fun inferenceThreads(maxFrequencies: List<Long>): Int {
    val fastest = maxFrequencies.maxOrNull() ?: return 4
    return maxFrequencies.count { it * 10 >= fastest * 7 }.coerceIn(2, 6)
}
