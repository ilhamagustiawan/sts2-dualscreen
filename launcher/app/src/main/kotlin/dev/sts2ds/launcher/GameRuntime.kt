// GameRuntime — which .NET runtime runs the game's C#: CoreCLR 11, or Mono 9.
//
// As in Sts2MobileLauncher's dual builds (MIT), one engine hosts either and one
// process loads only one. The APK holds Mono's files whole, and beside them
// what CoreCLR adds or replaces (tools/runtime/stage-coreclr.py):
//
//   assets/dotnet_bcl/a.dll        both      (Mono only, if replaced below)
//   assets/dotnet_coreclr/b.dll    CoreCLR
//
// CoreCLR checks that a file's name is its assembly's name; Mono does not, and
// the prebuilt engine only knows STS2Mobile.dll. So our entry and the compat
// pack trade places:
//
//              our entry          compat pack (assembly STS2Mobile)
//   CoreCLR    STS2DsEntry.dll    STS2Mobile.dll
//   Mono       STS2Mobile.dll     STS2AndroidPortCompat.dll

package dev.sts2ds.launcher

import org.json.JSONArray
import org.json.JSONObject

enum class GameRuntime(
    /** In settings, in compat manifests and in the engine's STS2_MANAGED_RUNTIME. */
    val id: String,
    /** The name our entry (asset [ENTRY_ASSET]) is staged under. */
    val entryDll: String,
    /** The name the compat pack is staged under. */
    val compatDll: String,
) {
    CORECLR("coreclr", "STS2DsEntry.dll", "STS2Mobile.dll"),
    MONO("mono", "STS2Mobile.dll", GamePrep.COMPAT_DLL_NAME);

    companion object {
        const val SHARED_ASSETS = "dotnet_bcl"
        const val CORECLR_ASSETS = "dotnet_coreclr"
        const val ENTRY_ASSET = "STS2Mobile.dll"
        private const val SUPPORTED_KEY = "supported_runtimes"

        fun of(id: String?): GameRuntime? = entries.firstOrNull { it.id == id }

        /** [wanted], unless this APK or the compat target only has Mono. */
        fun choose(wanted: GameRuntime, bundled: Set<GameRuntime>, supported: Set<GameRuntime>): GameRuntime =
            if (wanted in bundled && wanted in supported) wanted else MONO

        /** What [target] of a compat pack runs on. Packs from before CoreCLR don't say: Mono. */
        fun supportedBy(manifest: JSONObject, target: JSONObject): Set<GameRuntime> {
            val ids = target.optJSONArray(SUPPORTED_KEY) ?: manifest.optJSONArray(SUPPORTED_KEY) ?: JSONArray()
            return (0 until ids.length()).mapNotNull { of(ids.optString(it)) }.toSet() + MONO
        }

        /** The framework's files for [runtime]: staged name → asset path. */
        fun frameworkAssets(runtime: GameRuntime, shared: List<String>, coreClr: List<String>): Map<String, String> {
            // The runtime APK's own compat entry; ours takes its place.
            val base = shared.filter { it != ENTRY_ASSET }.associateWith { "$SHARED_ASSETS/$it" }
            if (runtime == MONO) {
                return base
            }
            val replaced = coreClr.toSet()
            // Symbols of a DLL that is replaced belong to Mono's copy.
            val kept = base.filterKeys { it.removeSuffix(".pdb") + ".dll" !in replaced }
            return kept + coreClr.associateWith { "$CORECLR_ASSETS/$it" }
        }
    }
}
