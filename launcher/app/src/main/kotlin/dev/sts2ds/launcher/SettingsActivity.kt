// SettingsActivity — the launcher's settings screen.
//
// Laid out like Sts2MobileLauncher's (MIT): a few tabs, each with cards of
// rows (SettingsCard) that commit as they are changed. Rarely needed tuning is
// folded under Advanced.
// Dual-screen settings reach the game through GamePrep, which writes
// dualscreen.json right before each launch, so changes apply on the next launch.

package dev.sts2ds.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import dev.sts2ds.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

class SettingsActivity : Activity() {

    private lateinit var settings: SettingsStore
    private lateinit var game: GameSettingsFile
    private lateinit var tabs: RadioGroup
    private lateinit var left: ViewGroup
    private lateinit var right: ViewGroup
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var shortcutJob: Job? = null

    // The game's settings.save as the open tab found it; empty before the first run.
    private var saved = JSONObject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        Backdrop.apply(this, Backdrop.Scrim.HEAVY)
        settings = SettingsStore(this)
        game = GameSettingsFile(this)
        left = findViewById(R.id.column_left)
        right = findViewById(R.id.column_right)

        findViewById<Button>(R.id.btn_settings_back).setOnClickListener { finish() }
        tabs = findViewById(R.id.tabs)
        tabs.setOnCheckedChangeListener { _, tab -> showTab(tab) }
        tabs.check(R.id.tab_graphics)
    }

    // L1 and R1 step through the tabs; the D-pad, A and B are Android's own.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val step = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1 -> -1
            KeyEvent.KEYCODE_BUTTON_R1 -> 1
            else -> return super.onKeyDown(keyCode, event)
        }

        val current = tabs.indexOfChild(findViewById(tabs.checkedRadioButtonId))
        val next: View = tabs.getChildAt(current + step) ?: return true
        // Focus first: the focused row goes away with its tab.
        next.requestFocusFromTouch()
        tabs.check(next.id)
        return true
    }

    // Down on a column's last row stays there. Android would jump to the
    // nearest lower row, which is in the other column.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
        val column = if (down) focusedColumn() else null
        if (column != null && FocusFinder.getInstance().findNextFocus(column, currentFocus, View.FOCUS_DOWN) == null) {
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    private fun focusedColumn(): ViewGroup? =
        listOf(left, right).firstOrNull { it.hasFocus() }

    private fun showTab(tab: Int) {
        left.removeAllViews()
        right.removeAllViews()
        findViewById<ScrollView>(R.id.settings_scroll).scrollTo(0, 0)

        saved = game.read() ?: JSONObject()
        val note = if (game.exists) R.string.settings_note else R.string.settings_note_missing
        findViewById<TextView>(R.id.txt_settings_note).setText(note)

        when (tab) {
            R.id.tab_graphics -> {
                addDisplay(card(left, R.string.settings_card_display))
                addPerformance(card(right, R.string.settings_card_performance))
            }
            R.id.tab_controls -> {
                addLowerScreen(card(left, R.string.settings_card_lower_screen))
                addInput(card(right, R.string.settings_card_input))
            }
            R.id.tab_multiplayer -> {
                addMultiplayer(card(left, R.string.settings_card_lan))
                addIdentity(card(right, R.string.settings_card_identity))
            }
            R.id.tab_system -> {
                addGame(card(left, R.string.settings_card_game))
                addTroubleshooting(card(right, R.string.settings_card_troubleshooting))
            }
        }
    }

    private fun card(column: ViewGroup, @StringRes title: Int) = SettingsCard(column, title)

    // ── Graphics ───────────────────────────────────────────────────────

    // Most of these are the compat pack's keys in the game's settings.save
    // (GameSettingsFile), written straight there; the renderer and refresh rate
    // are the launcher's own and reach the game through GamePrep.
    private fun addDisplay(card: SettingsCard) {
        lateinit var combat: SettingsRow
        card.choice(
            R.string.settings_render_size, R.string.settings_render_size_hint,
            GameSettingsFile.RENDER_SIZES, GameSettingsFile.renderSize(saved),
            { (w, h) -> if (w > 0) "$w × $h" else getString(R.string.settings_render_size_native) },
        ) { (w, h) ->
            edit("render size → ${w}x$h") { GameSettingsFile.putRenderSize(it, w, h) }
            combat.enabled = w == 0
        }.inGameFile()
        combat = card.choice(
            R.string.settings_combat_size, R.string.settings_combat_size_hint,
            GameSettingsFile.COMBAT_SCALES, GameSettingsFile.combatScale(saved), ::combatSizeName,
        ) { percent -> edit("combat resolution → $percent%") { GameSettingsFile.putCombatScale(it, percent) } }
        // The compat pack scales fights only from the native size.
        combat.enabled = game.exists && GameSettingsFile.renderSize(saved).first == 0

        card.choice(
            R.string.settings_refresh_rate, R.string.settings_refresh_rate_hint,
            REFRESH_NAMES.keys.toList(), settings.refreshRate, { getString(REFRESH_NAMES.getValue(it)) },
        ) { mode -> setRefreshRate(mode) }
        card.choice(
            R.string.settings_fps_limit, R.string.settings_fps_limit_hint,
            GameSettingsFile.FPS_LIMITS, saved.optInt(GameSettingsFile.KEY_FPS_LIMIT, GameSettingsFile.FPS_STANDARD),
            { if (it > 0) "$it" else getString(R.string.settings_fps_limit_none) },
        ) { limit -> edit("fps limit → $limit") { it.put(GameSettingsFile.KEY_FPS_LIMIT, limit) } }.inGameFile()
        card.choice(
            R.string.settings_vsync, R.string.settings_vsync_hint,
            GameSettingsFile.VSYNC_MODES, saved.optString(GameSettingsFile.KEY_VSYNC, GameSettingsFile.DEFAULT_VSYNC),
            { it.replaceFirstChar(Char::uppercase) },
        ) { mode -> edit("vsync → $mode") { it.put(GameSettingsFile.KEY_VSYNC, mode) } }.inGameFile()
        card.choice(
            R.string.settings_msaa, R.string.settings_msaa_hint,
            GameSettingsFile.MSAA_LEVELS, saved.optInt(GameSettingsFile.KEY_MSAA, 0),
            { if (it > 0) "${it}×" else getString(R.string.settings_msaa_off) },
        ) { level -> edit("msaa → $level") { it.put(GameSettingsFile.KEY_MSAA, level) } }.inGameFile()
        // Not a settings.save key: the dual-screen layer thins the emitters.
        card.choice(
            R.string.settings_particles, R.string.settings_particles_hint,
            PARTICLE_AMOUNTS.keys.toList(), settings.particleAmount,
            { PARTICLE_AMOUNTS[it]?.let(::getString) ?: "$it%" },
        ) { percent ->
            settings.particleAmount = percent
            LauncherLog.log("Settings: particles → $percent%")
        }
    }

    private fun combatSizeName(percent: Int): String = when (percent) {
        GameSettingsFile.COMBAT_SCALE_FULL -> getString(R.string.settings_combat_size_full)
        GameSettingsFile.COMBAT_SCALE_RECOMMENDED -> getString(R.string.settings_combat_size_recommended, percent)
        else -> "$percent%"
    }

    private fun setRefreshRate(mode: String) {
        settings.refreshRate = mode
        LauncherLog.log("Settings: refresh rate → $mode")

        // Keep the compat pack's in-game toggle in step, or GamePrep would
        // read the old value back as an in-game change.
        if (game.exists) {
            val high = mode == SettingsStore.REFRESH_HIGH
            edit("in-game high refresh → $high") { it.put(GameSettingsFile.KEY_HIGH_REFRESH, high) }
        }
    }

    private fun addPerformance(card: SettingsCard) {
        lateinit var preload: SettingsRow
        card.switch(R.string.settings_low_level, R.string.settings_low_level_hint, settings.lowLevel) { on ->
            settings.lowLevel = on
            edit("low-level optimizations → $on") { it.put(GameSettingsFile.KEY_LOW_LEVEL, on) }
            preload.enabled = game.exists && !on
        }
        card.choice(
            R.string.settings_runtime, R.string.settings_runtime_hint,
            RUNTIME_NAMES.keys.toList(), settings.runtime, { getString(RUNTIME_NAMES.getValue(it)) },
        ) { runtime ->
            settings.runtime = runtime
            LauncherLog.log("Settings: runtime → ${runtime.id}")
        }
        card.switch(R.string.settings_aot, R.string.settings_aot_hint, settings.aot) { on ->
            settings.aot = on
            LauncherLog.log("Settings: AOT → $on")
        }
        card.switch(
            R.string.settings_opengl, R.string.settings_opengl_hint,
            settings.renderer == SettingsStore.RENDERER_OPENGL,
        ) { on ->
            settings.renderer = if (on) SettingsStore.RENDERER_OPENGL else SettingsStore.RENDERER_VULKAN
            LauncherLog.log("Settings: renderer → ${settings.renderer}")
        }

        card.advanced()
        // No settings.save yet: show the default the first launch applies.
        card.switch(
            R.string.settings_warmups, R.string.settings_warmups_hint,
            !game.exists || GameSettingsFile.warmupsEnabled(saved),
        ) { on -> edit("combat warmups → $on") { GameSettingsFile.setWarmups(it, on) } }.inGameFile()
        card.switch(R.string.settings_combat_code, R.string.settings_combat_code_hint, settings.combatCodeWarmup) { on ->
            settings.combatCodeWarmup = on
            edit("combat code warmup → $on") {
                for ((key, value) in GameSettingsFile.combatCodeKeys(on)) {
                    it.put(key, value)
                }
            }
        }
        preload = card.switch(
            R.string.settings_preload, R.string.settings_preload_hint,
            saved.optBoolean(GameSettingsFile.KEY_PRELOAD, true),
        ) { on -> edit("preload → $on") { it.put(GameSettingsFile.KEY_PRELOAD, on) } }
        // Low-level optimizations preload their own set instead.
        preload.enabled = game.exists && !settings.lowLevel
        card.choice(
            R.string.settings_frame_pacing, R.string.settings_frame_pacing_hint,
            PACING_NAMES.keys.toList(), settings.framePacing, { PACING_NAMES[it]?.let(::getString) ?: it },
        ) { mode ->
            settings.framePacing = mode
            LauncherLog.log("Settings: frame pacing → $mode")
        }
        card.switch(R.string.settings_perf_hint, R.string.settings_perf_hint_hint, settings.perfHint) { on ->
            settings.perfHint = on
            LauncherLog.log("Settings: performance hint → $on")
        }
        card.switch(
            R.string.settings_save_pipelines, R.string.settings_save_pipelines_hint, settings.savePipelinesOften,
        ) { on ->
            settings.savePipelinesOften = on
            LauncherLog.log("Settings: save shader pipelines often → $on")
        }
    }

    // ── Controls ───────────────────────────────────────────────────────

    private fun addLowerScreen(card: SettingsCard) {
        card.switch(R.string.settings_dual_screen, R.string.settings_dual_screen_hint, settings.dualScreen) { on ->
            settings.dualScreen = on
            LauncherLog.log("Settings: dual screen → $on")
        }
        card.choice(
            R.string.settings_default_tab, R.string.settings_default_tab_hint,
            TAB_NAMES.keys.toList(), settings.dualScreenDefaultTab, { TAB_NAMES[it] ?: it },
        ) { settings.dualScreenDefaultTab = it }
        card.switch(R.string.settings_dual_screen_60, R.string.settings_dual_screen_60_hint, settings.dualScreenFps >= 60) { on ->
            settings.dualScreenFps = if (on) 60 else 30
            LauncherLog.log("Settings: lower screen ${settings.dualScreenFps} FPS")
        }

        // Into dualscreen.json (GamePrep), for trying each off on device.
        card.advanced()
        card.switch(R.string.settings_present_thread, R.string.settings_present_thread_hint, settings.presentThread) { on ->
            settings.presentThread = on
            LauncherLog.log("Settings: lower screen present thread → $on")
        }
        card.switch(
            R.string.settings_stagger_captures, R.string.settings_stagger_captures_hint, settings.staggerCaptures,
        ) { on ->
            settings.staggerCaptures = on
            LauncherLog.log("Settings: lower screen staggered captures → $on")
        }
        card.switch(
            R.string.settings_pause_hidden_pages, R.string.settings_pause_hidden_pages_hint, settings.pauseHiddenPages,
        ) { on ->
            settings.pauseHiddenPages = on
            LauncherLog.log("Settings: lower screen pause hidden pages → $on")
        }
    }

    private fun addInput(card: SettingsCard) {
        card.switch(R.string.settings_input_policy, R.string.settings_input_policy_hint, settings.inputPolicy) { on ->
            settings.inputPolicy = on
            LauncherLog.log("Settings: auto touch/controller switching → $on")
        }
        card.switch(
            R.string.settings_swap_face_buttons, R.string.settings_swap_face_buttons_hint, settings.swapFaceButtons,
        ) { on ->
            settings.swapFaceButtons = on
            LauncherLog.log("Settings: swap A/B and X/Y → $on")
        }
    }

    // ── Multiplayer ────────────────────────────────────────────────────

    private fun addMultiplayer(card: SettingsCard) {
        gameSwitch(card, R.string.settings_lan, R.string.settings_lan_hint, MultiplayerSettings.KEY_LAN, true)
        gameSwitch(card, R.string.settings_max_players, R.string.settings_max_players_hint, MultiplayerSettings.KEY_MAX_PLAYERS, true)
        gameSwitch(card, R.string.settings_emoji, R.string.settings_emoji_hint, MultiplayerSettings.KEY_EMOJI_BUTTON, true)
    }

    private fun addIdentity(card: SettingsCard) {
        lateinit var platform: SettingsRow
        val playerId = MultiplayerSettings.playerId(saved)
        card.text(
            R.string.settings_player_id, R.string.settings_player_id_hint, R.string.settings_player_id_help,
            SettingsCard.Input.LINE, playerId,
            { it.ifEmpty { getString(R.string.settings_player_id_auto) } },
        ) { id ->
            edit("multiplayer player ID ${if (id.isEmpty()) "cleared" else "set"}") { MultiplayerSettings.putPlayerId(it, id) }
            platform.enabled = id.isNotEmpty()
        }.inGameFile()
        platform = gameSwitch(
            card, R.string.settings_platform_id, R.string.settings_platform_id_hint, MultiplayerSettings.KEY_PLATFORM_ID, false,
        )
        platform.enabled = playerId.isNotEmpty()
        card.text(
            R.string.settings_lan_mods, R.string.settings_lan_mods_hint, R.string.settings_lan_mods_help,
            SettingsCard.Input.LINES, MultiplayerSettings.mods(saved),
            { lines -> MultiplayerSettings.modNames(lines).size.let { if (it > 0) "$it" else getString(R.string.settings_lan_mods_none) } },
        ) { lines -> edit("multiplayer mod list") { MultiplayerSettings.putMods(it, lines) } }.inGameFile()
    }

    // ── System ─────────────────────────────────────────────────────────

    private fun addGame(card: SettingsCard) {
        // The download reads the branch; the launcher offers it as the next
        // download once it differs from the installed one. Not while a download
        // runs, which has already picked its branch.
        val branch = card.choice(
            R.string.settings_game_branch, R.string.settings_game_branch_hint,
            listOf(SettingsStore.BRANCH_STABLE, SettingsStore.BRANCH_BETA), settings.gameBranch,
            { SettingsStore.branchName(this, it) },
        ) {
            settings.gameBranch = it
            LauncherLog.log("Settings: game branch → $it")
        }
        if (DownloadState.isActive) {
            branch.enabled = false
            branch.hint(R.string.settings_game_branch_busy)
        }

        // One switch for both directions; they were rarely wanted apart.
        card.switch(
            R.string.settings_cloud_sync, R.string.settings_cloud_sync_hint, settings.autoPull && settings.autoPush,
        ) { on ->
            settings.autoPull = on
            settings.autoPush = on
            LauncherLog.log("Settings: cloud sync → $on")
        }
        card.switch(R.string.settings_playtime, R.string.settings_playtime_hint, settings.playtime) { on ->
            settings.playtime = on
            LauncherLog.log("Settings: Steam playtime → $on")
        }
        card.action(R.string.settings_shortcut, R.string.settings_shortcut_hint) { addShortcut() }
    }

    private fun addTroubleshooting(card: SettingsCard) {
        gameSwitch(card, R.string.settings_overlay, R.string.settings_overlay_hint, GameSettingsFile.KEY_OVERLAY, false)
        card.action(R.string.action_logs, R.string.settings_logs_hint) { startActivity(Intent(this, LogActivity::class.java)) }
        card.action(R.string.settings_reset, R.string.settings_reset_hint) { confirmReset() }
    }

    // ── settings.save ──────────────────────────────────────────────────

    /** A switch for [key] in settings.save, on or off by [default] while it is missing. */
    private fun gameSwitch(
        card: SettingsCard, @StringRes title: Int, @StringRes hint: Int, key: String, default: Boolean,
    ): SettingsRow =
        card.switch(title, hint, saved.optBoolean(key, default)) { on -> edit("$key → $on") { it.put(key, on) } }.inGameFile()

    /** Greys the row out until the game has written its settings.save. */
    private fun SettingsRow.inGameFile(): SettingsRow = apply { enabled = game.exists }

    private fun edit(what: String, change: (JSONObject) -> Unit) {
        try {
            game.update { change(it); true }
            LauncherLog.log("Settings: $what")
        } catch (e: Exception) {
            toast(e.message ?: e.javaClass.simpleName)
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    // The game's icon comes from Steam, so this needs the sign-in and a connection.
    private fun addShortcut() {
        if (shortcutJob?.isActive == true) {
            return
        }

        val credentials = TokenStore(this).read()
        if (credentials == null) {
            toast(getString(R.string.settings_shortcut_signed_out))
            return
        }
        if (!Network.isOnline(this)) {
            toast(getString(R.string.settings_shortcut_offline))
            return
        }

        shortcutJob = uiScope.launch {
            try {
                when (HomeShortcut.add(this@SettingsActivity, credentials)) {
                    // The home screen shows its own confirmation.
                    HomeShortcut.Result.REQUESTED -> Unit
                    HomeShortcut.Result.UPDATED -> toast(getString(R.string.settings_shortcut_updated))
                    HomeShortcut.Result.UNSUPPORTED -> toast(getString(R.string.settings_shortcut_unsupported))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LauncherLog.warn("Home shortcut failed: $e")
                val reason = if (e.isSteamAuthExpired()) getString(R.string.settings_shortcut_reauth) else e.message ?: e.javaClass.simpleName
                toast(getString(R.string.settings_shortcut_failed, reason))
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_reset)
            .setMessage(R.string.settings_reset_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_reset) { _, _ ->
                GameReset.clear(this)
                Toast.makeText(this, R.string.settings_reset_done, Toast.LENGTH_LONG).show()
            }
            .show()
    }

    private companion object {
        val PACING_NAMES = linkedMapOf(
            EngineOverrides.PACING_STEADY to R.string.settings_pacing_steady,
            EngineOverrides.PACING_ADAPTIVE to R.string.settings_pacing_adaptive,
            EngineOverrides.PACING_OFF to R.string.settings_pacing_off,
        )
        val RUNTIME_NAMES = linkedMapOf(
            GameRuntime.CORECLR to R.string.settings_runtime_coreclr,
            GameRuntime.MONO to R.string.settings_runtime_mono,
        )
        val REFRESH_NAMES = linkedMapOf(
            SettingsStore.REFRESH_SYSTEM to R.string.settings_refresh_system,
            SettingsStore.REFRESH_60HZ to R.string.settings_refresh_60,
            SettingsStore.REFRESH_HIGH to R.string.settings_refresh_high,
        )
        val PARTICLE_AMOUNTS = linkedMapOf(
            100 to R.string.settings_particles_full,
            50 to R.string.settings_particles_half,
            25 to R.string.settings_particles_low,
        )
        val TAB_NAMES = linkedMapOf(
            "map" to "Map",
            "draw" to "Draw pile",
            "discard" to "Discard pile",
            "exhaust" to "Exhaust pile",
            "deck" to "Deck",
        )
    }
}
