// AotImages — the AOT images beside the staged assemblies, built by AotBuild
// or pushed by `make aot` (docs/NATIVE.md). libsts2ds (aot.c) tells Mono
// where to find them. With no image there, Mono starts exactly as before.

package dev.sts2ds.launcher

import java.io.File

object AotImages {
    private const val IMAGE_SUFFIX = ".dll.so"

    /** In the game's process, after libsts2ds is loaded and before the engine starts. */
    @JvmStatic
    fun install(publish: File) {
        if (publish.listFiles { f -> f.name.endsWith(IMAGE_SUFFIX) }.isNullOrEmpty()) {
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
