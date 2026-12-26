package dev.sts2ds.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiplayerSettingsTest {
    // Key names are spelled out: they are the compat pack's.

    @Test
    fun playerIdIsStoredWithItsSwitch() {
        val json = JSONObject()
        MultiplayerSettings.putPlayerId(json, " Ironclad ")
        assertTrue(json.getBoolean("lan_use_custom_player_id"))
        assertEquals("Ironclad", json.getString("lan_custom_player_id"))
        assertEquals("Ironclad", MultiplayerSettings.playerId(json))
    }

    @Test
    fun blankPlayerIdGoesBackToAutomatic() {
        val json = JSONObject()
        MultiplayerSettings.putPlayerId(json, "7")
        MultiplayerSettings.putPlayerId(json, "  ")
        assertFalse(json.getBoolean("lan_use_custom_player_id"))
        assertEquals("", MultiplayerSettings.playerId(json))
    }

    @Test
    fun playerIdSwitchedOffInGameReadsAsAutomatic() {
        val json = JSONObject().put("lan_use_custom_player_id", false).put("lan_custom_player_id", "7")
        assertEquals("", MultiplayerSettings.playerId(json))
    }

    @Test
    fun modsAreStoredAsAListWithoutBlanksOrRepeats() {
        val json = JSONObject()
        MultiplayerSettings.putMods(json, "BaseLib\n\n RitsuLib \nBaseLib\n")
        val names = json.getJSONArray("lan_compatibility_mod_names")
        assertEquals(2, names.length())
        assertEquals("RitsuLib", names.getString(1))
        assertEquals("BaseLib\nRitsuLib", MultiplayerSettings.mods(json))
    }

    @Test
    fun missingKeysReadAsDefaults() {
        assertEquals("", MultiplayerSettings.playerId(JSONObject()))
        assertEquals("", MultiplayerSettings.mods(JSONObject()))
    }
}
