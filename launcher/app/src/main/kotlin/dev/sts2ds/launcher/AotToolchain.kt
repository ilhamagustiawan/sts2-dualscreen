// AotToolchain — runs the AOT tools packed in the APK (tools/aot/make-toolchain.sh):
// Mono's AOT compiler, GNU as and ld, all linked against musl.
//
// Android executes files only from the native library directory, and only
// extracts lib*.so there, so the tools carry lib names and run through
// musl's loader, which also finds their libraries under their real sonames:
//
//   <native lib dir>/libaotld.so --library-path files/aot/lib \
//       <native lib dir>/libaotcross.so <args>
//   files/aot/lib/libc++.so.1 -> <native lib dir>/libaotlib-libc++.so.1.so
//
// Each tool is a process of its own: a crash in it never takes the launcher
// down, and an interrupt kills it.

package dev.sts2ds.launcher

import android.content.Context
import android.system.Os
import java.io.File
import java.io.IOException

class AotToolchain(context: Context) {
    private val nativeDir = File(context.applicationInfo.nativeLibraryDir)
    private val libDir = File(context.filesDir, "aot/lib")
    private val loader = File(nativeDir, "libaotld.so")
    private val compiler = File(nativeDir, "libaotcross.so")
    private val assembler = File(nativeDir, "libaotas.so")
    private val linker = File(nativeDir, "libaotlink.so")

    private val opt = File(nativeDir, "libaotopt.so")
    private val llc = File(nativeDir, "libaotllc.so")

    enum class Inlining { ON, OFF }

    /** False in an APK built without the toolchain. */
    val available: Boolean
        get() = listOf(loader, compiler, assembler, linker).all { it.isFile }

    /** Changes with every toolchain, so images it built are known stale. */
    val version: String
        get() = "${compiler.length()}:${assembler.length()}:${linker.length()}:llvm1:${opt.length()}:${llc.length()}"

    /** Links each packed library to its soname; cheap when nothing changed. */
    fun prepare() {
        libDir.mkdirs()
        for (lib in nativeDir.listFiles().orEmpty()) {
            val soname = sonameOf(lib.name) ?: continue
            val link = File(libDir, soname)
            if (link.canonicalPath == lib.canonicalPath) continue
            link.delete()
            Os.symlink(lib.absolutePath, link.absolutePath)
        }
    }

    /** `--aot=asmonly`: [dll] in [publish] to assembly [out], against what the game loads. */
    fun compile(dll: String, publish: File, out: File, tmp: File, inlining: Inlining, log: File, llvm: File?) {
        val args = mutableListOf(compiler.absolutePath)
        // A Harmony detour misses copies inlined into callers.
        if (inlining == Inlining.OFF) args += "-O=-inline"
        var options = "--aot=asmonly,mtriple=$TRIPLE,outfile=$out,temp-path=$tmp"
        if (llvm != null) {
            args += "--llvm"
            // Leave bitcode for the launcher to run opt and llc through musl.
            options += ",llvm,no-opt,llvm-outfile=$llvm"
        }
        args += options
        args += dll
        run(args, publish, log, mapOf("MONO_PATH" to publish.absolutePath))
    }

    // Mirror Mono 9.0.7's ARM64 pipeline including GC safepoints and unwind data.
    fun optimize(source: File, llvm: File, log: File, progress: AotBuild.Progress) {
        val tmp = source.parentFile!!
        val bc = File("$source.bc")
        val optimized = File("$source.opt.bc")
        if (bc.length() == 0L) throw IOException("Missing LLVM bitcode")
        progress.onProgress(AotProgress.Llvm.OPTIMIZE)
        LauncherLog.log("Game compilation: optimizing sts2.dll (${bc.length()} bytes)")
        run(listOf(opt.absolutePath, "-f", "-disable-tail-calls", "-passes=default<O2>,place-safepoints",
            "-spp-all-backedges", "-o", optimized.path, bc.path), tmp, log)
        bc.delete()
        progress.onProgress(AotProgress.Llvm.ARM64)
        LauncherLog.log("Game compilation: generating ARM64 code for sts2.dll")
        run(listOf(llc.absolutePath, "-enable-implicit-null-checks", "-disable-fault-maps",
            "-march=aarch64", "-asm-verbose=false", "-mtriple=$TRIPLE", "-disable-gnu-eh-frame",
            "-enable-mono-eh-frame", "-mono-eh-frame-symbol=mono_aot_sts2_eh_frame",
            "-disable-tail-calls", "-relocation-model=pic", "-filetype=obj",
            "-o", llvm.path, optimized.path), tmp, log)
        if (llvm.length() == 0L) throw IOException("Missing LLVM object")
    }

    fun assemble(source: File, obj: File, log: File) {
        run(listOf(assembler.absolutePath, "-o", obj.absolutePath, source.absolutePath), obj.parentFile!!, log)
    }

    /** --no-relax: Mono rewrites its PLT entries at run time and expects them as emitted. */
    fun link(obj: File, image: File, soname: String, log: File, llvm: File?) {
        val args = mutableListOf(
            linker.absolutePath, "-shared", "--no-relax", "-z", "noexecstack",
            "-soname", soname, "-o", image.absolutePath, obj.absolutePath,
        )
        if (llvm != null) {
            args += listOf(llvm.path, "-z", "defs", "--as-needed", "/system/lib64/libm.so", "/system/lib64/libc.so")
        }
        run(args, obj.parentFile!!, log)
    }

    /** Runs [tool] through musl's loader; output goes to [log]. */
    private fun run(tool: List<String>, dir: File, log: File, env: Map<String, String> = emptyMap()) {
        val command = listOf(loader.absolutePath, "--library-path", libDir.absolutePath) + tool
        val process = ProcessBuilder(command)
            .directory(dir)
            .redirectErrorStream(true)
            .redirectOutput(log)
            .also { it.environment().putAll(env) }
            .start()
        val code = try {
            process.waitFor()
        } catch (e: InterruptedException) {
            process.destroyForcibly()
            throw e
        }
        if (code != 0) throw IOException("${File(tool[0]).name} exited with $code")
    }

    companion object {
        private const val TRIPLE = "aarch64-linux-android"
        private const val LIB_PREFIX = "libaotlib-"
        private const val LIB_SUFFIX = ".so"

        /** "libaotlib-libc++.so.1.so" → "libc++.so.1"; null for any other file. */
        fun sonameOf(packed: String): String? {
            if (!packed.startsWith(LIB_PREFIX) || !packed.endsWith(LIB_SUFFIX)) return null
            return packed.removePrefix(LIB_PREFIX).removeSuffix(LIB_SUFFIX).ifEmpty { null }
        }
    }
}
