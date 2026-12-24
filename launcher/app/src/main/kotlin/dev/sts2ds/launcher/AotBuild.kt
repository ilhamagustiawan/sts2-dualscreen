// AotBuild — compiles the staged assemblies to native code on the device
// (docs/NATIVE.md, "AOT on the device"), so Mono runs them without JIT-ing
// each method on first use. The images are made from the user's own copy of
// the game and never leave the device.
//
//   publish/sts2.dll  →  AotToolchain: compile, assemble, link  →  publish/sts2.dll.so
//
// An image is only valid against the exact assemblies it was compiled with,
// so one key covers them all: any staged DLL that changes (an update, a new
// APK) or a new toolchain deletes every image and starts over. The app's own
// assemblies are the exception: nothing else references them, so they have
// a key of their own, and a new APK rebuilds only them. Within a key the
// work resumes: files/aot/built.txt lists the assemblies already tried.
// Whatever fails stays on the JIT, as without AOT.

package dev.sts2ds.launcher

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors

object AotBuild {
    private const val DLL_SUFFIX = ".dll"
    private const val IMAGE_SUFFIX = ".so"
    private const val PART_SUFFIX = ".part"
    private const val BUILT_FILE = "built.txt"
    private const val OWN_FILE = "own.txt"

    /** The compiler's answer for the Windows native DLLs the depot carries: not IL. */
    private const val NOT_IL = "Can not open image"

    /** The app's own assemblies: the entry and the bottom screen. No other assembly references them. */
    private val OWN = setOf("STS2Mobile.dll", "STS2DualScreen.dll")

    /** At most this many compiles at once: each holds its assembly's whole IR. */
    private const val MAX_JOBS = 6

    /**
     * Assemblies the game's Harmony patches touch, compiled without inlining
     * so a detour also covers callers (the dev build logs the current list).
     */
    private val NO_INLINE = setOf(
        "sts2.dll", GamePrep.COMPAT_DLL_NAME, "0Harmony.dll", "MonoMod.Utils.dll", "System.Private.CoreLib.dll",
    )

    fun interface Progress {
        fun onProgress(done: Int, total: Int)
    }

    /**
     * Builds the images [publish] lacks. Blocks; an interrupt stops it, and
     * the next call resumes. Returns false when this APK has no toolchain.
     */
    fun ensure(context: Context, publish: File, progress: Progress): Boolean {
        val toolchain = AotToolchain(context)
        if (!toolchain.available) return false
        val work = File(context.filesDir, "aot")
        val builtFile = File(work, BUILT_FILE)
        val ownFile = File(work, OWN_FILE)
        val dlls = publish.listFiles { f -> f.name.endsWith(DLL_SUFFIX) }.orEmpty().toList()
        val staged = dlls.map { Staged(it.name, it.length(), it.lastModified()) }
        val key = sharedKey(staged, toolchain.version)
        val ownKey = ownKey(staged, key)

        // A new key invalidates every image; a new own key, only the app's.
        var built = readBuilt(builtFile, key)
        if (built == null) {
            removeImages(publish)
            work.mkdirs()
            builtFile.writeText("$key\n")
        } else if (!ownFile.isFile || ownFile.readText() != ownKey) {
            built = forgetOwn(builtFile, key, publish)
        }
        ownFile.writeText(ownKey)
        val todo = pending(dlls, built.orEmpty())
        if (todo.isEmpty()) return true

        toolchain.prepare()
        val started = System.nanoTime()
        val total = dlls.size
        var done = total - todo.size
        var images = 0
        progress.onProgress(done, total)
        val pool = Executors.newFixedThreadPool(jobs())
        val finished = ExecutorCompletionService<Pair<String, Boolean>>(pool)
        try {
            for (dll in todo) {
                finished.submit { dll.name to buildOne(toolchain, publish, work, dll.name) }
            }
            // In the order they finish; each is recorded so a stop resumes after it.
            repeat(todo.size) {
                val (name, image) = finished.take().get()
                if (image) images++
                builtFile.appendText("$name\n")
                done++
                progress.onProgress(done, total)
            }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            // An interrupt here interrupts each compile, which kills its process.
            pool.shutdownNow()
        }
        LauncherLog.log("AOT: built $images images of ${todo.size} assemblies in ${(System.nanoTime() - started) / 1_000_000_000} s")
        return true
    }

