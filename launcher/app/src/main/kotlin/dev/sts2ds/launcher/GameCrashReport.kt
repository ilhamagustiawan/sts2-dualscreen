// GameCrashReport — what the launcher keeps of a game that crashed.
//
// The game runs in its own process; when it dies the launcher comes back with
// no word of why, and Mono's crash handler exits before Android writes a
// tombstone. So after each game session the launcher asks Android how the
// game's process ended and, when it crashed, saves a report:
//
//   exit reason (ApplicationExitInfo)
//   native-fault.log     the thread and frames of the abort (fault.c)
//   logcat of the pid    readable by the app itself, no permission needed
//
// in files/logs (the Log screen) and in Android/data/<pkg>/files (USB), and
// asks the player to report it on GitHub.

package dev.sts2ds.launcher

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object GameCrashReport {

    const val ISSUE_URL = "https://github.com/ilhamagustiawan/sts2-dualscreen/issues/new"

    enum class Exit { NORMAL, CRASH }

    /** Whether the game was on screen when it died. */
    enum class Shown { FOREGROUND, BACKGROUND }

    class Report(
        val fileName: String,
        /** Where a player can reach the file: external storage when there is one. */
        val path: String,
        val fatal: String,
        val title: String,
        val issueUrl: String,
        /** The report, cut to what fits through an Intent. */
        val shareText: String,
    )

    private const val PREFS = "game_crash_report"
    private const val KEY_LAST_EXIT = "last_game_exit_ms"
    private const val NONE = -1L

    private const val LOGS_DIR = "logs"
    private const val FAULT_FILE = "native-fault.log"
    private const val PREFIX = "crash-"
    private const val SUFFIX = ".log"
    private const val KEEP = 5

    private const val MAX_EXITS = 5
    private const val LOGCAT_LINES = 2000
    private const val SIGKILL = 9

    // GitHub reads both from the URL; kept well under its length limit.
    private const val MAX_TITLE = 120
    private const val MAX_BODY = 2000
    private const val MAX_NATIVE_IN_BODY = 1200

    /** Binder transactions are 1 MB per process; see LogActivity.sendable. */
    private const val MAX_SHARE = 128 * 1024

    private val FATAL = Regex("FORTIFY|FATAL|Fatal signal|Got a SIG|Unhandled [Ee]xception")

    /** How the game's process ended, as the player saw it. */
    fun classify(reason: Int, status: Int, shown: Shown): Exit =
        when (reason) {
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> Exit.CRASH
            // Mono's crash handler ends with exit(non-zero); a clean exit is 0.
            ApplicationExitInfo.REASON_EXIT_SELF -> if (status != 0) Exit.CRASH else Exit.NORMAL
            // GodotApp quits with killProcess: SIGKILL from itself.
            ApplicationExitInfo.REASON_SIGNALED -> if (status != SIGKILL) Exit.CRASH else Exit.NORMAL
            // Killed for memory while playing looks like a crash to the player.
            ApplicationExitInfo.REASON_LOW_MEMORY -> if (shown == Shown.FOREGROUND) Exit.CRASH else Exit.NORMAL
            else -> Exit.NORMAL
        }

    /** The message of the first fatal logcat line, e.g. "FORTIFY: pthread_mutex_lock called on a destroyed mutex". */
    fun fatalLine(logcat: String): String? {
        val line = logcat.lineSequence().firstOrNull { FATAL.containsMatchIn(it) } ?: return null
        return line.substringAfter(": ", line).trim()
    }

    /** The thread named by the first signal record of native-fault.log. */
    fun faultThread(record: String): String? {
        var inSignal = false
        for (line in record.lineSequence()) {
            if (line.startsWith("event: ")) {
                inSignal = line.startsWith("event: SIG")
                continue
            }
            if (inSignal && line.startsWith("thread: ")) {
                return line.removePrefix("thread: ")
            }
        }
        return null
    }

    /** Reports past the newest [keep], to delete. Names sort by their timestamp. */
    fun stale(names: List<String>, keep: Int): List<String> =
        names.filter { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }
            .sortedDescending()
            .drop(keep)

    /** A new-issue page with the title and body filled in. */
    fun issueUrl(title: String, body: String): String =
        "$ISSUE_URL?title=${encode(title.take(MAX_TITLE))}&body=${encode(body.take(MAX_BODY))}"

    // URLEncoder writes spaces as '+'; %20 reads the same everywhere.
    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /**
     * The game's last exit, when it was a crash not reported before. Call off
     * the main thread, once the game's process has gone.
     */
    @Synchronized
    fun collect(context: Context): Report? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val exit = am.getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXITS)
            .firstOrNull { it.processName == context.packageName } ?: return null

        // Each exit once. The first run only notes the newest, so an exit
        // from before this build is not reported as new.
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(KEY_LAST_EXIT, NONE)
        if (exit.timestamp <= seen) {
            return null
        }
        prefs.edit().putLong(KEY_LAST_EXIT, exit.timestamp).apply()
        if (seen == NONE) {
            return null
        }

        val visible = exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        val shown = if (visible) Shown.FOREGROUND else Shown.BACKGROUND
        if (classify(exit.reason, exit.status, shown) == Exit.NORMAL) {
            return null
        }
        return save(context, exit)
    }

    private fun save(context: Context, exit: ApplicationExitInfo): Report {
        val logs = File(context.filesDir, LOGS_DIR)

        // The game's own record of the abort, written by fault.c; one per session.
        val faultFile = File(logs, FAULT_FILE)
        val native = runCatching { faultFile.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        faultFile.delete()

        val logcat = logcat(exit.pid)
        val reason = reasonName(exit.reason)
        val fatal = fatalLine(logcat) ?: reason
        val thread = faultThread(native) ?: "?"
        val version = appVersion(context)

        val head = buildString {
            append("STS2 Dual Screen ").append(version).append('\n')
            append(LauncherLog.deviceSummary()).append('\n')
            append("exit: ").append(reason).append(", status ").append(exit.status)
            append(", ").append(exit.description ?: "no description").append('\n')
            append("thread: ").append(thread).append('\n')
            append("fatal: ").append(fatal).append("\n\n")
            append(native.ifBlank { "(no native record)\n" })
            append("\n=== logcat ===\n")
        }

        // Both copies; external storage may be missing.
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(exit.timestamp))
        val fileName = "$PREFIX$stamp$SUFFIX"
        val dirs = listOfNotNull(logs, context.getExternalFilesDir(null))
        for (dir in dirs) {
            runCatching {
                dir.mkdirs()
                File(dir, fileName).writeText(head + logcat)
                for (old in stale(dir.list()?.toList().orEmpty(), KEEP)) {
                    File(dir, old).delete()
                }
            }.onFailure { LauncherLog.log("crash report: could not write to $dir", it) }
        }
        val path = File(dirs.last(), fileName).absolutePath
        LauncherLog.warn("Game crashed: $reason (status ${exit.status}), $fatal, thread $thread; report $fileName")

        val title = "Game crash: $fatal"
        val body = buildString {
            append("**What were you doing?**\n\n\n")
            append("STS2 Dual Screen ").append(version).append('\n')
            append(LauncherLog.deviceSummary()).append('\n')
            append("exit: ").append(reason).append(", status ").append(exit.status).append('\n')
            append("thread: ").append(thread).append("\n\n")
            append("Attach the crash report: Share report in the crash dialog, or $fileName ")
            append("from Android/data/").append(context.packageName).append("/files.\n")
            if (native.isNotBlank()) {
                append("\n```\n").append(native.take(MAX_NATIVE_IN_BODY)).append("\n```\n")
            }
        }

        return Report(
            fileName = fileName,
            path = path,
            fatal = fatal,
            title = title,
            issueUrl = issueUrl(title, body),
            shareText = head + tail(logcat, MAX_SHARE - head.length),
        )
    }

    /** The game's last lines; logcat shows an app its own processes. */
    private fun logcat(pid: Int): String {
        val withBuffers = listOf("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash", "--pid=$pid", "-t", "$LOGCAT_LINES")
        val plain = listOf("logcat", "-d", "-v", "threadtime", "--pid=$pid", "-t", "$LOGCAT_LINES")
        // As upstream's collector: some devices refuse --pid; the app's own uid is all it sees anyway.
        val unfiltered = listOf("logcat", "-d", "-v", "threadtime", "-t", "$LOGCAT_LINES")
        return run(withBuffers) ?: run(plain) ?: run(unfiltered) ?: "(logcat unavailable)\n"
    }

    private fun run(command: List<String>): String? =
        runCatching {
            val p = ProcessBuilder(command).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            if (p.waitFor() != 0 || out.isBlank()) null else out
        }.getOrNull()

    /** The last [max] characters, from a line start. */
    private fun tail(s: String, max: Int): String {
        if (max <= 0) {
            return ""
        }
        if (s.length <= max) {
            return s
        }
        val cut = s.length - max
        val nl = s.indexOf('\n', cut)
        return s.substring(if (nl >= 0) nl + 1 else cut)
    }

    private fun reasonName(reason: Int): String =
        when (reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "exit"
            ApplicationExitInfo.REASON_SIGNALED -> "signal"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
            ApplicationExitInfo.REASON_CRASH -> "Java crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
            ApplicationExitInfo.REASON_ANR -> "not responding"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "start failure"
            else -> "reason $reason"
        }

    private fun appVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull() ?: "?"
}
