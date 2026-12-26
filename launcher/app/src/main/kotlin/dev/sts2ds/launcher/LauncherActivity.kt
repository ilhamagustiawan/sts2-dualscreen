// LauncherActivity — the app's entry point: sign in, download, launch.
//
// Modelled on SilksongAndroid's LauncherActivity and SetupActivity (MIT,
// https://github.com/jakobkhansen/SilksongAndroid). The page is a guided one:
// one primary button that always does the next step, with a status line, a
// detail line and one progress bar beside it. Rare actions are under More.
// GamePrep stages the game, AotBuild compiles missing images, then Godot starts.
//
// Cloud saves go through SaveSync: a pull before each launch and a push after
// it, both automatic by default. The push is owed from the moment the game
// starts (SettingsStore.pendingPush), not remembered here, because Android may
// well end this process while the game has the memory.
//
// This activity runs in its own ":launcher" process, as Silksong's does:
// Godot ends its process when the game quits, and the launcher should still
// be there afterwards to upload saves.

package dev.sts2ds.launcher

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.View
import android.widget.Button
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.godot.game.GodotApp
import dev.sts2ds.LogLevel
import dev.sts2ds.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

class LauncherActivity : Activity() {

    companion object {
        /** Set by GodotApp when it bounced back here because the game was not ready. */
        const val EXTRA_ERROR = "launch_error"
        private const val REQ_LOGIN = 1001
        private const val REQ_NOTIFICATIONS = 1002

        /** How long to wait for the game's process to go before deciding it is still running. */
        private const val GAME_EXIT_WAIT_MS = 5000L
        private const val GAME_EXIT_POLL_MS = 250L
    }

    /** The one thing the primary button does next. */
    private enum class Stage { SIGN_IN, DOWNLOAD, DOWNLOADING, READY }

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var tokenStore: TokenStore
    private lateinit var settings: SettingsStore
    private lateinit var sync: SaveSync
    private val lowerCover by lazy { LowerCover(this) }
    private var creds: TokenStore.Credentials? = null
    private var cloudJob: Job? = null
    private var launching = false
    private var waitingForGame = false
    private var gameStillRunning = false

    /** A result worth showing until the next action (download finished, failed…). */
    private var notice: String? = null

    /** Focus moves to the primary button only when what it does changes. */
    private var shownStage: Stage? = null
    // Play is owed the focus (on open, on return, on a new stage). It is
    // disabled while a cloud sync runs, so the debt waits until it ends.
    private var focusOwed = true

