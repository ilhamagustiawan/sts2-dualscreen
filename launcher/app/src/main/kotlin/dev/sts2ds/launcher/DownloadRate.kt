// DownloadRate — speed and time left for the download, from its progress.
//
// Chunks arrive in bursts, so one sample to the next says little. The rate
// is taken across the last WINDOW_MS instead:
//
//   samples   ·  ·    ·· ·   ·  ·  ·    ·
//             └──────── window ────────┘
//   rate = Δbytes / Δt over the window; time left = (1 - f) / (Δf / Δt)

package dev.sts2ds.launcher

import kotlin.math.roundToLong

class DownloadRate {

    private companion object {
        const val WINDOW_MS = 10_000L
        // Less than this and the rate is noise.
        const val MIN_SPAN_MS = 2_000L
        const val MS_PER_S = 1000.0
    }

    private class Sample(val ms: Long, val bytes: Long, val fraction: Float)

    private val samples = ArrayDeque<Sample>()

    /** Bytes per second; 0 until known. */
    var bytesPerSec = 0L
        private set

    /** Seconds to the end; -1 until known. */
    var secondsLeft = -1L
        private set

    fun add(nowMs: Long, bytes: Long, fraction: Float) {
        samples.addLast(Sample(nowMs, bytes, fraction))

        // Keep one sample at or past the window's start, so the span stays full.
        while (samples.size > 2 && samples[1].ms <= nowMs - WINDOW_MS) {
            samples.removeFirst()
        }

        val first = samples.first()
        val span = nowMs - first.ms
        if (span < MIN_SPAN_MS) {
            return
        }
        val seconds = span / MS_PER_S
        bytesPerSec = ((bytes - first.bytes).coerceAtLeast(0L) / seconds).toLong()

        // Stalled: speed 0, time left unknown.
        val perSec = (fraction - first.fraction) / seconds
        secondsLeft = if (perSec > 0.0) ((1f - fraction).coerceAtLeast(0f) / perSec).roundToLong() else -1L
    }
}

/** "1 h 5 min", "3 min", "45 s". */
fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val min = seconds % 3600 / 60
    return when {
        h > 0 && min > 0 -> "$h h $min min"
        h > 0 -> "$h h"
        min > 0 -> "$min min"
        else -> "$seconds s"
    }
}

/** "42.3% · 1.20 GB · 18 MB/s · 3 min left"; speed and time once known. */
fun downloadSummary(fraction: Float, bytes: Long, bytesPerSec: Long, secondsLeft: Long): String =
    "%.1f%% · %s".format(fraction * 100, downloadDetail(bytes, bytesPerSec, secondsLeft))

/** "1.20 GB · 18 MB/s · 3 min left"; speed and time once known. */
fun downloadDetail(bytes: Long, bytesPerSec: Long, secondsLeft: Long): String {
    val parts = mutableListOf(formatBytes(bytes))
    if (bytesPerSec > 0) {
        parts += "${formatBytes(bytesPerSec)}/s"
    }
    if (secondsLeft >= 0) {
        parts += "${formatDuration(secondsLeft)} left"
    }
    return parts.joinToString(" · ")
}
