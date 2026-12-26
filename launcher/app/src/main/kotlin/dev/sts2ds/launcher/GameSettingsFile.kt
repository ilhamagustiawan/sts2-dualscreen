// GameSettingsFile — the performance keys in the game's own settings.save.
//
// The compat pack (Sts2MobileLauncher's, shipped in the runtime) reads its
// Android options from the account's settings.save next to the game's own
// settings: asset preloading, combat warmups, render size.
// Its patches that need no option (VFX pooling, the asset-loading frame
// budget) run regardless. Key names and defaults are Sts2MobileLauncher's
// ExtraSettingsRepository (MIT). The Balanced preset is ours,
// built from those keys and two of the game's own (fps_limit, skip_intro_logo).
//
// The game writes the file on its first run. It is never created here: a file
// the game did not write could be refused as corrupt. Until it exists the
// compat pack uses its own defaults, and ours apply from the next launch.

package dev.sts2ds.launcher

import android.content.Context
import org.json.JSONObject
import java.io.File

class GameSettingsFile(val file: File) {

    constructor(context: Context) : this(File(GamePrep.saveRoot(context), FILE_NAME))

    val exists: Boolean get() = file.isFile

    fun read(): JSONObject? = try {
        if (exists) JSONObject(file.readText()) else null
    } catch (e: Exception) {
        LauncherLog.warn("settings.save unreadable: ${e.message}")
        null
    }

    /** Applies [change] and writes the file if it exists and anything changed. */
    fun update(change: (JSONObject) -> Boolean): Boolean {
        val json = read() ?: return false
        if (!change(json)) return false
        write(json)
        return true
    }

