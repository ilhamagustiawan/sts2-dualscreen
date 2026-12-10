package dev.sts2ds.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AotBuildTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val game = AotBuild.Staged("sts2.dll", 10_700_288, 1_000)
    private val ours = AotBuild.Staged("STS2DualScreen.dll", 300_000, 2_000)

    @Test
    fun keyIgnoresListingOrder() {
        assertEquals(AotBuild.key(listOf(game, ours), "t1"), AotBuild.key(listOf(ours, game), "t1"))
    }

    @Test
    fun restagedAssemblyChangesKey() {
        val updated = game.copy(modified = 3_000)
        assertNotEquals(AotBuild.key(listOf(game, ours), "t1"), AotBuild.key(listOf(updated, ours), "t1"))
    }

    @Test
    fun newToolchainChangesKey() {
        assertNotEquals(AotBuild.key(listOf(game), "t1"), AotBuild.key(listOf(game), "t2"))
    }

    @Test
    fun recordOfSameKeyResumes() {
        val record = tmp.newFile("built.txt").apply { writeText("k1\nsts2.dll\nSystem.dll\n") }
        assertEquals(setOf("sts2.dll", "System.dll"), AotBuild.readBuilt(record, "k1"))
    }

    @Test
    fun recordOfOtherKeyStartsOver() {
        val record = tmp.newFile("built.txt").apply { writeText("k1\nsts2.dll\n") }
        assertNull(AotBuild.readBuilt(record, "k2"))
        assertNull(AotBuild.readBuilt(File(tmp.root, "missing.txt"), "k1"))
    }

    @Test
    fun pendingSkipsBuiltAndPutsBiggestFirst() {
        val small = tmp.newFile("a.dll").apply { writeBytes(ByteArray(10)) }
        val big = tmp.newFile("b.dll").apply { writeBytes(ByteArray(1_000)) }
        val done = tmp.newFile("c.dll").apply { writeBytes(ByteArray(5_000)) }
        assertEquals(listOf("b.dll", "a.dll"), AotBuild.pending(listOf(small, big, done), setOf("c.dll")).map { it.name })
    }
}