    private lateinit var txtStatus: TextView
    private lateinit var txtDetail: TextView
    private lateinit var btnPrimary: Button
    private lateinit var barProgress: LoadingBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_launcher)
        tokenStore = TokenStore(this)
        settings = SettingsStore(this)
        sync = SaveSync(this, settings, ::confirmConflictResolution)
        creds = tokenStore.read()
        settings.pinBranch(DepotLocation.installedBranch(this))

        txtStatus = findViewById(R.id.txt_status)
        txtDetail = findViewById(R.id.txt_detail)
        btnPrimary = findViewById(R.id.btn_primary)
        barProgress = findViewById(R.id.bar_progress)

        btnPrimary.setOnClickListener { onPrimaryClicked() }
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.btn_more).setOnClickListener { showMore(it) }

        showLaunchError(intent)

        uiScope.launch { DownloadState.flow.collect { onDownloadState(it) } }
        refreshUi()
    }

    // singleTask: GodotApp bouncing back lands here, not in onCreate.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showLaunchError(intent)
        refreshUi()
    }

    private fun showLaunchError(intent: Intent) {
        intent.getStringExtra(EXTRA_ERROR)?.let {
            LauncherLog.warn("Game did not start: $it")
            notice = getString(R.string.launcher_status_error, it)
            intent.removeExtra(EXTRA_ERROR)
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        // Read here, not once: the setting may change in Settings.
        if (settings.dualScreen) {
            lowerCover.onStart()
        }
    }

    override fun onStop() {
        lowerCover.onStop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        Backdrop.apply(this, Backdrop.Scrim.NONE)
        focusOwed = true
        refreshUi()
        // Owed since the last game started; also retries one that failed or
        // was put off because the game was still running.
        maybeAutoPush()
        collectOfflineProbe()
        collectCrashReport()
    }

    /** After a game crash: the report, and a request to file it on GitHub. */
    private fun collectCrashReport() {
        uiScope.launch {
            if (!waitForGameExit()) return@launch
            val report = withContext(Dispatchers.IO) { GameCrashReport.collect(this@LauncherActivity) }
            if (report != null) {
                showCrashReport(report)
            }
        }
    }

    private fun showCrashReport(report: GameCrashReport.Report) {
        if (isFinishing || isDestroyed) {
            return
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.crash_title)
            .setMessage(getString(R.string.crash_message, report.fatal, report.path))
            .setPositiveButton(R.string.crash_report, null)
            .setNeutralButton(R.string.crash_share, null)
            .setNegativeButton(R.string.crash_close, null)
            .show()

        // Report and Share keep the dialog up: the issue wants the report attached.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { openIssue(report) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { shareReport(report) }
    }

    private fun openIssue(report: GameCrashReport.Report) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(report.issueUrl)))
        } catch (t: Throwable) {
            Toast.makeText(this, getString(R.string.crash_no_browser, GameCrashReport.ISSUE_URL), Toast.LENGTH_LONG).show()
        }
    }

    private fun shareReport(report: GameCrashReport.Report) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, report.title)
            putExtra(Intent.EXTRA_TEXT, report.shareText)
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.crash_share)))
        } catch (t: Throwable) {
            Toast.makeText(this, report.path, Toast.LENGTH_LONG).show()
        }
    }

    /** After a run on the offline compat pack: how far it got, once the game has gone. */
    private fun collectOfflineProbe() {
        if (!OfflineGuard.hasPending(this)) return
        uiScope.launch {
            if (!waitForGameExit()) return@launch
            val verdict = withContext(Dispatchers.IO) { OfflineGuard.collect(this@LauncherActivity) }
            if (verdict != null) LauncherLog.log("Offline compat fallback run: $verdict")
        }
    }

    // ── State ──────────────────────────────────────────────────────────

    private fun stage(): Stage = when {
        DownloadState.isActive -> Stage.DOWNLOADING
        // Another branch chosen in settings: download it before playing.
        DepotLocation.present(this) && !DepotLocation.branchMismatch(this) -> Stage.READY
        creds == null -> Stage.SIGN_IN
        else -> Stage.DOWNLOAD
    }

    private fun refreshUi() {
        val c = creds
        val stage = stage()
        val hasGame = DepotLocation.present(this)
        val switchTo = switchTarget()
        val cloudBusy = cloudJob?.isActive == true
        val busy = cloudBusy || launching

        btnPrimary.text = when (stage) {
            Stage.SIGN_IN -> getString(R.string.action_log_in)
            Stage.DOWNLOAD -> when {
                switchTo != null -> getString(R.string.action_switch_branch, switchTo)
                DepotLocation.interrupted(this) -> getString(R.string.action_resume_download)
                else -> getString(R.string.action_download)
            }
            Stage.DOWNLOADING -> getString(R.string.action_cancel_download)
            Stage.READY -> getString(R.string.action_launch)
        }
        // Disabling a button drops its focus: give it back afterwards.
        if (busy && btnPrimary.isFocused) focusOwed = true
        btnPrimary.isEnabled = !busy

        showBar(busy || stage == Stage.DOWNLOADING)

        txtStatus.text = when {
            // GamePrep's steps are written straight in by launchGame.
            launching -> txtStatus.text
            cloudBusy -> getString(R.string.launcher_status_syncing)
            waitingForGame -> getString(R.string.launcher_status_waiting_game)
            notice != null -> notice
            switchTo != null -> getString(R.string.launcher_status_switch_branch, switchTo)
            hasGame -> installedVersion().ifEmpty { getString(R.string.launcher_installed) }
            c == null -> getString(R.string.launcher_status_need_login)
            DepotLocation.interrupted(this) -> getString(R.string.launcher_status_interrupted)
            else -> getString(R.string.launcher_status_need_download, c.accountName)
        }

        showDetail(stage)
        showDownloadProgress(DownloadState.flow.value)

        if (stage != shownStage) focusOwed = true
        shownStage = stage
        payFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) payFocus()
    }

    // Opened by a tap, the launcher is in touch mode, where a plain
    // requestFocus leaves Play unmarked; requestFocusFromTouch leaves touch
    // mode, but only once the window has focus.
    private fun payFocus() {
        if (!focusOwed || !hasWindowFocus() || !btnPrimary.isEnabled) return
        if (btnPrimary.requestFocusFromTouch()) focusOwed = false
    }

    /** The bar, shown for a new task, starts empty. */
    private fun showBar(shown: Boolean) {
        if (shown && barProgress.visibility != View.VISIBLE) {
            barProgress.reset()
        }
        barProgress.visibility = if (shown) View.VISIBLE else View.INVISIBLE
    }

    /** The second line: the setup step, then how the cloud saves stand. */
    private fun showDetail(stage: Stage) {
        val hasGame = DepotLocation.present(this)
        val detail = when {
            launching || stage == Stage.DOWNLOADING -> ""
            stage == Stage.READY -> saveStatus()
            hasGame -> ""
            else -> getString(R.string.launcher_step, if (stage == Stage.SIGN_IN) 1 else 2)
        }
        val failed = stage == Stage.READY && creds != null && settings.lastSyncError != null
        txtDetail.setTextColor(getColor(if (failed) R.color.warning else R.color.text_muted))
        setDetail(detail)
    }

    private fun setDetail(text: String) {
        txtDetail.text = text
        txtDetail.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    /**
     * Just the views that move while a download runs. Called for every
     * progress update, so it stays clear of the disk checks refreshUi makes.
     */
    private fun showDownloadProgress(dl: DownloadState.State) {
        when (dl) {
            is DownloadState.State.Running -> {
                barProgress.setProgress(dl.fraction)
                txtStatus.text = dl.status ?: getString(R.string.launcher_status_downloading)
                // "42% · 1.2 GB · 12 MB/s · 3 min left"
                val percent = (dl.fraction * 100).toInt()
                setDetail(getString(R.string.launcher_download_detail, percent, downloadDetail(dl.bytes, dl.bytesPerSec, dl.secondsLeft)))
            }
            is DownloadState.State.Preparing -> {
                barProgress.reset()
                txtStatus.text = getString(R.string.launcher_status_preparing, dl.step)
                setDetail("")
            }
            else -> Unit
        }
    }

    /** "Beta" or "Stable" when settings name another branch than the installed one. */
    private fun switchTarget(): String? =
        if (DepotLocation.branchMismatch(this)) SettingsStore.branchName(this, settings.gameBranch) else null

    /** The installed version, marked as the beta when it is one. */
    private fun installedVersion(): String {
        val version = GamePrep.version(this)
        if (version.isEmpty() || DepotLocation.installedBranch(this) != SettingsStore.BRANCH_BETA) return version
        return "$version ${getString(R.string.branch_beta)}"
    }

    /** How the cloud saves stand: "Saves synced 5 minutes ago", or what is wrong. */
    private fun saveStatus(): String {
        if (creds == null) return getString(R.string.launcher_signed_out)
        val error = settings.lastSyncError
        return when {
            gameStillRunning -> getString(R.string.launcher_status_waiting_game)
            error == SaveSync.OFFLINE -> getString(R.string.cloud_failed, getString(R.string.cloud_offline))
            error == SaveSync.AUTH_EXPIRED -> getString(R.string.cloud_failed, getString(R.string.cloud_auth))
            error != null -> getString(R.string.cloud_failed, error)
            settings.pendingPush -> getString(R.string.cloud_pending)
            !settings.autoPull && !settings.autoPush -> getString(R.string.cloud_auto_off)
            settings.lastSyncAt > 0 -> getString(
                R.string.cloud_synced,
                DateUtils.getRelativeTimeSpanString(
                    settings.lastSyncAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
                ).toString().lowercase(),
            )
            else -> getString(R.string.cloud_never)
        }
    }

    // ── More ───────────────────────────────────────────────────────────

    /** The rarely used actions, each listed only when it applies. */
    private fun showMore(anchor: View) {
        val c = creds
        val idle = cloudJob?.isActive != true && !launching && !DownloadState.isActive
        val popup = PopupMenu(this, anchor)
        fun add(label: String, enabled: Boolean, action: () -> Unit) {
            popup.menu.add(label).setEnabled(enabled).setOnMenuItemClickListener {
                action()
                true
            }
        }

        if (c != null) {
            add(getString(R.string.action_sync_now), idle) { runCloudJob { handle(sync.syncNow(c)) } }
            add(getString(R.string.action_copy_saves), idle) { showCopySaves(c) }
        }
        if (c != null && stage() == Stage.READY) {
            add(getString(R.string.action_update), idle) { startDownload() }
        }
        if (LogLevel.LOG_SCREEN) {
            add(getString(R.string.action_logs), true) { startActivity(Intent(this, LogActivity::class.java)) }
        }
        if (c == null) {
            add(getString(R.string.action_log_in), idle) { startLogin() }
        } else {
            add(getString(R.string.action_sign_out, c.accountName), idle) { confirmSignOut() }
        }
        popup.show()
    }

    private fun showCopySaves(c: TokenStore.Credentials) {
        val actions = arrayOf(getString(R.string.action_pull_saves), getString(R.string.action_push_saves))
        AlertDialog.Builder(this)
            .setItems(actions) { _, which ->
                if (which == 0) {
                    runCloudJob { handle(sync.pull(c)) }
                    return@setItems
                }
                runCloudJob { handle(sync.push(c)) }
            }
            .show()
    }

    // ── Primary action ─────────────────────────────────────────────────

    private fun onPrimaryClicked() {
        notice = null
        when (stage()) {
            Stage.SIGN_IN -> startLogin()
            Stage.DOWNLOAD -> startDownload()
            Stage.DOWNLOADING -> DownloadService.cancel(this)
            Stage.READY -> onLaunchClicked()
        }
    }

    // ── Login ──────────────────────────────────────────────────────────

    private fun confirmSignOut() {
        AlertDialog.Builder(this)
            .setMessage(R.string.logout_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.logout_confirm) { _, _ ->
                LauncherLog.log("Logged out")
                tokenStore.clear()
                creds = null
                refreshUi()
            }
            .show()
    }

    private fun startLogin() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, LoginActivity::class.java), REQ_LOGIN)
    }

    /**
     * Steam turned the saved token down. Offers a fresh sign-in; [orElse]
     * runs if the user declines (a launch carries on without syncing).
     */
    private fun promptReauth(orElse: (() -> Unit)? = null) {
        val account = creds?.accountName.orEmpty()
        AlertDialog.Builder(this)
            .setTitle(R.string.auth_expired_title)
            .setMessage(getString(R.string.auth_expired_message, account))
            .setPositiveButton(R.string.auth_sign_in) { _, _ ->
                LauncherLog.warn("Saved Steam sign-in rejected; signing in again")
                tokenStore.clear()
                creds = null
                settings.lastSyncError = null
                refreshUi()
                startLogin()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> orElse?.invoke() }
            .setOnCancelListener { orElse?.invoke() }
            .show()
    }

    @Deprecated("Activity result API is fine for a single request code")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_LOGIN) return
        if (resultCode != RESULT_OK || data == null) {
            LauncherLog.debug("Login cancelled")
            return
        }
        val account = data.getStringExtra(LoginActivity.EXTRA_ACCOUNT)
        val token = data.getStringExtra(LoginActivity.EXTRA_TOKEN)
        if (account.isNullOrEmpty() || token.isNullOrEmpty()) {
            LauncherLog.warn("Login returned without account/token")
            return
        }
        val newCreds = TokenStore.Credentials(account, token)
        tokenStore.write(newCreds)
        creds = newCreds
        LauncherLog.log("Steam credentials saved")
        refreshUi()
    }

    // ── Download ───────────────────────────────────────────────────────

    private fun startDownload() {
        notice = null
        if (creds == null || DownloadState.isActive) return
        if (cloudJob?.isActive == true) {
            LauncherLog.log("Another Steam operation is running — skipping")
            return
        }
        // So the progress notification can show; the download runs either way.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }
        DownloadService.start(this)
        refreshUi()
    }

    private fun onDownloadState(state: DownloadState.State) {
        when (state) {
            DownloadState.State.Done -> {
                notice = getString(R.string.launcher_status_download_done)
                DownloadState.acknowledge()
            }
            DownloadState.State.Cancelled -> {
                notice = getString(R.string.launcher_status_cancelled)
                DownloadState.acknowledge()
            }
            is DownloadState.State.Failed -> {
                notice = getString(R.string.launcher_status_download_failed, state.message)
                DownloadState.acknowledge()
                if (state.authExpired) promptReauth()
            }
            is DownloadState.State.Running, is DownloadState.State.Preparing -> {
                // A full refresh only when the stage flips; otherwise just the bar.
                if (shownStage == Stage.DOWNLOADING) return showDownloadProgress(state)
            }
            DownloadState.State.Idle -> Unit
        }
        refreshUi()
    }

    // ── Cloud saves ────────────────────────────────────────────────────

    /** What the UI owes the user after a sync: the status line covers the rest. */
    private fun handle(outcome: SaveSync.Outcome) {
        if (outcome == SaveSync.Outcome.AUTH_EXPIRED) promptReauth()
    }

    /**
     * After a game session, when Settings → auto-push is on. Waits for the
     * game's process to go first: uploading while the game can still write
     * would send a half-saved set.
     */
    private fun maybeAutoPush() {
        val c = creds ?: return
        if (!settings.pendingPush || !settings.autoPush) return
        if (waitingForGame || launching || cloudJob?.isActive == true || DownloadState.isActive) return
        waitingForGame = true
        refreshUi()
        uiScope.launch {
            val exited = waitForGameExit()
            waitingForGame = false
            gameStillRunning = !exited
            if (!exited) {
                LauncherLog.log("Auto-push: the game is still running; uploading once it closes")
                refreshUi()
                return@launch
            }
            LauncherLog.log("Auto-push: starting (returned from game)")
            runCloudJob { handle(sync.push(c)) }
        }
    }

    private suspend fun waitForGameExit(): Boolean {
        var waited = 0L
        while (isGameProcessAlive()) {
            if (waited >= GAME_EXIT_WAIT_MS) return false
            delay(GAME_EXIT_POLL_MS)
            waited += GAME_EXIT_POLL_MS
        }
        return true
    }

    /** The game runs in the app's main process, named after the package; the launcher is ":launcher". */
    private fun isGameProcessAlive(): Boolean =
        getSystemService(ActivityManager::class.java)?.runningAppProcesses
            ?.any { it.processName == packageName } == true

    /**
     * Conflict resolver, shown only when both this device and the cloud have
     * newer saves (see SyncPlan). The winning side replaces the other for the
     * whole save set, never a per-slot mix. Before a launch the neutral button
     * plays without syncing; otherwise it cancels.
     */
    private suspend fun confirmConflictResolution(conflict: SaveSync.Conflict): SaveSync.Choice =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                fun finish(choice: SaveSync.Choice) {
                    if (cont.isActive) cont.resumeWith(Result.success(choice))
                }
                val files = buildString {
                    for (name in conflict.files.take(8)) append("• ").append(name).append('\n')
                    if (conflict.files.size > 8) {
                        append(getString(R.string.conflict_more, conflict.files.size - 8)).append('\n')
                    }
                }
                val dialog = AlertDialog.Builder(this@LauncherActivity)
                    .setTitle(R.string.conflict_title)
                    .setMessage(
                        getString(
                            R.string.conflict_message,
                            formatSaveTime(conflict.deviceNewest),
                            formatSaveTime(conflict.cloudNewest),
                            files,
                        ),
                    )
                    .setPositiveButton(R.string.conflict_keep_device) { _, _ -> finish(SaveSync.Choice.KEEP_DEVICE) }
                    .setNegativeButton(R.string.conflict_keep_cloud) { _, _ -> finish(SaveSync.Choice.KEEP_CLOUD) }
                    .apply {
                        if (conflict.beforeLaunch) {
                            setNeutralButton(R.string.conflict_play_anyway) { _, _ -> finish(SaveSync.Choice.SKIP) }
                        } else {
                            setNeutralButton(android.R.string.cancel) { _, _ -> finish(SaveSync.Choice.CANCEL) }
                        }
                    }
                    .setOnCancelListener { finish(SaveSync.Choice.CANCEL) }
                    .show()
                cont.invokeOnCancellation { dialog.dismiss() }
            }
        }

    /** "Today 14:02 (3 hours ago)" from unix seconds. */
    private fun formatSaveTime(unix: Long): String {
        if (unix <= 0) return getString(R.string.conflict_unknown_time)
        val millis = unix * 1000L
        val absolute = DateUtils.formatDateTime(
            this, millis,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
        )
        val relative = DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        return "$absolute ($relative)"
    }

    /** One cloud job at a time: overlapping logins on one account trip Steam's guard. */
    private fun runCloudJob(block: suspend () -> Unit) {
        if (cloudJob?.isActive == true || DownloadState.isActive) {
            LauncherLog.log("Another Steam operation is running — skipping")
            return
        }
        notice = null
        gameStillRunning = false
        cloudJob = uiScope.launch {
            try {
                block()
            } finally {
                cloudJob = null
                refreshUi()
            }
        }
        refreshUi()
    }

    // ── Launch ─────────────────────────────────────────────────────────

    private fun onLaunchClicked() {
        val c = creds
        if (c != null && settings.autoPull) {
            runCloudJob {
                when (sync.pull(c, beforeLaunch = true)) {
                    SaveSync.Outcome.CANCELLED -> Unit
                    SaveSync.Outcome.AUTH_EXPIRED -> promptReauth(orElse = ::launchGame)
                    else -> launchGame()
                }
            }
        } else {
            launchGame()
        }
    }

    /** Count only jobs pending this launch. Keep the timer moving during the largest file. */
    private inner class CompilationDisplay {
        private val started = SystemClock.elapsedRealtime()
        private var done = 0
        private var total = 0
        private var ticker: Job? = null
        private var closed = false

        fun update(completed: Int, count: Int) {
            if (closed) return
            done = completed
            total = count
            barProgress.setProgress(done.toFloat() / total)
            render()
            if (ticker == null) {
                ticker = uiScope.launch {
                    while (true) {
                        delay(1000)
                        render()
                    }
                }
            }
        }

        private fun render() {
            val elapsed = DateUtils.formatElapsedTime((SystemClock.elapsedRealtime() - started) / 1000)
            txtStatus.text = getString(R.string.launcher_status_aot, done, total, elapsed)
        }

        fun close() {
            closed = true
            ticker?.cancel()
        }
    }

    private suspend fun prepareAot() {
        val publish = GamePrep.publishDir(this)
        val display = CompilationDisplay()
        try {
            runInterruptible(Dispatchers.IO) {
                if (settings.aot) {
                    AotBuild.ensure(this, publish) { done, total ->
                        runOnUiThread { display.update(done, total) }
                    }
                } else {
                    AotBuild.remove(this, publish)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AotBuild.CleanupFailure) {
            throw e
        } catch (e: Exception) {
            if (!settings.aot) throw e
            LauncherLog.warn("AOT preparation incomplete, Mono may use existing images: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            display.close()
        }
    }

    private fun launchGame() {
        launching = true
        txtStatus.text = getString(R.string.launcher_status_preparing, "Preparing…")
        refreshUi()
        uiScope.launch {
            try {
                val prepared = withContext(Dispatchers.IO) {
                    GamePrep.prepare(this@LauncherActivity, force = false) { step ->
                        runOnUiThread { txtStatus.text = getString(R.string.launcher_status_preparing, step) }
                    }
                }
                // CoreCLR cannot load Mono's images; it compiles as it runs.
                if (prepared.runtime == GameRuntime.MONO) prepareAot()
                val offline = prepared.offlineTuple
                if (offline != null) OfflineGuard.beforeLaunch(this@LauncherActivity, offline)

                txtStatus.text = getString(R.string.launcher_starting_game)
                barProgress.setProgress(1f)
                LauncherLog.log("Starting the game")
                // Owed from now on, and on disk so it outlives this process.
                if (creds != null) settings.pendingPush = true
                startActivity(Intent(this@LauncherActivity, GodotApp::class.java))
            } catch (t: Throwable) {
                LauncherLog.log("Could not prepare the game: ${t.message ?: t.javaClass.simpleName}", t)
                notice = getString(R.string.launcher_status_error, t.message ?: t.javaClass.simpleName)
            } finally {
                launching = false
                refreshUi()
            }
        }
    }
}
