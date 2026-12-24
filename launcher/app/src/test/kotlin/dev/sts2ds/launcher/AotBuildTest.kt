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
    fun compatibilityUpdateKeepsGameAndRuntimeButInvalidatesPatches() {
        val compat = AotBuild.Staged(GamePrep.COMPAT_DLL_NAME, 123, 1000)
        val runtime = AotBuild.Staged("GodotSharp.dll", 2000, 1000)
        val staged = listOf(game, runtime, ours, compat)
        val changed = staged - compat + compat.copy(modified = 2000)
        val shared = AotBuild.sharedKey(staged, "t1")
        assertEquals(shared, AotBuild.sharedKey(changed, "t1"))
        assertNotEquals(AotBuild.ownKey(staged, shared), AotBuild.ownKey(changed, shared))
        assertNotEquals(shared, AotBuild.sharedKey(staged - runtime + runtime.copy(size = 999), "t1"))
    }

    @Test
    fun legacyMigrationKeepsGameAcrossPatchReplacementAndIsIdempotent() {
        val work = tmp.newFolder()
        val publish = tmp.newFolder()
        val staged = listOf(game.name, ours.name, GamePrep.COMPAT_DLL_NAME).map { name ->
            val file = File(publish, name).apply { writeText("dll") }
            File(publish, "$name.so").writeText("native")
            AotBuild.Staged(name, file.length(), file.lastModified())
        }
        val oldKey = AotBuild.key(staged.filterNot { it.name == ours.name }, "t1")
        val record = File(work, "built.txt").apply {
            writeText("$oldKey\n${game.name}\n${ours.name}\n${GamePrep.COMPAT_DLL_NAME}\n")
        }
        val own = File(work, "own.txt").apply {
            writeText(AotBuild.key(staged.filter { it.name == ours.name }, oldKey))
        }
        assertFalse(AotBuild.migrateLegacy(work, publish, "different-toolchain"))
        assertTrue(AotBuild.migrateLegacy(work, publish, "t1"))
        assertFalse(AotBuild.migrateLegacy(work, publish, "t1"))
        val shared = AotBuild.sharedKey(staged, "t1")
        assertEquals(AotBuild.ownKey(staged, shared), own.readText())
        assertEquals(staged.map { it.name }.toSet(), AotBuild.readBuilt(record, shared))
        val kept = AotBuild.forgetOwn(record, shared, publish)
        assertEquals(setOf(game.name), AotBuild.reusableImages(publish, kept))
        assertEquals("native", File(publish, "sts2.dll.so").readText())
        assertFalse(File(publish, GamePrep.COMPAT_DLL_NAME + ".so").exists())
    }

    @Test
    fun missingOrEmptyGameImageNeedsRebuildEvenWithCompletedRecord() {
        val publish = tmp.newFolder()
        val tried = setOf(game.name, "native.dll")
        assertEquals(setOf("native.dll"), AotBuild.reusableImages(publish, tried))
        val image = File(publish, "sts2.dll.so").apply { createNewFile() }
        assertEquals(setOf("native.dll"), AotBuild.reusableImages(publish, tried))
        image.writeText("game")
        assertEquals(tried, AotBuild.reusableImages(publish, tried))
        assertFalse(game.name in AotBuild.reusableImages(publish, emptySet()))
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
