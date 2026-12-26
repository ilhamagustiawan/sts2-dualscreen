package dev.sts2ds.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameRuntimeTest {
    private val both = GameRuntime.entries.toSet()
    private val monoOnly = setOf(GameRuntime.MONO)

    @Test
    fun theWantedRuntimeRunsWhenApkAndPackHaveIt() {
        assertEquals(GameRuntime.CORECLR, GameRuntime.choose(GameRuntime.CORECLR, both, both))
        assertEquals(GameRuntime.MONO, GameRuntime.choose(GameRuntime.MONO, both, both))
    }

    @Test
    fun monoStandsInWhenEitherLacksCoreClr() {
        assertEquals(GameRuntime.MONO, GameRuntime.choose(GameRuntime.CORECLR, monoOnly, both))
        assertEquals(GameRuntime.MONO, GameRuntime.choose(GameRuntime.CORECLR, both, monoOnly))
    }

    @Test
    fun packsThatDoNotSayRunOnMonoOnly() {
        assertEquals(monoOnly, GameRuntime.supportedBy(JSONObject(), JSONObject()))
    }

    @Test
    fun aTargetSpeaksForItselfBeforeItsPack() {
        val dual = JSONObject().put("supported_runtimes", JSONArray(listOf("mono", "coreclr")))
        val mono = JSONObject().put("supported_runtimes", JSONArray(listOf("mono")))
        assertEquals(both, GameRuntime.supportedBy(JSONObject(), dual))
        assertEquals(both, GameRuntime.supportedBy(dual, JSONObject()))
        assertEquals(monoOnly, GameRuntime.supportedBy(dual, mono))
    }

    @Test
    fun unknownIdsAreNoRuntime() {
        assertEquals(GameRuntime.CORECLR, GameRuntime.of("coreclr"))
        assertNull(GameRuntime.of("nativeaot"))
        assertNull(GameRuntime.of(null))
    }

    @Test
    fun monoStagesItsOwnFilesUntouched() {
        val shared = listOf("STS2Mobile.dll", "GodotSharp.dll", "MonoMod.Core.dll", "MonoMod.Core.pdb")
        assertEquals(
            mapOf(
                "GodotSharp.dll" to "dotnet_bcl/GodotSharp.dll",
                "MonoMod.Core.dll" to "dotnet_bcl/MonoMod.Core.dll",
                "MonoMod.Core.pdb" to "dotnet_bcl/MonoMod.Core.pdb",
            ),
            GameRuntime.frameworkAssets(GameRuntime.MONO, shared, listOf("MonoMod.Core.dll")),
        )
    }

    @Test
    fun coreClrReplacesAndAddsFiles() {
        val shared = listOf("STS2Mobile.dll", "GodotSharp.dll", "0Harmony.pdb", "MonoMod.Core.dll", "MonoMod.Core.pdb")
        assertEquals(
            mapOf(
                "GodotSharp.dll" to "dotnet_bcl/GodotSharp.dll",
                "0Harmony.pdb" to "dotnet_bcl/0Harmony.pdb",
                "MonoMod.Core.dll" to "dotnet_coreclr/MonoMod.Core.dll",
                "System.New.dll" to "dotnet_coreclr/System.New.dll",
            ),
            GameRuntime.frameworkAssets(GameRuntime.CORECLR, shared, listOf("MonoMod.Core.dll", "System.New.dll")),
        )
    }

    @Test
    fun entryAndCompatPackNeverShareAFile() {
        for (runtime in GameRuntime.entries) {
            assertEquals(2, setOf(runtime.entryDll, runtime.compatDll).size)
        }
    }
}
