// RuntimeHost — readies the game's process for its .NET runtime, before the
// engine starts it. Follows Sts2MobileLauncher's AndroidRuntimeEnvironment (MIT).

package dev.sts2ds.launcher

import android.content.Context
import android.system.Os
import java.io.File
import java.io.IOException

object RuntimeHost {
    /** Read by the engine; without it the engine starts no runtime. */
    private const val ENV_RUNTIME = "STS2_MANAGED_RUNTIME"

    /** Where the engine finds libcoreclr.so and libclrjit.so. */
    private const val ENV_NATIVE_DIR = "STS2_CORECLR_NATIVE_DIR"

    private const val CRYPTO = "System.Security.Cryptography.Native.Android"
    private const val MONO_PREFIX = "mono9_"
    private val MONO_LIBRARIES = listOf(
        "System.Native", "System.Globalization.Native", "System.IO.Compression.Native", CRYPTO,
    )

    private var started: GameRuntime? = null

    /** Once per process: neither runtime can be unloaded. */
    @JvmStatic @Synchronized
    fun start(context: Context, runtime: GameRuntime) {
        val running = started
        if (running != null) {
            if (running != runtime) throw IOException("Close the game fully to change its runtime")
            return
        }
        val nativeDir = context.applicationInfo.nativeLibraryDir
        Os.setenv(ENV_RUNTIME, runtime.id, true)
        Os.setenv(ENV_NATIVE_DIR, nativeDir, true)

        // CoreCLR's libraries hold the plain names. Mono's keep their SONAME
        // under another file name, so loaded first they answer to the plain one.
        val aliased = File(nativeDir, "lib$MONO_PREFIX$CRYPTO.so").isFile
        val libraries = if (runtime == GameRuntime.MONO && aliased) MONO_LIBRARIES.map { MONO_PREFIX + it } else listOf(CRYPTO)
        try {
            libraries.forEach(System::loadLibrary)
        } catch (e: UnsatisfiedLinkError) {
            throw IOException("This APK is missing a runtime library. Reinstall the app.", e)
        }
        started = runtime
        LauncherLog.log("Runtime: ${runtime.id}")
    }
}
