using System;
using HarmonyLib;

namespace STS2DualScreen;

// Newer compat packs cap an idle main menu or map at 24 FPS after 5 seconds
// without input. That timer can't see what happens here: the preload under
// the boot cover, which waits a frame between assets, and touches on the
// lower screen, which reach the game through DsNative. So it never starts.
internal static class DsIdlePacing
{
    private const string PacingType = "STS2Mobile.Patches.IdleFramePacingPatches";

    public static void Apply(Harmony harmony)
    {
        // Older packs have no such cap.
        var pacing = AccessTools.TypeByName(PacingType);
        if (pacing == null)
        {
            return;
        }

        try
        {
            var attach = AccessTools.Method(pacing, "Attach");
            if (attach == null)
            {
                DsLog.Warn("idle pacing: Attach not found; idle menus drop to 24 FPS");
                return;
            }
            harmony.Patch(attach, prefix: new HarmonyMethod(typeof(DsIdlePacing), nameof(AttachPrefix)));
        }
        catch (Exception e)
        {
            DsLog.Warn($"idle pacing: patch failed: {e.Message}");
        }
    }

    private static bool AttachPrefix() => false;
}
