// LauncherActivity — the app's entry point: sign in, download, launch.
//
// Modelled on SilksongAndroid's LauncherActivity and SetupActivity (MIT,
// https://github.com/jakobkhansen/SilksongAndroid). The page is a guided one:
// one primary button that always does the next step, the setup steps under
// the menu until the game is ready, then an info line with the Steam Cloud status.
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
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateUtils
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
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
    private lateinit var txtBranchChip: TextView
    private lateinit var btnPrimary: Button
    private lateinit var barLaunch: LoadingBar
    private lateinit var barStep: LoadingBar
    private lateinit var btnUpdate: Button
    private lateinit var stepAccount: View
    private lateinit var stepGame: View
    private lateinit var groupSteps: View
    private lateinit var groupInfo: View
    private lateinit var txtAccount: TextView
    private lateinit var txtVersion: TextView
    private lateinit var txtCloudStatus: TextView
    private lateinit var groupCloud: View
    private lateinit var btnSync: Button
    private lateinit var spinCloud: ProgressBar
    private lateinit var txtLogTail: TextView

    private val logListener = LauncherLog.Listener { line, _ ->
        runOnUiThread { txtLogTail.text = line }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_launcher)
        tokenStore = TokenStore(this)
        settings = SettingsStore(this)
        sync = SaveSync(this, settings, ::confirmConflictResolution)
        creds = tokenStore.read()
        settings.pinBranch(DepotLocation.installedBranch(this))

        txtStatus = findViewById(R.id.txt_status)
        txtBranchChip = findViewById(R.id.txt_branch_chip)
        btnPrimary = findViewById(R.id.btn_primary)
        barLaunch = findViewById(R.id.bar_launch)
        btnUpdate = findViewById(R.id.btn_update)
        stepAccount = findViewById(R.id.step_account)
        stepGame = findViewById(R.id.step_game)
        barStep = stepGame.findViewById(R.id.step_bar)
        groupSteps = findViewById(R.id.group_steps)
        groupInfo = findViewById(R.id.group_info)
        txtAccount = findViewById(R.id.txt_account)
        txtVersion = findViewById(R.id.txt_version)
        txtCloudStatus = findViewById(R.id.txt_cloud_status)
        btnSync = findViewById(R.id.btn_sync)
        groupCloud = findViewById(R.id.group_cloud)
        spinCloud = findViewById(R.id.spin_cloud)
        txtLogTail = findViewById(R.id.txt_log_tail)

        stepAccount.isFocusable = true
        stepAccount.isClickable = true
        stepAccount.setOnClickListener { onAccountClicked() }
        txtAccount.setOnClickListener { onAccountClicked() }

        btnPrimary.setOnClickListener { onPrimaryClicked() }
        btnUpdate.setOnClickListener { startDownload() }
        btnSync.setOnClickListener { creds?.let { c -> runCloudJob { handle(sync.syncNow(c)) } } }
        btnSync.setOnLongClickListener { onSyncLongClicked(); true }
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        val logsButton = findViewById<Button>(R.id.btn_logs)
        if (LogLevel.LOG_SCREEN) {
            val openLogs = View.OnClickListener { startActivity(Intent(this, LogActivity::class.java)) }
            logsButton.setOnClickListener(openLogs)
            txtLogTail.setOnClickListener(openLogs)
        } else {
            logsButton.visibility = View.GONE
            txtLogTail.visibility = View.GONE
        }

        LauncherLog.addListener(logListener)
        txtLogTail.text = LauncherLog.snapshot().lastOrNull().orEmpty()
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
        LauncherLog.removeListener(logListener)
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
        txtLogTail.text = LauncherLog.snapshot().lastOrNull().orEmpty()
        Backdrop.apply(this, Backdrop.Scrim.LIGHT)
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
        btnPrimary.isEnabled = !busy
        btnPrimary.alpha = if (btnPrimary.isEnabled) 1f else 0.4f

        btnUpdate.visibility = if (hasGame && c != null && stage != Stage.DOWNLOADING) View.VISIBLE else View.GONE
        btnUpdate.isEnabled = !busy

        val dl = DownloadState.flow.value
        // The download's bar in its step; the launch's under the status line.
        showBar(barStep, stage == Stage.DOWNLOADING)
        showBar(barLaunch, launching)

        txtStatus.text = when {
            // GamePrep's steps are written straight in by launchGame.
            launching -> txtStatus.text
            cloudBusy -> getString(R.string.launcher_status_syncing)
            waitingForGame -> getString(R.string.launcher_status_waiting_game)
            notice != null -> notice
            switchTo != null -> getString(R.string.launcher_status_switch_branch, switchTo)
            hasGame -> installedVersion().let {
                if (it.isEmpty()) getString(R.string.launcher_status_ready_unknown)
                else getString(R.string.launcher_status_ready, it)
            }
            c == null -> getString(R.string.launcher_status_need_login)
            DepotLocation.interrupted(this) -> getString(R.string.launcher_status_interrupted)
            else -> getString(R.string.launcher_status_need_download, c.accountName)
        }

        // Setup steps until the game is ready; then the info line.
        val ready = stage == Stage.READY
        groupSteps.visibility = if (ready) View.GONE else View.VISIBLE
        groupInfo.visibility = if (ready && !launching) View.VISIBLE else View.GONE
        txtAccount.text = c?.accountName ?: getString(R.string.step_account_todo)
        txtVersion.text = GamePrep.version(this)
        val beta = DepotLocation.installedBranch(this) == SettingsStore.BRANCH_BETA
        txtBranchChip.visibility = if (beta) View.VISIBLE else View.GONE

        showSteps(stage)
        showDownloadProgress(dl)
        showCloud(c, cloudBusy)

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

    /** A bar shown for a new task starts empty. */
    private fun showBar(bar: LoadingBar, shown: Boolean) {
        if (shown && bar.visibility != View.VISIBLE) {
            bar.reset()
        }
        bar.visibility = if (shown) View.VISIBLE else View.GONE
    }

    /**
     * Just the views that move while a download runs. Called for every
     * progress update, so it stays clear of the disk checks refreshUi makes.
     */
    private fun showDownloadProgress(dl: DownloadState.State) {
        val title = stepGame.findViewById<TextView>(R.id.step_title)
        val detail = stepGame.findViewById<TextView>(R.id.step_detail)
        when (dl) {
            is DownloadState.State.Running -> {
                // "Game files 42%", the share in gold; size, speed and time under the bar.
                val percent = "%.0f%%".format(dl.fraction * 100)
                val gold = ForegroundColorSpan(getColor(R.color.menu_selected))
                title.text = SpannableStringBuilder(getString(R.string.step_game_title))
                    .append("  ")
                    .append(percent, gold, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                barStep.setProgress(dl.fraction)
                detail.text = downloadDetail(dl.bytes, dl.bytesPerSec, dl.secondsLeft)
                txtStatus.text = dl.status ?: getString(R.string.launcher_status_downloading)
            }
            is DownloadState.State.Preparing -> {
                title.text = getString(R.string.step_game_title)
                barStep.reset()
                txtStatus.text = getString(R.string.launcher_status_preparing, dl.step)
                detail.text = getString(R.string.step_game_preparing)
            }
            else -> Unit
        }
    }

    private fun showSteps(stage: Stage) {
        val c = creds
        showStep(
            stepAccount, 1, getString(R.string.step_account_title),
            if (c != null) getString(R.string.step_account_done, c.accountName) else getString(R.string.step_account_todo),
            done = c != null, current = stage == Stage.SIGN_IN,
        )
        val hasGame = DepotLocation.present(this)
        val switchTo = switchTarget()
        showStep(
            stepGame, 2, getString(R.string.step_game_title),
            when {
                hasGame && switchTo != null -> getString(R.string.step_game_switch, switchTo)
                hasGame -> installedVersion().let {
                    if (it.isEmpty()) getString(R.string.step_game_done_unknown) else getString(R.string.step_game_done, it)
                }
                DepotLocation.interrupted(this) -> getString(R.string.step_game_interrupted)
                else -> getString(R.string.step_game_todo)
            },
            done = hasGame && switchTo == null && stage != Stage.DOWNLOADING,
            current = stage == Stage.DOWNLOAD || stage == Stage.DOWNLOADING,
        )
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

    private fun showStep(row: View, number: Int, title: String, detail: String, done: Boolean, current: Boolean) {
        val badge: TextView = row.findViewById(R.id.step_badge)
        badge.text = if (done) "✓" else number.toString()
        // The current badge is gold, so its number goes dark.
        badge.setTextColor(getColor(if (current && !done) R.color.text_on_control else R.color.text_primary))
        badge.setBackgroundResource(
            when {
                done -> R.drawable.bg_step_done
                current -> R.drawable.bg_step_current
                else -> R.drawable.bg_step_todo
            },
        )
        row.findViewById<TextView>(R.id.step_title).apply {
            text = title
            setTextColor(getColor(if (done || current) R.color.text_primary else R.color.text_dim))
        }
        row.findViewById<TextView>(R.id.step_detail).text = detail
    }

    private fun showCloud(c: TokenStore.Credentials?, cloudBusy: Boolean) {
        if (c == null) {
            groupCloud.visibility = View.GONE
            return
        }
        groupCloud.visibility = View.VISIBLE
        spinCloud.visibility = if (cloudBusy) View.VISIBLE else View.GONE
        val enabled = !cloudBusy && !launching && !DownloadState.isActive
        btnSync.isEnabled = enabled

        val auto = getString(
            when {
                settings.autoPull && settings.autoPush -> R.string.cloud_auto_on
                settings.autoPull -> R.string.cloud_auto_pull_only
                settings.autoPush -> R.string.cloud_auto_push_only
                else -> R.string.cloud_auto_off
            },
        )
        val error = settings.lastSyncError
        val state = when {
            cloudBusy -> getString(R.string.cloud_syncing)
            gameStillRunning || waitingForGame -> getString(R.string.launcher_status_waiting_game)
            error == SaveSync.OFFLINE -> getString(R.string.cloud_failed, getString(R.string.cloud_offline))
            error == SaveSync.AUTH_EXPIRED -> getString(R.string.cloud_failed, getString(R.string.cloud_auth))
            error != null -> getString(R.string.cloud_failed, error)
            settings.pendingPush -> getString(R.string.cloud_pending)
            settings.lastSyncAt > 0 -> getString(
                R.string.cloud_synced,
                DateUtils.getRelativeTimeSpanString(
                    settings.lastSyncAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
                ).toString().lowercase(),
            )
            else -> getString(R.string.cloud_never)
        }
        txtCloudStatus.text = getString(R.string.cloud_status, auto, state)
    }

    // One-way copies, kept off the info line: a long press on Sync.
    private fun onSyncLongClicked() {
        val c = creds ?: return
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

    private fun onAccountClicked() {
        if (creds == null) {
            startLogin()
            return
        }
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

    /** The launcher owns the timer. Compiler events arrive from the IO dispatcher. */
    private inner class CompilationDisplay {
        private val timings = getSharedPreferences("llvm_timings", MODE_PRIVATE)
        private val started = SystemClock.elapsedRealtime()
        private var stepStarted = started
        private var current: AotProgress? = null
        private var ticker: Job? = null
        private var closed = false

        fun update(event: AotProgress) {
            if (closed) return
            val now = SystemClock.elapsedRealtime()
            val previous = current
            if (previous is AotProgress.Llvm && event is AotProgress.Llvm) record(previous, now)
            if ((event is AotProgress.Llvm && previous !is AotProgress.Llvm) || event == AotProgress.Fallback) {
                barLaunch.reset()
            }
            stepStarted = now
            current = event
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
            val now = SystemClock.elapsedRealtime()
            val elapsed = DateUtils.formatElapsedTime((now - started) / 1000)
            txtStatus.text = when (val event = current) {
                is AotProgress.Libraries -> {
                    barLaunch.setProgress(event.done.toFloat() / event.total)
                    getString(R.string.launcher_status_aot, event.done, event.total, elapsed)
                }
                is AotProgress.Llvm -> {
                    val estimate = event.estimate((now - stepStarted) / 1000) { timings.getLong(it.name, 0) }
                    barLaunch.setProgress(estimate.fraction)
                    val remaining = estimate.secondsLeft
                    val eta = when {
                        remaining == null -> getString(R.string.llvm_longer)
                        remaining < 60 -> getString(R.string.llvm_under_minute)
                        else -> getString(R.string.llvm_remaining, (remaining + 59) / 60)
                    }
                    val action = when (event) {
                        AotProgress.Llvm.BITCODE -> R.string.llvm_bitcode
                        AotProgress.Llvm.OPTIMIZE -> R.string.llvm_optimize
                        AotProgress.Llvm.ARM64 -> R.string.llvm_arm64
                        AotProgress.Llvm.LINK -> R.string.llvm_link
                    }
                    getString(R.string.launcher_status_llvm, event.ordinal + 1, AotProgress.Llvm.entries.size,
                        getString(action), elapsed, eta)
                }
                AotProgress.Fallback -> getString(R.string.llvm_fallback, elapsed)
                null -> return
            }
        }

        private fun record(step: AotProgress.Llvm, now: Long) {
            val seconds = ((now - stepStarted + 500) / 1000).coerceAtLeast(1)
            timings.edit().putLong(step.name, seconds).apply()
        }

        fun finished() {
            if (current == AotProgress.Llvm.LINK) record(AotProgress.Llvm.LINK, SystemClock.elapsedRealtime())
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
                    AotBuild.ensure(this, publish) { event ->
                        runOnUiThread { display.update(event) }
                    }
                } else {
                    AotBuild.remove(this, publish)
                }
            }
            display.finished()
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
                prepareAot()
                val offline = prepared.offlineTuple
                if (offline != null) OfflineGuard.beforeLaunch(this@LauncherActivity, offline)

                txtStatus.text = getString(R.string.launcher_starting_game)
                barLaunch.setProgress(1f)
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
