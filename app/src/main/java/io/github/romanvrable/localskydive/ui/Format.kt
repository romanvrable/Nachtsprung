package io.github.romanvrable.localskydive.ui

import java.util.Locale

/** Decimal units, as Android's own storage settings show them. Rounds up so a shortfall is never understated. */
internal fun formatBytes(bytes: Long): String {
    val megabytes = (bytes.coerceAtLeast(0) + 999_999) / 1_000_000
    return if (megabytes < 1000) {
        "$megabytes MB"
    } else {
        String.format(Locale.getDefault(), "%.1f GB", (megabytes + 99) / 100 / 10.0)
    }
}

internal fun formatDuration(seconds: Long): String = when {
    seconds < 60 -> "${seconds.coerceAtLeast(1)} s"
    seconds < 3600 -> "${(seconds + 59) / 60} min"
    else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
}

/** Time left, from the transfer rate over the last half minute. */
internal class EtaEstimator(private val windowMillis: Long = 30_000) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    fun add(timeMillis: Long, downloadedBytes: Long, totalBytes: Long): Long? {
        if (samples.isNotEmpty() && downloadedBytes < samples.last().second) samples.clear()
        samples.addLast(timeMillis to downloadedBytes)
        while (samples.size > 2 && timeMillis - samples.first().first > windowMillis) samples.removeFirst()
        val (startTime, startBytes) = samples.first()
        val elapsed = timeMillis - startTime
        val received = downloadedBytes - startBytes
        if (elapsed < 3_000 || received <= 0) return null
        return (totalBytes - downloadedBytes) * elapsed / received / 1000
    }
}
