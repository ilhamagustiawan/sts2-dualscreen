using System;
using System.IO;
using Godot;
using HarmonyLib;

namespace STS2DualScreen;

/// <summary>Started by the entry shim right after the compat pack's Apply().</summary>
public static class DsEntry
{
    private static bool _started;
    internal static DsConfig Config;
    internal static Harmony Harmony;

    public static void Init()
    {
        if (_started)
            return;
        _started = true;
        InstallFaultRecorder();
        Config = DsConfig.Load();
        // Particles are thinned on one screen too; Attach skips the rest.
        Callable.From(Attach).CallDeferred();
        Harmony = new Harmony("dev.sts2ds.dualscreen");
        // Only when `make aot` pushed images (docs/NATIVE.md).
        DsAotProbe.Apply(Harmony);
        DsCultures.Apply(Harmony);
        // Startup optimizations, restyled loading screen, and animation safety net
        // run on single- and dual-screen configs alike.
        DsStartup.Apply(Harmony);
        DsDeferredPreload.Apply(Harmony);
        DsStartupLoadingScreenStyle.Apply(Harmony);
        DsLoadingDetail.Apply(Harmony);
        DsIdlePacing.Apply(Harmony);
        DsAnimWarmup.Apply(Harmony);
        DsUploadWarmup.Apply(Harmony);
        DsPowerIcons.Apply(Harmony);
        DsPoolSignals.Apply(Harmony);
        DsShakeGuard.Apply(Harmony);
        DsCompatMaterials.Apply(Harmony);
        DsBootCover.Apply(Harmony);
        DsBackdrop.Apply(Harmony);

        if (!Config.Enabled)
        {
            DsLog.Info("bottom screen disabled in settings; startup patches active");
            DsBootCover.LiftBottom();
            return;
        }

        // Patches go in now, before the game creates its UI; the bottom-screen
        // host is created once there is a SceneTree to attach it to.
        DsGameHooks.Apply(Harmony);
        DsLog.Info($"started (fps={Config.Fps}, tab={Config.DefaultTab})");
    }

    // The launcher's crash report reads it: which thread aborted, and where.
    private static void InstallFaultRecorder()
    {
        try
        {
            var dir = Path.Combine(DsPaths.FilesDir, "logs");
            Directory.CreateDirectory(dir);
            if (!DsNative.FaultInstall(dir))
                DsLog.Warn("fault recorder: not installed");
        }
        catch (Exception e)
        {
            DsLog.Warn($"fault recorder: {e.Message}");
        }
    }

    private static void Attach()
    {
        if (Engine.GetMainLoop() is not SceneTree tree || tree.Root == null)
        {
            Callable.From(Attach).CallDeferred();
            return;
        }
        DsParticles.Attach(tree, Harmony, Config.ParticleAmount);
        DsPerfHint.Attach(tree);
        if (!Config.Enabled)
            return;

        // The bottom screen's viewports and capture start once the top
        // screen's menu is up, not alongside the game's boot. Until then the
        // bottom shows the launcher's backdrop (its boot cover).
        DsBootCover.OnMenuReady(() => CreateBottom(tree));
    }

    private static void CreateBottom(SceneTree tree)
    {
        try
        {
            DsBottomScreen.Create(tree, Config);
        }
        catch (Exception e)
        {
            DsLog.Warn($"bottom screen failed: {e}");
            DsBootCover.LiftBottom();
        }
    }
}
