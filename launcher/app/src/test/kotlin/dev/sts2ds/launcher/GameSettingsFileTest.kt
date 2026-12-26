package dev.sts2ds.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameSettingsFileTest {
    // Sts2MobileLauncher's own key names: the compat pack reads these.
    private val OPTIMIZATION_KEYS = listOf(
        "android_low_level_optimization_enabled",
        "android_optimization_gles_enabled",
        "android_optimization_combat_code_enabled",
        "android_optimization_vfx_enabled",
        "android_optimization_learning_enabled",
    )

    private fun playerSettings() = JSONObject()
        .put("fps_limit", 60)
        .put("msaa", 4)
        .put("vsync", "on")
        .put("preload_combat_animation_warmup_mode", "safe")
        .put("some_future_key", "kept")

    @Test
    fun missingKeysAreFilledAndPlayerValuesKept() {
        val json = playerSettings()
        assertTrue(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertEquals(4, json.getInt("msaa"))
        assertEquals("on", json.getString("vsync"))
        assertTrue(json.getBoolean("preload_enabled"))
        assertEquals("kept", json.getString("some_future_key"))
        assertEquals(60, json.getInt("fps_limit"))
    }

    @Test
    fun missingVsyncDefaultsToOffAndLaterChoicesSurvive() {
        val json = playerSettings().apply { remove("vsync") }
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false)
        assertEquals("off", json.getString("vsync"))
        for (mode in listOf("on", "adaptive", "off")) {
            json.put("vsync", mode)
            assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
            assertEquals(mode, json.getString("vsync"))
        }
    }

    @Test
    fun helpTipsShowImmediatelyUntilChosenOtherwise() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false)
        assertEquals("immediate", json.optString("mobile_tooltip_mode"))

        json.put("mobile_tooltip_mode", "hidden")
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertEquals("hidden", json.getString("mobile_tooltip_mode"))
    }

    @Test
    fun firstTimeAppliesBalancedPresetAndWarmups() {
        val json = playerSettings()
            .put("fps_limit", 120)
            .put("vsync", "on")
            .put("skip_intro_logo", false)
            .put("preload_gameplay_assets_enabled", true)
        GameSettingsFile.putRenderSize(json, 1280, 720)
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = true)
        assertEquals(0, json.getInt("msaa"))
        assertEquals("off", json.getString("vsync"))
        assertEquals(60, json.getInt("fps_limit"))
        assertTrue(json.getBoolean("skip_intro_logo"))
        assertEquals(0 to 0, GameSettingsFile.renderSize(json))
        assertFalse(json.getBoolean("preload_gameplay_assets_enabled"))
        assertTrue(GameSettingsFile.warmupsEnabled(json))
        assertEquals("kept", json.getString("some_future_key"))
    }

    @Test
    fun firstTimeCapsAt120OnAFastScreen() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = true, highRefresh = true)
        assertEquals(120, json.getInt("fps_limit"))
        // Later launches keep the player's own cap.
        json.put("fps_limit", 60)
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false, highRefresh = true))
        assertEquals(60, json.getInt("fps_limit"))
    }

    @Test
    fun laterRunsKeepPlayerGraphics() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = true)
        GameSettingsFile.putRenderSize(json, 1600, 900)
        json.put("vsync", "on").put("skip_intro_logo", false)
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertEquals(1600 to 900, GameSettingsFile.renderSize(json))
        assertEquals("on", json.getString("vsync"))
        assertFalse(json.getBoolean("skip_intro_logo"))
    }

    @Test
    fun combatScaleIsFullUntilChosen() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = true)
        assertEquals(100, GameSettingsFile.combatScale(json))

        GameSettingsFile.putCombatScale(json, 75)
        assertTrue(json.getBoolean("android_combat_render_scale_enabled"))
        assertEquals(75, json.getInt("android_combat_render_scale_percent"))
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertEquals(75, GameSettingsFile.combatScale(json))
    }

    @Test
    fun fullCombatScaleTurnsItOffAndKeepsThePercent() {
        val json = playerSettings()
        GameSettingsFile.putCombatScale(json, 60)
        GameSettingsFile.putCombatScale(json, 100)
        assertFalse(json.getBoolean("android_combat_render_scale_enabled"))
        assertEquals(60, json.getInt("android_combat_render_scale_percent"))
        assertEquals(100, GameSettingsFile.combatScale(json))
    }

    @Test
    fun combatScaleStaysInThePacksRange() {
        val json = playerSettings().put("android_combat_render_scale_enabled", true)
        assertEquals(80, GameSettingsFile.combatScale(json))
        assertEquals(50, GameSettingsFile.combatScale(json.put("android_combat_render_scale_percent", 10)))
    }

    @Test
    fun secondRunChangesNothing() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = true)
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        // Round trip through text, as the file does.
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(JSONObject(json.toString()), firstTime = false))
    }

    @Test
    fun animationAndHitEffectWarmupsAreForcedOff() {
        // An older launcher turned both on.
        val json = playerSettings().put(GameSettingsFile.KEY_HIT_EFFECT_WARMUP, true)
        assertTrue(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertEquals("off", json.getString(GameSettingsFile.KEY_ANIMATION_WARMUP))
        assertFalse(json.getBoolean(GameSettingsFile.KEY_HIT_EFFECT_WARMUP))

        GameSettingsFile.setWarmups(json, true)
        assertEquals("off", json.getString(GameSettingsFile.KEY_ANIMATION_WARMUP))
        assertFalse(json.getBoolean(GameSettingsFile.KEY_HIT_EFFECT_WARMUP))
        assertTrue(GameSettingsFile.warmupsEnabled(json))
    }

    @Test
    fun renderWarmupIsForcedOff() {
        // An older launcher turned it on.
        val json = playerSettings().put(GameSettingsFile.KEY_RENDER_WARMUP, true)
        assertTrue(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertFalse(json.getBoolean(GameSettingsFile.KEY_RENDER_WARMUP))

        GameSettingsFile.setWarmups(json, true)
        assertFalse(json.getBoolean(GameSettingsFile.KEY_RENDER_WARMUP))
    }

    @Test
    fun shaderCompatibilityIsForcedOff() {
        // Turned on by an older launcher's switch, or the compat pack's in-game one.
        val json = playerSettings().put(GameSettingsFile.KEY_SHADER_COMPAT, true)
        assertTrue(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertFalse(json.getBoolean(GameSettingsFile.KEY_SHADER_COMPAT))
    }

    @Test
    fun earlyAccessDisclaimerIsMarkedSeen() {
        // The game sets the flag in memory and saves it only on a clean exit.
        val json = playerSettings().put(GameSettingsFile.KEY_SEEN_EA_DISCLAIMER, false)
        assertTrue(GameSettingsFile.markDisclaimerSeen(json))
        assertTrue(json.getBoolean(GameSettingsFile.KEY_SEEN_EA_DISCLAIMER))
        assertFalse(GameSettingsFile.markDisclaimerSeen(json))
    }

    @Test
    fun combatCodeWarmupIsOnByDefault() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false)
        assertTrue(json.getBoolean(GameSettingsFile.KEY_COMBAT_CODE_WARMUP))
        // An older launcher wrote false into the file; the default turns it on.
        val old = playerSettings().put(GameSettingsFile.KEY_COMBAT_CODE_WARMUP, false)
        assertTrue(GameSettingsFile.ensurePerformanceDefaults(old, firstTime = false))
        assertTrue(old.getBoolean(GameSettingsFile.KEY_COMBAT_CODE_WARMUP))
        // The animation warmup stays off: they are separate settings.
        assertEquals("off", old.getString(GameSettingsFile.KEY_ANIMATION_WARMUP))
    }

    @Test
    fun combatCodeWarmupFollowsTheLauncherSwitch() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = true, combatCode = false)
        assertFalse(json.getBoolean(GameSettingsFile.KEY_COMBAT_CODE_WARMUP))
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false, combatCode = false))
        assertTrue(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false, combatCode = true))
        assertTrue(json.getBoolean(GameSettingsFile.KEY_COMBAT_CODE_WARMUP))
    }

    @Test
    fun lowLevelOptimizationsAreOnByDefault() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false)
        for (key in OPTIMIZATION_KEYS) assertTrue(key, json.getBoolean(key))
    }

    @Test
    fun lowLevelOptimizationsFollowTheLauncherSwitch() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = true, lowLevel = false)
        assertFalse(json.getBoolean(GameSettingsFile.KEY_LOW_LEVEL))
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false, lowLevel = false))
        assertTrue(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false, lowLevel = true))
        assertTrue(json.getBoolean(GameSettingsFile.KEY_LOW_LEVEL))
    }

    @Test
    fun optimizationPartsFollowTheirOwnSwitches() {
        val json = playerSettings()
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = true, combatCode = false)
        assertFalse(json.getBoolean(GameSettingsFile.KEY_OPTIMIZE_COMBAT_CODE))
        GameSettingsFile.setWarmups(json, false)
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false, combatCode = false))
        assertFalse(json.getBoolean(GameSettingsFile.KEY_OPTIMIZE_VFX))
    }

    @Test
    fun renderSizeIsAVector() {
        val json = JSONObject()
        assertEquals(0 to 0, GameSettingsFile.renderSize(json))
        GameSettingsFile.putRenderSize(json, 1280, 720)
        assertEquals("""{"X":1280,"Y":720}""", json.getJSONObject("fullscreen_render_size").toString())
        assertEquals(1280 to 720, GameSettingsFile.renderSize(JSONObject(json.toString())))
    }

    @Test
    fun upgradesShaderPreloadOnceWithoutOverridingLaterChanges() {
        val json = playerSettings().put("preload_shader_mode", "off").put("preload_vfx_tree_warmup_enabled", true)
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false)
        assertEquals("load_resources", json.getString("preload_shader_mode"))
        json.put("preload_shader_mode", "off")
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertEquals("off", json.getString("preload_shader_mode"))
    }

    @Test
    fun existingWarmupOptOutSurvivesUpgradeAndToggle() {
        val json = playerSettings().put("preload_vfx_tree_warmup_enabled", false)
        GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false)
        assertFalse(json.getBoolean("preload_render_warmup_enabled"))
        assertEquals("off", json.getString("preload_shader_mode"))
        GameSettingsFile.setWarmups(json, true)
        assertEquals("load_resources", json.getString("preload_shader_mode"))
        GameSettingsFile.setWarmups(json, false)
        assertFalse(GameSettingsFile.ensurePerformanceDefaults(json, firstTime = false))
        assertFalse(json.getBoolean("preload_render_warmup_enabled"))
        assertEquals("off", json.getString("preload_shader_mode"))
    }

    @Test
    fun warmupSwitchSetsEveryWarmupKey() {
        val json = JSONObject()
        GameSettingsFile.setWarmups(json, true)
        for ((key, value) in GameSettingsFile.WARMUPS_ON) assertEquals(key, value, json.get(key))
        GameSettingsFile.setWarmups(json, false)
        for ((key, value) in GameSettingsFile.WARMUPS_OFF) assertEquals(key, value, json.get(key))
        assertFalse(GameSettingsFile.warmupsEnabled(json))
    }

    @Test
    fun inGameRefreshToggle() {
        val high = SettingsStore.REFRESH_HIGH
        val hz60 = SettingsStore.REFRESH_60HZ
        val system = SettingsStore.REFRESH_SYSTEM
        assertEquals(hz60, GameSettingsFile.refreshAfterGame(hz60, null))
        assertEquals(high, GameSettingsFile.refreshAfterGame(hz60, true))
        assertEquals(hz60, GameSettingsFile.refreshAfterGame(hz60, false))
        assertEquals(system, GameSettingsFile.refreshAfterGame(high, false))
        assertEquals(high, GameSettingsFile.refreshAfterGame(system, true))
    }
}
