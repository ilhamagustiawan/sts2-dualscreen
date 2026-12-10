using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using HarmonyLib;

namespace STS2DualScreen;

// Every power's big icon in the run's asset set.
//
// The effects a power plays when applied, flashed or removed (NPowerAppliedVfx
// and the like) take its big icon (images/powers/<id>.png) from the game's
// asset cache. No asset set lists those icons, so the first one of each in a
// room is loaded on the game thread as the card's animation starts, and the
// cache drops it again as the next room loads:
//
//   play Inflame -> "Asset not cached: res://images/powers/strength_power.png"
//                -> a frame held up by the read and the upload, every room
//
// The run's set (PreloadManager.GetRunAssetPaths) is loaded in the background
// as a run starts and kept through each room's load, as the game already does
// for every enchantment's icon. Some 320 icons, 64 KB each.
internal static class DsPowerIcons
{
    private const string PreloadManagerType = "MegaCrit.Sts2.Core.Assets.PreloadManager";
    private const string ModelDbType = "MegaCrit.Sts2.Core.Models.ModelDb";
    private const string PowerModelType = "MegaCrit.Sts2.Core.Models.PowerModel";

    private static List<string> _paths;

    public static void Apply(Harmony harmony)
    {
        if (!DsEntry.Config.PreloadPowerIcons)
            return;
        var runPaths = AccessTools.Method(AccessTools.TypeByName(PreloadManagerType), "GetRunAssetPaths");
        if (runPaths == null || runPaths.ReturnType != typeof(IEnumerable<string>))
        {
            DsLog.Warn("power icons: PreloadManager.GetRunAssetPaths not found; icons load on first use");
            return;
        }
        try
        {
            harmony.Patch(runPaths, postfix: new HarmonyMethod(typeof(DsPowerIcons), nameof(RunPathsPostfix)));
        }
        catch (Exception e)
        {
            DsLog.Warn($"power icons: could not patch the run's asset set: {e.Message}");
        }
    }

    private static void RunPathsPostfix(ref IEnumerable<string> __result)
    {
        _paths ??= IconPaths();
        __result = __result.Concat(_paths);
    }

    // Each power's own icon, as the game resolves it (or its beta or missing one).
    private static List<string> IconPaths()
    {
        var paths = new List<string>();
        try
        {
            var powers = AccessTools.Property(AccessTools.TypeByName(ModelDbType), "AllPowers")?.GetValue(null) as IEnumerable;
            var resolved = AccessTools.Property(AccessTools.TypeByName(PowerModelType), "ResolvedBigIconPath");
            if (powers == null || resolved == null)
            {
                DsLog.Warn("power icons: ModelDb.AllPowers or ResolvedBigIconPath not found; icons load on first use");
                return paths;
            }
            foreach (var power in powers)
            {
                if (resolved.GetValue(power) is string { Length: > 0 } path)
                    paths.Add(path);
            }
            paths = paths.Distinct().ToList();
        }
        catch (Exception e)
        {
            DsLog.Warn($"power icons: could not list them: {e.InnerException?.Message ?? e.Message}");
        }
        return paths;
    }
}
