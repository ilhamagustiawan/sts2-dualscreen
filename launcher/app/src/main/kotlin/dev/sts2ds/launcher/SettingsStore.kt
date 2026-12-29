// SettingsStore — the launcher's settings, in one SharedPreferences file.
//
// Adapted from SilksongAndroid's SettingsStore (MIT). The launcher process
// and the game process share package data, but the game reads none of these
// directly: GamePrep writes what the game needs (dualscreen.json) right
// before each launch.

package dev.sts2ds.launcher

import android.content.Context
import android.content.SharedPreferences

class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Download newer cloud saves right before the game starts. */
    var autoPull: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PULL, true)
        set(value) { prefs.edit().putBoolean(KEY_AUTO_PULL, value).apply() }

    /** Upload changed saves when you come back from the game. */
    var autoPush: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PUSH, true)
        set(value) { prefs.edit().putBoolean(KEY_AUTO_PUSH, value).apply() }

    /**
     * Saves on this device have not reached the cloud yet: set as the game
     * starts, cleared by a push. On disk rather than in the activity because
     * Android may kill the launcher's process while the game runs.
     */
    var pendingPush: Boolean
        get() = prefs.getBoolean(KEY_PENDING_PUSH, false)
        set(value) { prefs.edit().putBoolean(KEY_PENDING_PUSH, value).apply() }

    /** Count hours on Steam while the game is on screen (PlaytimeService). */
    var playtime: Boolean
        get() = prefs.getBoolean(KEY_PLAYTIME, true)
        set(value) { prefs.edit().putBoolean(KEY_PLAYTIME, value).apply() }

    // Created by the launcher service on the main thread. Sharing a login ID
    // across installations can evict another handheld before we see its game.
    val playtimeLoginId: Int
        get() {
            val saved = prefs.getInt(KEY_PLAYTIME_LOGIN_ID, 0)
            if (saved != 0) return saved
            val id = kotlin.random.Random.nextInt(1, Int.MAX_VALUE)
            prefs.edit().putInt(KEY_PLAYTIME_LOGIN_ID, id).apply()
            return id
        }

    /** When saves last finished syncing, in epoch millis; 0 if never. */
    var lastSyncAt: Long
        get() = prefs.getLong(KEY_LAST_SYNC_AT, 0L)
        set(value) { prefs.edit().putLong(KEY_LAST_SYNC_AT, value).apply() }

    /** Why the last sync failed, or null when it did not. */
    var lastSyncError: String?
        get() = prefs.getString(KEY_LAST_SYNC_ERROR, null)
        set(value) { prefs.edit().putString(KEY_LAST_SYNC_ERROR, value).apply() }

    /** Map and deck on the second screen. Does nothing on a single-screen device. */
    var dualScreen: Boolean
        get() = prefs.getBoolean(KEY_DUAL_SCREEN, true)
        set(value) { prefs.edit().putBoolean(KEY_DUAL_SCREEN, value).apply() }

    /** Bottom-screen refresh cap: 30 saves battery, 60 is smoother. */
    var dualScreenFps: Int
        get() = prefs.getInt(KEY_DUAL_SCREEN_FPS, 30)
        set(value) { prefs.edit().putInt(KEY_DUAL_SCREEN_FPS, value).apply() }

    /** Tab the bottom screen opens on: map, draw, discard, exhaust or deck. */
    var dualScreenDefaultTab: String
        get() = prefs.getString(KEY_DUAL_SCREEN_TAB, "map") ?: "map"
        set(value) { prefs.edit().putString(KEY_DUAL_SCREEN_TAB, value).apply() }

    /**
     * The Steam branch the game is downloaded from: [BRANCH_STABLE] or
     * [BRANCH_BETA], Beta by default. A change takes effect with the next
     * download, which only fetches the files that differ.
     */
    var gameBranch: String
        get() = prefs.getString(KEY_GAME_BRANCH, BRANCH_BETA) ?: BRANCH_BETA
        set(value) { prefs.edit().putString(KEY_GAME_BRANCH, value).apply() }

    /**
     * Saves [initialBranch] for [installed] unless a branch was chosen, so an
     * install from before Beta became the default stays on its branch.
     */
    fun pinBranch(installed: String?) {
        if (prefs.contains(KEY_GAME_BRANCH)) {
            return
        }
        gameBranch = initialBranch(installed)
    }

    /**
     * Percent of each particle emitter's particles the game draws: 100, 50 or
     * 25. A quarter by default; the effects still read at a quarter of the fill.
     */
    var particleAmount: Int
        get() = prefs.getInt(KEY_PARTICLE_AMOUNT, 25)
        set(value) { prefs.edit().putInt(KEY_PARTICLE_AMOUNT, value).apply() }

    /**
     * "opengl" for the engine's Compatibility renderer, or "vulkan". OpenGL by
     * default, as in Sts2MobileLauncher: its shader precompile needs it.
     */
    var renderer: String
        get() = prefs.getString(KEY_RENDERER, RENDERER_OPENGL) ?: RENDERER_OPENGL
        set(value) { prefs.edit().putString(KEY_RENDERER, value).apply() }

    /**
     * Top-screen refresh rate while the game runs: "system", "60hz" or "high".
     * The performance defaults set it with the FPS cap (GameSettingsFile): the
     * highest with 120, else 60 Hz, as a 120 Hz panel showing 60 fps without
     * vsync paces frames unevenly.
     */
    var refreshRate: String
        get() = prefs.getString(KEY_REFRESH_RATE, REFRESH_60HZ) ?: REFRESH_60HZ
        set(value) { prefs.edit().putString(KEY_REFRESH_RATE, value).apply() }

    /**
     * The one-time performance defaults have gone into settings.save. The key
     * is versioned: a new preset gets a new key and so applies once more.
     */
    var perfDefaultsApplied: Boolean
        get() = prefs.getBoolean(KEY_PERF_DEFAULTS, false)
        set(value) { prefs.edit().putBoolean(KEY_PERF_DEFAULTS, value).commit() }

    /**
     * Have the compat pack JIT-compile the combat code while the game loads
     * (GameSettingsFile.KEY_COMBAT_CODE_WARMUP). On by default: it only
     * prepares methods, so it costs a little load time and no fight stutters
     * on its first attack's code. Written into settings.save every launch.
     */
    var combatCodeWarmup: Boolean
        get() = prefs.getBoolean(KEY_COMBAT_CODE_WARMUP, true)
        set(value) { prefs.edit().putBoolean(KEY_COMBAT_CODE_WARMUP, value).apply() }

    /**
     * Sts2MobileLauncher's "low-level optimization" (GameSettingsFile.KEY_LOW_LEVEL)
     * and its parallel garbage collector ([MonoGc]). On by default, as there.
     */
    var lowLevel: Boolean
        get() = prefs.getBoolean(KEY_LOW_LEVEL, true)
        set(value) { prefs.edit().putBoolean(KEY_LOW_LEVEL, value).apply() }

    /**
     * Tell Android how long each game frame's work takes against a one-frame
     * target (ADPF, Android 13+), so CPU clocks rise as a burst of work
     * starts. On by default; does nothing on devices without it.
     */
    var perfHint: Boolean
        get() = prefs.getBoolean(KEY_PERF_HINT, true)
        set(value) { prefs.edit().putBoolean(KEY_PERF_HINT, value).apply() }

    /**
     * The .NET runtime the game's code runs on: CoreCLR by default, as in
     * Sts2MobileLauncher. GamePrep falls back to Mono for a game version whose
     * compat pack does not support it.
     */
    var runtime: GameRuntime
        get() = GameRuntime.of(prefs.getString(KEY_RUNTIME, null)) ?: GameRuntime.CORECLR
        set(value) { prefs.edit().putString(KEY_RUNTIME, value.id).apply() }

    /**
     * Compile the game's code to native code on the device before launch
     * (AotBuild); off deletes the images and leaves it all to the JIT. On by
     * default. Mono only: CoreCLR cannot load the images.
     */
    var aot: Boolean
        get() = prefs.getBoolean(KEY_AOT, true)
        set(value) { prefs.edit().putBoolean(KEY_AOT, value).apply() }

    /**
     * Save the engine's Vulkan pipeline cache every 256 KB of growth instead
     * of every 3 MB or at a clean exit (EngineOverrides), so effects compiled
     * in one session are not compiled again in the next. On by default.
     */
    var savePipelinesOften: Boolean
        get() = prefs.getBoolean(KEY_SAVE_PIPELINES, true)
        set(value) { prefs.edit().putBoolean(KEY_SAVE_PIPELINES, value).apply() }

    /**
     * Swappy frame pacing: EngineOverrides.PACING_STEADY (the engine's own,
     * one frame per refresh), PACING_ADAPTIVE (may halve the rate after slow
     * frames) or PACING_OFF (plain vsync). Steady by default, as before.
     */
    var framePacing: String
        get() = prefs.getString(KEY_FRAME_PACING, EngineOverrides.PACING_STEADY) ?: EngineOverrides.PACING_STEADY
        set(value) { prefs.edit().putString(KEY_FRAME_PACING, value).apply() }

    /**
     * The lower screen's capture switches, written into dualscreen.json (a
     * key in files/dualscreen_overrides.json still wins). All on by default,
     * as in the game side's DsConfig; each is here to rule it out on device.
     *
     * [presentThread]: libsts2ds compares, composes and posts frames on its
     * own thread, not in the game's frame.
     */
    var presentThread: Boolean
        get() = prefs.getBoolean(KEY_PRESENT_THREAD, true)
        set(value) { prefs.edit().putBoolean(KEY_PRESENT_THREAD, value).apply() }

    /** At most one lower-screen part renders, and one is copied out, per game frame. */
    var staggerCaptures: Boolean
        get() = prefs.getBoolean(KEY_STAGGER_CAPTURES, true)
        set(value) { prefs.edit().putBoolean(KEY_STAGGER_CAPTURES, value).apply() }

    /** Lower-screen pages not shown don't process (the map's pulsing rooms, the piles' tweens). */
    var pauseHiddenPages: Boolean
        get() = prefs.getBoolean(KEY_PAUSE_HIDDEN_PAGES, true)
        set(value) { prefs.edit().putBoolean(KEY_PAUSE_HIDDEN_PAGES, value).apply() }

    /**
     * Register the input-source plugin (GodotInputSourceHost), which turns on
     * the compat pack's automatic touch/controller switching on the top
     * screen. On by default, as in Sts2MobileLauncher; here to rule it out.
     */
    var inputPolicy: Boolean
        get() = prefs.getBoolean(KEY_INPUT_POLICY, true)
        set(value) { prefs.edit().putBoolean(KEY_INPUT_POLICY, value).apply() }

    /**
     * Swap A with B and X with Y in the game (FaceButtons), for handhelds whose
     * labels don't match the button the game acts on. Off by default.
     */
    var swapFaceButtons: Boolean
        get() = prefs.getBoolean(KEY_SWAP_FACE_BUTTONS, false)
        set(value) { prefs.edit().putBoolean(KEY_SWAP_FACE_BUTTONS, value).apply() }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val RENDERER_VULKAN = "vulkan"
        const val RENDERER_OPENGL = "opengl"
        const val REFRESH_SYSTEM = "system"
        const val REFRESH_60HZ = "60hz"
        const val REFRESH_HIGH = "high"
        const val BRANCH_STABLE = "public"
        const val BRANCH_BETA = "public-beta"

        /** The branch to start on: the installed one, else Beta. */
        fun initialBranch(installed: String?): String = installed ?: BRANCH_BETA

        /** "Stable" or "Beta", for [gameBranch]. */
        fun branchName(context: Context, branch: String): String =
            context.getString(if (branch == BRANCH_BETA) dev.sts2ds.R.string.branch_beta else dev.sts2ds.R.string.branch_stable)

        private const val PREFS_NAME = "sts2ds_launcher_settings_v1"
        private const val KEY_RENDERER = "renderer"
        private const val KEY_GAME_BRANCH = "game_branch"
        private const val KEY_PARTICLE_AMOUNT = "particle_amount"
        private const val KEY_REFRESH_RATE = "refresh_rate"
        private const val KEY_PERF_DEFAULTS = "perf_defaults_v5"
        private const val KEY_COMBAT_CODE_WARMUP = "combat_code_warmup"
        private const val KEY_LOW_LEVEL = "low_level_optimization"
        private const val KEY_PERF_HINT = "perf_hint"
        private const val KEY_RUNTIME = "game_runtime"
        private const val KEY_AOT = "aot"
        private const val KEY_SAVE_PIPELINES = "save_pipelines_often"
        private const val KEY_FRAME_PACING = "frame_pacing"
        private const val KEY_PRESENT_THREAD = "present_thread"
        private const val KEY_INPUT_POLICY = "input_policy"
        private const val KEY_SWAP_FACE_BUTTONS = "swap_face_buttons"
        private const val KEY_STAGGER_CAPTURES = "stagger_captures"
        private const val KEY_PAUSE_HIDDEN_PAGES = "pause_hidden_pages"
        private const val KEY_AUTO_PULL = "auto_pull_before_launch"
        private const val KEY_AUTO_PUSH = "auto_push_after_play"
        private const val KEY_PLAYTIME_LOGIN_ID = "steam_playtime_login_id"
        private const val KEY_PLAYTIME = "steam_playtime"
        private const val KEY_DUAL_SCREEN = "dual_screen"
        private const val KEY_DUAL_SCREEN_FPS = "dual_screen_fps"
        private const val KEY_DUAL_SCREEN_TAB = "dual_screen_default_tab"
        private const val KEY_PENDING_PUSH = "pending_push"
        private const val KEY_LAST_SYNC_AT = "last_sync_at"
        private const val KEY_LAST_SYNC_ERROR = "last_sync_error"
    }
}
