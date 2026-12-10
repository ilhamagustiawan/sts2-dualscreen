package dev.sts2ds.launcher

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** Cheap preflight checks; these do not claim to verify the depot's checksums. */
internal object LaunchFiles {
    fun requireReady(gameDir: File, pckName: String, assemblyDir: String) {
        if (File(gameDir, ".download-started").exists() && !File(gameDir, ".download-complete").isFile) {
            throw IOException("The game download was interrupted. Resume Download game before launching.")
        }
        for (path in listOf(pckName, "$assemblyDir/sts2.dll")) {
            val file = File(gameDir, path)
            if (!file.isFile || file.length() == 0L) {
                throw IOException("Game file $path is missing or empty. Download the game again before launching.")
            }
        }
    }

    /** Cached staging is usable only while every recorded file is still present. */
    fun stagedFilesPresent(dir: File, names: Collection<String>, allowEmpty: Boolean = false): Boolean =
        names.isNotEmpty() && names.all { name ->
            val file = File(dir, name)
            file.isFile && (allowEmpty || file.length() > 0L)
        }

    /** True when [input] holds exactly [file]'s bytes. */
    fun sameContent(input: InputStream, file: File): Boolean {
        FileInputStream(file).use { y ->
            val bx = ByteArray(BLOCK)
            val by = ByteArray(BLOCK)
            while (true) {
                val nx = readFully(input, bx)
                val ny = readFully(y, by)
                if (nx != ny) {
                    return false
                }
                if (nx <= 0) {
                    return true
                }
                for (i in 0 until nx) {
                    if (bx[i] != by[i]) {
                        return false
                    }
                }
            }
        }
    }

    private const val BLOCK = 1 shl 16

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) {
                break
            }
            total += n
        }
        return total
    }
}
