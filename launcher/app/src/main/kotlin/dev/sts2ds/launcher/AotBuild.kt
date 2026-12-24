// AotBuild — compiles the staged assemblies to native code on the device
// (docs/NATIVE.md, "AOT on the device"), so Mono runs them without JIT-ing
// each method on first use. The images are made from the user's own copy of
// the game and never leave the device.
//
//   publish/sts2.dll  →  AotToolchain: compile, assemble, link  →  publish/sts2.dll.so
//
// Game and runtime images share a key. The entry, dual-screen and compatibility
// assemblies depend on that group, but the game does not reference them.
// Their separate key lets an APK change patches without recompiling the game.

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

    private val LEGACY_OWN = setOf("STS2Mobile.dll", "STS2DualScreen.dll")
    private val OWN = LEGACY_OWN + GamePrep.COMPAT_DLL_NAME
    private const val GAME = "sts2.dll"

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
        fun onProgress(event: AotProgress)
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
        val staged = dlls.map(::stagedFile)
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
        val completed = built.orEmpty()
        val reusable = reusableImages(publish, completed)
        if (GAME in reusable) LauncherLog.log("AOT: reusing cached $GAME.so")
        val pending = pending(dlls, reusable)
        val todo = pending.filterNot { it.name == GAME }
        val gamePending = pending.size != todo.size
        if (pending.isEmpty()) return true

        toolchain.prepare()
        val started = System.nanoTime()
        var images = 0
        if (todo.isNotEmpty()) progress.onProgress(AotProgress.Libraries(0, todo.size))
        val pool = Executors.newFixedThreadPool(jobs())
        val finished = ExecutorCompletionService<Pair<String, Boolean>>(pool)
        try {
            for (dll in todo) {
                finished.submit { dll.name to buildOne(toolchain, publish, work, dll.name) }
            }
            // In the order they finish; each is recorded so a stop resumes after it.
            repeat(todo.size) { index ->
                val (name, image) = finished.take().get()
                if (image) images++
                builtFile.appendText("$name\n")
                progress.onProgress(AotProgress.Libraries(index + 1, todo.size))
            }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            // An interrupt here interrupts each compile, which kills its process.
            pool.shutdownNow()
        }
        // Run the memory-intensive LLVM job by itself after the smaller images.
        if (gamePending) {
            progress.onProgress(AotProgress.Llvm.BITCODE)
            val name = GAME
            if (buildOne(toolchain, publish, work, name, llvmProgress = progress)) {
                images++
            } else {
                progress.onProgress(AotProgress.Fallback)
                if (buildOne(toolchain, publish, work, name)) images++
            }
            builtFile.appendText("$name\n")
        }
        LauncherLog.log("AOT: built $images images of ${pending.size} assemblies in ${(System.nanoTime() - started) / 1_000_000_000} s")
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

    private fun stagedFile(file: File) = Staged(file.name, file.length(), file.lastModified())

    // A completed record can outlive a removed image (e.g. make aot-remove).
    internal fun reusableImages(publish: File, completed: Set<String>): Set<String> {
        val game = File(publish, GAME + IMAGE_SUFFIX)
        return if (game.isFile && game.length() > 0) completed else completed - GAME
    }

    /** Validate the previous APK's record before GamePrep replaces the compatibility DLL. */
    internal fun migrateLegacy(work: File, publish: File, toolchain: String): Boolean {
        val record = File(work, BUILT_FILE)
        if (!record.isFile) return false
        val dlls = publish.listFiles { f -> f.name.endsWith(DLL_SUFFIX) } ?: return false
        val staged = dlls.map(::stagedFile)
        if (staged.none { it.name == GamePrep.COMPAT_DLL_NAME }) return false
        val oldKey = key(staged.filter { it.name !in LEGACY_OWN }, toolchain)
        val tried = readBuilt(record, oldKey) ?: return false
        val newKey = sharedKey(staged, toolchain)
        val own = File(work, OWN_FILE)
        // A stale own record must stay stale so ensure() refreshes these images.
        if (own.isFile && own.readText() == key(staged.filter { it.name in LEGACY_OWN }, oldKey)) {
            own.writeText(ownKey(staged, newKey))
        }
        writeRecord(record, newKey, tried)
        return true
    }

    private fun writeRecord(record: File, key: String, tried: Set<String>) {
        val temp = File(record.parentFile, record.name + PART_SUFFIX)
        temp.writeText((listOf(key) + tried).joinToString("\n", postfix = "\n"))
        if (!temp.renameTo(record)) throw IOException("Cannot replace AOT record")
    }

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
        writeRecord(record, key, kept)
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
    private fun buildOne(
        toolchain: AotToolchain, publish: File, work: File, name: String,
        llvmProgress: Progress? = null,
    ): Boolean {
        val tmp = File(work, "tmp/$name").apply { deleteRecursively(); mkdirs() }
        val log = File(tmp, "log")
        val image = File(publish, name + IMAGE_SUFFIX)
        val part = File(publish, name + IMAGE_SUFFIX + PART_SUFFIX)
        try {
            val source = File(tmp, "$name.s")
            val obj = File(tmp, "$name.o")
            val inlining = if (name in NO_INLINE) AotToolchain.Inlining.OFF else AotToolchain.Inlining.ON
            val llvm = if (llvmProgress != null) File(tmp, "$name.llvm.o") else null
            if (llvmProgress != null) LauncherLog.log("Game compilation: emitting bitcode for $name")
            toolchain.compile(name, publish, source, tmp, inlining, log, llvm)
            if (llvm != null && llvmProgress != null) {
                toolchain.optimize(source, llvm, log, llvmProgress)
                llvmProgress.onProgress(AotProgress.Llvm.LINK)
            }
            toolchain.assemble(source, obj, log)
            // Written aside, then renamed: Mono never sees half an image.
            toolchain.link(obj, part, name + IMAGE_SUFFIX, log, llvm)
            if (!part.renameTo(image)) throw IOException("could not rename $part")
            if (llvmProgress != null) LauncherLog.log("Game compilation: installed ${image.name} (${image.length()} bytes)")
            return true
        } catch (e: IOException) {
            val output = if (log.isFile) log.readText() else ""
            if (llvmProgress != null) {
                LauncherLog.warn("Game compilation: $name failed, retrying with standard compilation: ${e.message} ${output.takeLast(500)}")
            } else if (output.contains(NOT_IL)) {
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
