// MultiplayerSettings — the compat pack's local multiplayer keys in settings.save.
//
// On Android the game has no Steam lobbies; the pack hosts and joins over the
// local network instead. Key names and defaults are Sts2MobileLauncher's (MIT).

package dev.sts2ds.launcher

import org.json.JSONArray
import org.json.JSONObject

object MultiplayerSettings {
    const val KEY_LAN = "lan_multiplayer_enabled"

    /** Off holds hosts to the game's own limit of 4; on uses the number set in the game. */
    const val KEY_MAX_PLAYERS = "max_multiplayer_enabled"
    const val KEY_EMOJI_BUTTON = "show_mobile_emoji_button"

    /** Gives the player ID to the game's platform layer too, not only to LAN games. */
    const val KEY_PLATFORM_ID = "lan_use_custom_platform_player_id"

    private const val KEY_USE_PLAYER_ID = "lan_use_custom_player_id"
    private const val KEY_PLAYER_ID = "lan_custom_player_id"
    private const val KEY_MODS = "lan_compatibility_mod_names"

    /** The chosen player ID, or "" while the pack makes up its own. */
    fun playerId(json: JSONObject): String =
        if (json.optBoolean(KEY_USE_PLAYER_ID, false)) json.optString(KEY_PLAYER_ID).trim() else ""

    /** Any text will do: the pack maps it to a stable number. Blank goes back to the pack's own. */
    fun putPlayerId(json: JSONObject, id: String) {
        json.put(KEY_USE_PLAYER_ID, id.isNotBlank())
        json.put(KEY_PLAYER_ID, id.trim())
    }

    /** Mods reported as installed when a host compares mod lists, one per line. */
    fun mods(json: JSONObject): String {
        val names = json.optJSONArray(KEY_MODS) ?: return ""
        return (0 until names.length()).joinToString("\n") { names.optString(it) }
    }

    fun putMods(json: JSONObject, lines: String) {
        json.put(KEY_MODS, JSONArray(modNames(lines)))
    }

    fun modNames(lines: String): List<String> =
        lines.lines().map(String::trim).filter(String::isNotEmpty).distinct()
}