    fun write(json: JSONObject) {
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(json.toString(2))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw java.io.IOException("could not replace ${file.name}")
        }
    }

    companion object {
        const val FILE_NAME = "settings.save"

        const val KEY_MSAA = "msaa"
        const val KEY_VSYNC = "vsync"
        const val DEFAULT_VSYNC = "off"
        const val KEY_RENDER_SIZE = "fullscreen_render_size"

        /**
         * The compat pack's lower render resolution during fights, as a percent
         * of the screen's. It does nothing unless [KEY_RENDER_SIZE] is native.
         */
        private const val KEY_COMBAT_SCALE_ON = "android_combat_render_scale_enabled"
        private const val KEY_COMBAT_SCALE = "android_combat_render_scale_percent"
        const val COMBAT_SCALE_FULL = 100
        const val COMBAT_SCALE_RECOMMENDED = 80
        private const val COMBAT_SCALE_MIN = 50

        const val KEY_SHADER_COMPAT = "shader_compatibility_mode"
        const val KEY_PRELOAD = "preload_enabled"
        const val KEY_OVERLAY = "android_performance_overlay_enabled"
        const val KEY_HIGH_REFRESH = "android_high_refresh_rate_enabled"

        /** The game's own: Engine.MaxFps, and whether the MegaCrit logo plays at start. */
        const val KEY_FPS_LIMIT = "fps_limit"
        const val KEY_SKIP_INTRO = "skip_intro_logo"

        /**
         * The compat pack's combat animation warmup steps each creature's
         * Spine clips as a fight loads; its hit-effect warmup plays each
         * room's hits once. Fights still crash with them on (a native fault,
         * then Mono's exit prints "Unreferenced static string" lines), as
         * Sts2MobileLauncher issue 109 reports, so both are forced off every launch.
         * Unproven as the cause: the same abort (a destroyed mutex locked by a
         * finalizer) was seen with both off.
         *
         * The render warmup, which draws copies of effects at startup, is off
         * as in Sts2MobileLauncher: the OpenGL shader precompile covers it.
         *
         * The compat pack's shader compatibility mode swaps some effects to
         * cheaper mobile shaders: a GPU saving, not a rendering fix, and the
         * Thor's GPU has room to spare. The swap broke the Scrying event's
         * reveal, so it is forced off as well (the compat pack's own in-game
         * switch can still turn it on until the next launch).
         */
        const val KEY_RENDER_WARMUP = "preload_render_warmup_enabled"
        const val KEY_SHADER_MODE = "preload_shader_mode"
        const val KEY_ANIMATION_WARMUP = "preload_combat_animation_warmup_mode"
        const val KEY_HIT_EFFECT_WARMUP = "preload_combat_hit_effect_warmup_enabled"
        private val FORCED_OFF: Map<String, Any> = linkedMapOf(
            KEY_ANIMATION_WARMUP to "off",
            KEY_HIT_EFFECT_WARMUP to false,
            KEY_RENDER_WARMUP to false,
            KEY_SHADER_COMPAT to false,
        )

        /**
         * The compat pack's combat code warmup: while the game loads it runs
         * the JIT over the attack, damage, hook and VFX code a fight uses
         * (PrepareMethod), so the first card played does not compile it on
         * the main thread. Code only, no scenes or animation: unrelated to
         * [KEY_ANIMATION_WARMUP]. Set from the launcher's switch every launch.
         */
        const val KEY_COMBAT_CODE_WARMUP = "preload_combat_code_enabled"

        /**
         * Sts2MobileLauncher's "low-level optimization", on there by default.
         * Compat packs that know it swap most preload keys below for a fixed
         * set: shared assets and combat effects cached at startup, each
         * room's visuals warmed in its transition, a learned list of code to
         * compile, faster card, hand and text paths. Older packs ignore it.
         * Set from the launcher's switch every launch.
         *
         * Its parts: [KEY_OPTIMIZE_COMBAT_CODE] follows [KEY_COMBAT_CODE_WARMUP],
         * [KEY_OPTIMIZE_VFX] the warmups; the GLES one does nothing on Vulkan.
         */
        const val KEY_LOW_LEVEL = "android_low_level_optimization_enabled"
        const val KEY_OPTIMIZE_COMBAT_CODE = "android_optimization_combat_code_enabled"
        const val KEY_OPTIMIZE_VFX = "android_optimization_vfx_enabled"

        /**
         * When the compat pack shows help tips: "immediate", "long_press" or
         * "hidden". Applies to the controller too, which it counts as touch.
         */
        private const val KEY_TOOLTIPS = "mobile_tooltip_mode"
        private const val TOOLTIPS_IMMEDIATE = "immediate"

        /** Always present; filled in only where missing so in-game changes stay. */
        private val BASE_DEFAULTS: Map<String, Any> = linkedMapOf(
            KEY_PRELOAD to true,
            KEY_VSYNC to DEFAULT_VSYNC,
            "preload_startup_common_enabled" to true,
            "preload_startup_main_menu_enabled" to true,
            "preload_runtime_enabled" to true,
            "preload_protect_warm_cache_enabled" to true,
            "preload_learned_assets_enabled" to true,
            "preload_menu_hotspots_enabled" to false,
            "preload_vfx_tree_warmup_scope" to "safe",
            "preload_vfx_tree_warmup_frames" to 3,
            "preload_combat_animation_warmup_frames" to 1,
            "android_optimization_gles_enabled" to true,
            "android_optimization_learning_enabled" to true,
            KEY_OVERLAY to false,
            KEY_TOOLTIPS to TOOLTIPS_IMMEDIATE,
        )

        /**
         * Part of Sts2MobileLauncher's "aggressive" preload profile: every room
         * warms its VFX behind a mask as it loads, so the first attack of a
         * fight does not hitch. Off there by default; on here, where the
         * device has the memory for it. Three parts stay off: the animation
         * and hit-effect warmups ([FORCED_OFF]) and the bulk gameplay warm
         * cache, which loads every gameplay asset while the game starts.
         */
        val WARMUPS_ON: Map<String, Any> = linkedMapOf(
            KEY_ANIMATION_WARMUP to "off",
            KEY_HIT_EFFECT_WARMUP to false,
            "preload_vfx_tree_warmup_enabled" to true,
            KEY_RENDER_WARMUP to false,
            KEY_SHADER_MODE to "load_resources",
            "preload_vfx_mode" to "hot",
            "preload_vfx_retain_cache_enabled" to true,
            KEY_OPTIMIZE_VFX to true,
            "preload_gameplay_assets_enabled" to false,
        )

        val WARMUPS_OFF: Map<String, Any> = linkedMapOf(
            KEY_ANIMATION_WARMUP to "off",
            KEY_HIT_EFFECT_WARMUP to false,
            "preload_vfx_tree_warmup_enabled" to false,
            KEY_RENDER_WARMUP to false,
            KEY_SHADER_MODE to "off",
            "preload_vfx_mode" to "off",
            "preload_vfx_retain_cache_enabled" to false,
            KEY_OPTIMIZE_VFX to false,
            "preload_gameplay_assets_enabled" to false,
        )

        /** Sts2MobileLauncher's caps: 120 where the screen refreshes faster than 60 Hz. */
        const val FPS_HIGH = 120
        const val FPS_STANDARD = 60

        /**
         * Balanced, applied once: native resolution, vsync off, with the
         * game's own limiter holding [FPS_HIGH] or [FPS_STANDARD] and the
         * launcher setting the panel to match, and straight to the main menu.
         * A lower render size only blurred the art. Keep a cap with vsync
         * off: without it the game renders as fast as the GPU allows.
         */
        private val BALANCED_PRESET: Map<String, Any> = linkedMapOf(
            KEY_MSAA to 0,
            KEY_VSYNC to DEFAULT_VSYNC,
            KEY_SKIP_INTRO to true,
        )
        val BALANCED_RENDER_SIZE = 0 to 0

        val RENDER_SIZES = listOf(0 to 0, 1600 to 900, 1280 to 720)
        val COMBAT_SCALES = listOf(COMBAT_SCALE_FULL, 95, 90, 85, COMBAT_SCALE_RECOMMENDED, 75, 70, 60, COMBAT_SCALE_MIN)
        val MSAA_LEVELS = listOf(0, 2, 4, 8)
        val VSYNC_MODES = listOf("off", "on", "adaptive")

        /**
         * The game's FPS cap (Engine.MaxFps; 0 is none). The Balanced preset
         * picks 120 or 60. With vsync on, 0 leaves pacing to vsync and Swappy alone,
         * without Godot's own limiter sleeping on top of it, which can miss a
         * vsync; with vsync off, 0 is uncapped. The game
         * applies 0 as is (NGame.InitializeGraphicsPreferences); its own
         * settings page, which lists 24 to 500, shows it as 60 until changed.
         */
        val FPS_LIMITS = listOf(FPS_HIGH, FPS_STANDARD, 0, 30)

        /**
         * Fills in missing performance keys. [firstTime] also applies the
         * Balanced preset and turns the warmups on over whatever is there.
         * [FORCED_OFF] is applied every time. [combatCode] the combat code warmup ([KEY_COMBAT_CODE_WARMUP]),
         * [lowLevel] the compat pack's optimized mode ([KEY_LOW_LEVEL]),
         * [highRefresh] whether the screen goes past 60 Hz (the preset's FPS cap).
         * Returns whether anything changed.
         */
        fun ensurePerformanceDefaults(
            json: JSONObject,
            firstTime: Boolean,
            combatCode: Boolean = true,
            lowLevel: Boolean = true,
            highRefresh: Boolean = false,
        ): Boolean {
            var changed = false
            for ((key, value) in BASE_DEFAULTS) changed = putIfMissing(json, key, value) || changed
            if (!json.has(KEY_RENDER_SIZE)) {
                putRenderSize(json, 0, 0)
                changed = true
            }
            if (firstTime) {
                changed = putAll(json, BALANCED_PRESET) || changed
                changed = putAll(json, mapOf(KEY_FPS_LIMIT to if (highRefresh) FPS_HIGH else FPS_STANDARD)) || changed
                changed = putAll(json, WARMUPS_ON) || changed
                if (renderSize(json) != BALANCED_RENDER_SIZE) {
                    putRenderSize(json, BALANCED_RENDER_SIZE.first, BALANCED_RENDER_SIZE.second)
                    changed = true
                }
            } else {
                // Older installations wrote shader mode "off" even with VFX warmups on.
                // Migrate once and respect later edits in the game's shader settings.
                val legacy = !json.has(KEY_RENDER_WARMUP)
                val enabled = json.optBoolean("preload_vfx_tree_warmup_enabled", true)
                val defaults = if (enabled) WARMUPS_ON else WARMUPS_OFF
                for ((key, value) in defaults) changed = putIfMissing(json, key, value) || changed
                if (legacy && enabled && json.optString(KEY_SHADER_MODE) == "off") {
                    json.put(KEY_SHADER_MODE, "load_resources")
                    changed = true
                }
            }
            changed = putAll(json, FORCED_OFF) || changed
            changed = putAll(json, combatCodeKeys(combatCode)) || changed
            changed = putAll(json, mapOf(KEY_LOW_LEVEL to lowLevel)) || changed
            return changed
        }

        /** The combat code warmup under both its keys: before and with [KEY_LOW_LEVEL]. */
        fun combatCodeKeys(on: Boolean): Map<String, Any> =
            mapOf(KEY_COMBAT_CODE_WARMUP to on, KEY_OPTIMIZE_COMBAT_CODE to on)

        /**
         * The game's Early Access notice: Proceed sets this in memory, and
         * the game saves settings only on a clean exit, which Android never
         * gives it. Marked seen every launch so it shows on the first run only.
         */
        const val KEY_SEEN_EA_DISCLAIMER = "seen_ea_disclaimer"

        /** Returns whether the flag changed. */
        fun markDisclaimerSeen(json: JSONObject): Boolean {
            if (json.optBoolean(KEY_SEEN_EA_DISCLAIMER, false)) {
                return false
            }
            json.put(KEY_SEEN_EA_DISCLAIMER, true)
            return true
        }

        /**
         * The launcher's refresh mode after the compat pack's in-game "high
         * refresh rate" toggle: on means high; off undoes high and leaves 60 Hz
         * or system as they were.
         */
        fun refreshAfterGame(launcherMode: String, highInGame: Boolean?): String = when {
            highInGame == null -> launcherMode
            highInGame -> SettingsStore.REFRESH_HIGH
            launcherMode == SettingsStore.REFRESH_HIGH -> SettingsStore.REFRESH_SYSTEM
            else -> launcherMode
        }

        fun warmupsEnabled(json: JSONObject): Boolean =
            json.optBoolean(KEY_HIT_EFFECT_WARMUP, false) ||
                json.optBoolean("preload_vfx_tree_warmup_enabled", false)

        fun setWarmups(json: JSONObject, enabled: Boolean): Boolean =
            putAll(json, if (enabled) WARMUPS_ON else WARMUPS_OFF)

        fun renderSize(json: JSONObject): Pair<Int, Int> {
            val size = json.optJSONObject(KEY_RENDER_SIZE) ?: return 0 to 0
            return size.optInt("X", 0) to size.optInt("Y", 0)
        }

        /** Vector2I as the game serialises it; 0x0 is native. */
        fun putRenderSize(json: JSONObject, width: Int, height: Int) {
            json.put(KEY_RENDER_SIZE, JSONObject().put("X", width).put("Y", height))
        }

        /** Percent of the screen's resolution fights render at; [COMBAT_SCALE_FULL] when off. */
        fun combatScale(json: JSONObject): Int {
            if (!json.optBoolean(KEY_COMBAT_SCALE_ON, false)) {
                return COMBAT_SCALE_FULL
            }
            return json.optInt(KEY_COMBAT_SCALE, COMBAT_SCALE_RECOMMENDED).coerceIn(COMBAT_SCALE_MIN, COMBAT_SCALE_FULL)
        }

        /** Full only turns it off, which keeps the last percent for the pack's in-game page. */
        fun putCombatScale(json: JSONObject, percent: Int) {
            val lower = percent < COMBAT_SCALE_FULL
            json.put(KEY_COMBAT_SCALE_ON, lower)
            if (lower) {
                json.put(KEY_COMBAT_SCALE, percent)
            }
        }

        private fun putIfMissing(json: JSONObject, key: String, value: Any): Boolean {
            if (json.has(key)) return false
            json.put(key, value)
            return true
        }

        private fun putAll(json: JSONObject, values: Map<String, Any>): Boolean {
            var changed = false
            for ((key, value) in values) {
                if (json.opt(key) != value) {
                    json.put(key, value)
                    changed = true
                }
            }
            return changed
        }
    }
}
