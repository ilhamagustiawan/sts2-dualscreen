package dev.sts2ds.launcher

import dev.sts2ds.LogLevel
import java.io.File
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LauncherLogTest {
    private var wasLevel = LogLevel.WARN
    private val seen = mutableListOf<String>()
    private val listener = LauncherLog.Listener { line, _ -> seen.add(line) }

    @Before fun setUp() {
        wasLevel = LauncherLog.level
        LauncherLog.addListener(listener)
    }

    @After fun tearDown() {
        LauncherLog.removeListener(listener)
        LauncherLog.level = wasLevel
    }

    @Test
    fun releaseStillShowsEveryLineOnTheStatusLine() {
        LauncherLog.level = LogLevel.WARN
        LauncherLog.debug("detail")
        LauncherLog.log("routine")
        LauncherLog.warn("broken")
        assertEquals(3, seen.size)
        assertTrue(seen[0].endsWith("detail"))
        assertTrue(seen[1].endsWith("routine"))
        assertTrue(seen[2].endsWith("broken"))
    }

    @Test
    fun failureWithThrowableIsKept() {
        LauncherLog.level = LogLevel.WARN
        LauncherLog.log("Download failed", IllegalStateException("boom"))
        assertTrue(seen.single().endsWith("Download failed: java.lang.IllegalStateException: boom"))
    }

    @Test
    fun levelsIncludeTheOnesBefore() {
        assertTrue(LogLevel.WARN.allows(LogLevel.WARN))
        assertFalse(LogLevel.WARN.allows(LogLevel.INFO))
        assertTrue(LogLevel.INFO.allows(LogLevel.WARN))
        assertTrue(LogLevel.INFO.allows(LogLevel.INFO))
        assertFalse(LogLevel.INFO.allows(LogLevel.DEBUG))
        assertTrue(LogLevel.DEBUG.allows(LogLevel.WARN))
        assertTrue(LogLevel.DEBUG.allows(LogLevel.INFO))
        assertTrue(LogLevel.DEBUG.allows(LogLevel.DEBUG))
    }

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun clearsBothCopiesAndPreservesOtherFiles() {
        val files = tmp.newFolder()
        val logs = File(files, "logs").apply { mkdir() }
        val external = tmp.newFolder()
        val crash = "crash-20261213-191436.log"
        val removed = listOf(
            File(files, "launcher.log"), File(external, "launcher.log"),
            File(logs, "godot.log"), File(logs, "native-fault.log"),
            File(logs, crash), File(external, crash),
        )
        val kept = listOf(
            File(files, "settings.save"), File(logs, "notes.txt"),
            File(external, "crash-export.log"), File(external, "export.log"),
        )
        (removed + kept).forEach { it.writeText("test") }
        LauncherLog.log("before clear")
        assertTrue(LauncherLog.clear(files, external))
        assertTrue(LauncherLog.snapshot().isEmpty())
        LauncherLog.log("after clear")
        assertTrue(LauncherLog.snapshot().single().endsWith("after clear"))
        removed.forEach { assertFalse(it.exists()) }
        kept.forEach { assertTrue(it.exists()) }
        assertTrue(LauncherLog.clear(files, null))
    }
}
