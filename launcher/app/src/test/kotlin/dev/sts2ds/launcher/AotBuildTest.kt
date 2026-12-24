package dev.sts2ds.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun jitCleanupKeepsAssembliesAndNativeLibraries() {
        val publish = tmp.newFolder()
        for (name in listOf("sts2.dll", "libother.so", "sts2.dll.so", "GodotSharp.dll.so.part")) {
            File(publish, name).createNewFile()
        }
        assertEquals(2, AotBuild.removeImages(publish))
        assertEquals(setOf("sts2.dll", "libother.so"), publish.list()!!.toSet())
        assertEquals(0, AotBuild.removeImages(publish))
    }

    @Test(expected = AotBuild.CleanupFailure::class)
    fun jitCleanupRejectsAnImageItCannotRemove() {
        val publish = tmp.newFolder()
        val image = File(publish, "sts2.dll.so").apply { mkdir() }
        File(image, "child").createNewFile()
        AotBuild.removeImages(publish)
    }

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
    fun ownAssemblyChangesOnlyOwnKey() {
        val updated = ours.copy(modified = 3_000)
        val shared = AotBuild.sharedKey(listOf(game, ours), "t1")
        assertEquals(shared, AotBuild.sharedKey(listOf(game, updated), "t1"))
        assertNotEquals(AotBuild.ownKey(listOf(game, ours), shared), AotBuild.ownKey(listOf(game, updated), shared))
    }

    @Test
    fun gameAssemblyChangesSharedKey() {
        val updated = game.copy(modified = 3_000)
        assertNotEquals(AotBuild.sharedKey(listOf(game, ours), "t1"), AotBuild.sharedKey(listOf(updated, ours), "t1"))
    }

    @Test
    fun forgetOwnKeepsTheRest() {
        val record = tmp.newFile("built.txt").apply { writeText("k1\nsts2.dll\nSTS2DualScreen.dll\nSTS2Mobile.dll\n") }
        val publish = tmp.newFolder()
        val image = File(publish, "STS2DualScreen.dll.so").apply { writeText("so") }
        val kept = File(publish, "sts2.dll.so").apply { writeText("so") }

        assertEquals(setOf("sts2.dll"), AotBuild.forgetOwn(record, "k1", publish))
        assertEquals(setOf("sts2.dll"), AotBuild.readBuilt(record, "k1"))
        assertFalse(image.exists())
        assertTrue(kept.exists())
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