    /** Deletes every image and the record of them: the game runs on the JIT alone. */
    fun remove(context: Context, publish: File) {
        val removed = removeImages(publish)
        File(context.filesDir, "aot/$BUILT_FILE").delete()
        if (removed > 0) LauncherLog.log("AOT: removed $removed images")
    }

    /** One staged assembly; the key is made of these. */
    data class Staged(val name: String, val size: Long, val modified: Long)

    fun key(staged: List<Staged>, toolchain: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (s in staged.sortedBy { it.name }) {
            digest.update("${s.name}:${s.size}:${s.modified}\n".toByteArray())
        }
        digest.update(toolchain.toByteArray())
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The key of every assembly but the app's own. */
    fun sharedKey(staged: List<Staged>, toolchain: String): String =
        key(staged.filter { it.name !in OWN }, toolchain)

    /** The key of the app's own assemblies, under [sharedKey]: they reference the rest. */
    fun ownKey(staged: List<Staged>, sharedKey: String): String =
        key(staged.filter { it.name in OWN }, sharedKey)

    /** Deletes the app's own images and drops them from [record]; returns what is left. */
    fun forgetOwn(record: File, key: String, publish: File): Set<String> {
        val kept = readBuilt(record, key).orEmpty() - OWN
        for (name in OWN) {
            removeImage(File(publish, name + IMAGE_SUFFIX))
        }
        record.writeText((listOf(key) + kept).joinToString("\n", postfix = "\n"))
        return kept
    }

    /** The assemblies tried under [key], or null when the record is for another key. */
    fun readBuilt(record: File, key: String): Set<String>? {
        if (!record.isFile) return null
        val lines = record.readLines()
        if (lines.firstOrNull() != key) return null
        return lines.drop(1).filter { it.isNotEmpty() }.toSet()
    }

    /** What is left to try, biggest first so the long compiles start early. */
    fun pending(dlls: List<File>, built: Set<String>): List<File> =
        dlls.filter { it.name !in built }.sortedByDescending { it.length() }

    /** Compile, assemble, link; true when [name]'s image is in place. */
    private fun buildOne(toolchain: AotToolchain, publish: File, work: File, name: String): Boolean {
        val tmp = File(work, "tmp/$name").apply { deleteRecursively(); mkdirs() }
        val log = File(tmp, "log")
        val image = File(publish, name + IMAGE_SUFFIX)
        val part = File(publish, name + IMAGE_SUFFIX + PART_SUFFIX)
        try {
            val source = File(tmp, "$name.s")
            val obj = File(tmp, "$name.o")
            val inlining = if (name in NO_INLINE) AotToolchain.Inlining.OFF else AotToolchain.Inlining.ON
            toolchain.compile(name, publish, source, tmp, inlining, log)
            toolchain.assemble(source, obj, log)
            // Written aside, then renamed: Mono never sees half an image.
            toolchain.link(obj, part, name + IMAGE_SUFFIX, log)
            if (!part.renameTo(image)) throw IOException("could not rename $part")
            return true
        } catch (e: IOException) {
            val output = if (log.isFile) log.readText() else ""
            if (output.contains(NOT_IL)) {
                LauncherLog.debug("AOT: $name is not IL")
            } else {
                LauncherLog.warn("AOT: $name stays on the JIT: ${e.message}: ${output.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()}")
            }
            part.delete()
            return false
        } finally {
            tmp.deleteRecursively()
        }
    }

    class CleanupFailure(message: String) : IOException(message)

    private fun removeImage(image: File) {
        if (!image.delete() && image.exists()) throw CleanupFailure("Cannot remove AOT image ${image.name}")
    }

    internal fun removeImages(publish: File): Int {
        val images = publish.listFiles { f ->
            f.name.endsWith(DLL_SUFFIX + IMAGE_SUFFIX) || f.name.endsWith(DLL_SUFFIX + IMAGE_SUFFIX + PART_SUFFIX)
        } ?: throw CleanupFailure("Cannot inspect AOT images in $publish")
        images.forEach(::removeImage)
        return images.size
    }

    /** Leaves two cores to the launcher and the system. */
    private fun jobs(): Int = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(1, MAX_JOBS)
}
