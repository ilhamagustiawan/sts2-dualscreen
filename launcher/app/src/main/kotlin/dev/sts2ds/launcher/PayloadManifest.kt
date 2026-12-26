// PayloadManifest — the note in the game folder that says which game it is.
//
// Sts2MobileLauncher writes .payload_manifest.json as it imports a game, and
// its compat pack reads it: the OpenGL shader precompile runs once per game
// build, and without the note it can't tell the build, so it ran on every
// launch and learned nothing. Only the fields the pack reads are written.

package dev.sts2ds.launcher

import org.json.JSONObject
import java.io.File
import java.io.IOException

object PayloadManifest {
    const val FILE_NAME = ".payload_manifest.json"

    /** [pckSha] is of the PCK as the game runs it, so after [PckPatcher]. */
    fun render(version: String, dllSha: String, pckSha: String): String =
        JSONObject()
            .put(
                "game",
                JSONObject()
                    .put("release_info", JSONObject().put("version", version))
                    .put("sts2_dll_sha256", dllSha)
                    .put("pck_sha256_after_patch", pckSha),
            )
            .toString(2)

    /** Writes [dir]'s manifest, unless it already holds [text]. */
    fun write(dir: File, text: String) {
        val file = File(dir, FILE_NAME)
        if (file.isFile && file.readText() == text) {
            return
        }
        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("could not write $file")
        }
    }
}
