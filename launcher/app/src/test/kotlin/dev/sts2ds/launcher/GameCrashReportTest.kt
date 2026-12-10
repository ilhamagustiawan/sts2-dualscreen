package dev.sts2ds.launcher

import android.app.ApplicationExitInfo
import dev.sts2ds.launcher.GameCrashReport.Exit
import dev.sts2ds.launcher.GameCrashReport.Shown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameCrashReportTest {
    private val sigkill = 9
    private val sigabrt = 6

    @Test
    fun crashReasonsAreCrashes() {
        val reasons = listOf(
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
        )
        for (reason in reasons) {
            assertEquals(Exit.CRASH, GameCrashReport.classify(reason, 0, Shown.BACKGROUND))
        }
    }

    @Test
    fun quittingTheGameIsNormal() {
        // GodotApp quits with killProcess(myPid): SIGKILL from itself.
        assertEquals(Exit.NORMAL, GameCrashReport.classify(ApplicationExitInfo.REASON_SIGNALED, sigkill, Shown.FOREGROUND))
        assertEquals(Exit.NORMAL, GameCrashReport.classify(ApplicationExitInfo.REASON_EXIT_SELF, 0, Shown.FOREGROUND))
        assertEquals(Exit.NORMAL, GameCrashReport.classify(ApplicationExitInfo.REASON_USER_REQUESTED, 0, Shown.FOREGROUND))
    }

    @Test
    fun abnormalExitsAreCrashes() {
        // Mono's crash handler ends the process with exit(non-zero).
        assertEquals(Exit.CRASH, GameCrashReport.classify(ApplicationExitInfo.REASON_EXIT_SELF, 1, Shown.FOREGROUND))
        assertEquals(Exit.CRASH, GameCrashReport.classify(ApplicationExitInfo.REASON_SIGNALED, sigabrt, Shown.FOREGROUND))
    }

    @Test
    fun lowMemoryCountsOnlyWhileShown() {
        assertEquals(Exit.CRASH, GameCrashReport.classify(ApplicationExitInfo.REASON_LOW_MEMORY, 0, Shown.FOREGROUND))
        assertEquals(Exit.NORMAL, GameCrashReport.classify(ApplicationExitInfo.REASON_LOW_MEMORY, 0, Shown.BACKGROUND))
    }

    @Test
    fun fatalLineIsTheFirstFatalMessage() {
        val log = """
            11-08 12:05:27.991  7627  7701 W DOTNET  : finalizer guard: released 64732 held back objects
            11-08 12:05:28.043  7627  7756 F libc    : FORTIFY: pthread_mutex_lock called on a destroyed mutex (0xb4)
            11-08 12:05:28.045  7627  7756 E godot   : USER ERROR: BUG: Unreferenced static string to 0: markers
        """.trimIndent()
        assertEquals(
            "FORTIFY: pthread_mutex_lock called on a destroyed mutex (0xb4)",
            GameCrashReport.fatalLine(log),
        )
        assertNull(GameCrashReport.fatalLine("11-08 12:05:27.991  7627  7701 I godot   : all fine"))
    }

    @Test
    fun faultThreadIsTheSignalledOne() {
        // The thread that ran exit() is recorded too; the abort names the culprit.
        val record = """
            === native fault ===
            event: exit()
            tid: 7701
            thread: Godot Main
            === native fault ===
            event: SIGABRT
            tid: 7756
            thread: WorkerThread
        """.trimIndent()
        assertEquals("WorkerThread", GameCrashReport.faultThread(record))
        assertNull(GameCrashReport.faultThread("event: exit()\nthread: Godot Main"))
    }

    @Test
    fun staleKeepsTheNewest() {
        val names = listOf(
            "crash-20261117-100000.log",
            "crash-20261116-090000.log",
            "crash-20261117-110000.log",
            "godot.log",
        )
        assertEquals(listOf("crash-20261116-090000.log"), GameCrashReport.stale(names, 2))
        assertTrue(GameCrashReport.stale(names, 5).isEmpty())
    }

    @Test
    fun issueUrlIsEncodedAndBounded() {
        val url = GameCrashReport.issueUrl("Game crash: a & b", "line 1\nline 2 " + "x".repeat(20_000))
        assertTrue(url.startsWith(GameCrashReport.ISSUE_URL + "?title=Game%20crash%3A%20a%20%26%20b&body=line%201%0Aline%202%20"))
        assertFalse(url.contains('+'))
        assertTrue(url.length < 8_000)
    }
}
