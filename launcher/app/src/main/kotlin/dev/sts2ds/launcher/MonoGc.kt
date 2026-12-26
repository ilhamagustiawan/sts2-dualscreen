// MonoGc — the garbage collector Mono starts with.
//
// Sts2MobileLauncher's default (AndroidRuntimeEnvironment, MIT): with four
// cores or more, both collections are shared out over worker threads. The
// old generation is marked beside the game either way; that is Mono's own
// default.

package dev.sts2ds.launcher

object MonoGc {
    /** Mono reads it once, as it starts. */
    const val ENV = "MONO_GC_PARAMS"

    private const val PARALLEL = "major=marksweep-conc-par,minor=simple-par"
    private const val MIN_CORES = 4

    /**
     * What [ENV] should hold, null for unset. A [current] value from
     * elsewhere is kept; ours goes when no longer [enabled].
     */
    fun params(cores: Int, enabled: Boolean, current: String?): String? {
        if (!current.isNullOrEmpty() && current != PARALLEL) {
            return current
        }
        return if (enabled && cores >= MIN_CORES) PARALLEL else null
    }
}
