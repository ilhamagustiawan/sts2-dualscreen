package dev.sts2ds.launcher

/** Only library jobs have a real count. LLVM exposes stage boundaries but no percentage. */
sealed interface AotProgress {
    data class Libraries(val done: Int, val total: Int) : AotProgress
    data object Fallback : AotProgress

    // Seconds from a cold Thor build, replaced by local measurements as stages finish.
    enum class Llvm(val initialSeconds: Long) : AotProgress {
        BITCODE(15), OPTIMIZE(550), ARM64(368), LINK(5);

        fun estimate(elapsed: Long, duration: (Llvm) -> Long): Estimate {
            val times = entries.map { duration(it).takeIf { seconds -> seconds > 0 } ?: it.initialSeconds }
            val before = times.take(ordinal).sum()
            val stage = times[ordinal]
            val total = times.sum()
            val spent = elapsed.coerceIn(0, stage)
            // A slow stage must never consume the next stage's share of the bar.
            val fraction = ((before + spent).toFloat() / total).coerceAtMost(0.99f)
            return Estimate(fraction, if (elapsed >= stage) null else total - before - spent)
        }
    }

    data class Estimate(val fraction: Float, val secondsLeft: Long?)
}
