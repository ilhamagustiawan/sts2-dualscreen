package dev.sts2ds.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PayloadManifestTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dllSha = "a".repeat(64)
    private val pckSha = "b".repeat(64)

    /** Read the way the compat pack does (GlesProgramWarmup.Fingerprint). */
    @Test
    fun namesTheGameWhereTheCompatPackLooks() {
        val dir = tmp.newFolder()
        PayloadManifest.write(dir, PayloadManifest.render("v0.115.0", dllSha, pckSha))

        val game = JSONObject(File(dir, ".payload_manifest.json").readText()).getJSONObject("game")
        assertEquals("v0.115.0", game.getJSONObject("release_info").getString("version"))
        assertEquals(dllSha, game.getString("sts2_dll_sha256"))
        assertEquals(pckSha, game.getString("pck_sha256_after_patch"))
    }

    @Test
    fun replacesAnotherBuildsManifestAndLeavesNothingElse() {
        val dir = tmp.newFolder()
        PayloadManifest.write(dir, PayloadManifest.render("v0.114.0", pckSha, dllSha))
        val text = PayloadManifest.render("v0.115.0", dllSha, pckSha)
        PayloadManifest.write(dir, text)

        assertEquals(text, File(dir, PayloadManifest.FILE_NAME).readText())
        assertEquals(listOf(PayloadManifest.FILE_NAME), dir.list()!!.toList())
    }
}
