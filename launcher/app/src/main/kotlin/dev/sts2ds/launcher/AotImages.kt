// AotImages — the AOT images `make aot` pushes beside the staged assemblies
// (docs/NATIVE.md). libsts2ds (aot.c) tells Mono where to find them.
//
// Debuggable builds only: `make aot` needs run-as, so no other build can have
// images, and the release build starts Mono exactly as before.

package dev.sts2ds.launcher

import dev.sts2ds.BuildConfig
import java.io.File

object AotImages {
    /** In the game's process, after libsts2ds is loaded and before the engine starts. */
    @JvmStatic
    fun install(publish: File) {
        if (!BuildConfig.DEBUG) {
            return
        }
        try {
            nativeInstall(publish.absolutePath)
        } catch (e: UnsatisfiedLinkError) {
            LauncherLog.warn("AOT images off: ${e.message}")
        }
    }

    @JvmStatic
    private external fun nativeInstall(dir: String): Boolean
}
