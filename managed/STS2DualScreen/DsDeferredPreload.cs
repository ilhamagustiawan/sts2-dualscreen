using System;
using System.Collections.Generic;
using System.Reflection;
using System.Threading.Tasks;
using HarmonyLib;

namespace STS2DualScreen;

// The compat pack's preload after the main menu, under the boot cover.
//
// Once the menu is ready the compat pack shows its own loading screen
// ("Optimizing startup..."), loads the Common and MainMenu sets again, one at
// a time on the main thread, and then warms the vfx scenes. Here its screen is
// left out: the launcher's boot cover ("Loading...") stays up instead until
// the preload ends, its line naming each step (DsBootCover.HoldTop).
//
//   boot cover: Loading assets 312/790 -> Compiling combat code and effects
//            -> ... -> lifted, menu usable
//
// With the game's own preload on, the game is already loading those sets in
// its 'Common' session, so the second pass only competes with it (some 10 s
// on the Thor). Here that pass waits for the game's session instead.
//
// Newer packs hand the game an empty 'Common' session and load the sets
// themselves, code first. That pass then runs as it is, counted for the line:
//
//   boot cover: Compiling combat code -> Preparing shaders (OpenGL)
//            -> Preparing combat effects -> Loading assets 312/790 -> ... -> lifted, menu usable
internal static class DsDeferredPreload
{
    private const string PatchesType = "STS2Mobile.Patches.LifecycleAndPerformancePatches";
    private const string ScreenType = "STS2Mobile.Patches.AndroidStartupLoadingScreen";
    private const string CodeWarmupType = "STS2Mobile.Patches.FirstRunCodeWarmup";
    private const string ShaderWarmupType = "STS2Mobile.Patches.GlesProgramWarmup";
    // GlesProgramWarmup.RunAsync(phase, paths, screen, startup, ...)
    private const int ShaderScreenArg = 2;
    private const int ShaderStartupArg = 3;
    private static readonly TimeSpan CommonWaitLimit = TimeSpan.FromSeconds(60);

    private const string StepGameplayAssets = "Loading gameplay assets";
    private const string StepMenus = "Preparing menus";

    private const string StepCode = "Compiling combat code";
    private const string StepShaders = "Preparing shaders";
    private const string StepEffects = "Preparing combat effects";

    // Whether the preload was scheduled: a flag, an enum (0 = not started) in newer packs.
    private const string StartedFlag = "_safePreloadStarted";
    private const string StartedEnum = "_startup";

    private static Func<bool> _originalCommonPreload;
    private static FieldInfo _preloadStarted;
    private static object _noScreen;
    private static Type _screenType;
    private static Godot.Node _shaderScreen;

    public static void Apply(Harmony harmony)
    {
        try
        {
            var patches = AccessTools.TypeByName(PatchesType);
            var screen = AccessTools.TypeByName(ScreenType);
            if (patches == null || screen == null)
            {
                DsLog.Warn("deferred preload: compat preload not found; left as is");
                return;
            }
            var showScreen = AccessTools.Method(patches, "ShowDeferredPreloadScreenAsync", new[] { typeof(Godot.Node) });
            var serialized = AccessTools.Method(patches, "RunSerializedAndroidPreloadAsync", new[] { screen });
            _originalCommonPreload = Getter<bool>(patches, "ShouldUseOriginalCommonMainMenuPreload");

            var packLoads = AccessTools.Field(patches, StartedEnum) != null;
            if (packLoads)
            {
                WatchPackPreload(harmony, patches, serialized);
                WatchShaders(harmony, screen);
            }
            else if (serialized != null && _originalCommonPreload != null)
            {
                harmony.Patch(serialized, prefix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(SerializedPrefix)));
            }

            // The cover replaces the compat screen only if it can be held
            // for the whole preload and lifted at its end.
            var start = AccessTools.Method(patches, "StartSafeDeferredPreload");
            var run = AccessTools.Method(patches, "RunSafeDeferredPreloadAsync");
            var started = AccessTools.Field(patches, packLoads ? StartedEnum : StartedFlag);
            if (showScreen == null || start == null || run == null || started == null)
            {
                DsLog.Warn("deferred preload: compat preload flow not found; its loading screen stays");
                return;
            }
            _preloadStarted = started;
            _noScreen = AccessTools.Method(typeof(Task), nameof(Task.FromResult))
                .MakeGenericMethod(screen)
                .Invoke(null, new object[] { null });
            harmony.Patch(showScreen, prefix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(ShowScreenPrefix)));
            harmony.Patch(start, postfix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(StartPostfix)));
            harmony.Patch(run, postfix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(RunPostfix)));

            // Steps the compat pack would only have named on its own screen.
            PatchStep(harmony, patches, "RunGameplayWarmCachePreloadAsync", nameof(GameplayAssetsPrefix));
            PatchStep(harmony, patches, "WarmMainMenuHotspotsAsync", nameof(MenusPrefix));
        }
        catch (Exception e)
        {
            DsLog.Warn($"deferred preload: patch failed: {e.Message}");
        }
    }

    // The pack's own pass over the Common and MainMenu sets: counted, and its
    // end is what DsStartup's waiters (lower-screen art, debug sounds) wait for.
    private static void WatchPackPreload(Harmony harmony, Type patches, MethodInfo serialized)
    {
        var collect = AccessTools.Method(patches, "CollectCommonAndMainMenuAssetPaths");
        if (serialized == null || collect?.ReturnType != typeof(IReadOnlyList<string>))
        {
            DsLog.Warn("deferred preload: compat asset pass not found; nothing waits for it");
            DsStartup.EndPackPreload();
            return;
        }
        harmony.Patch(collect, postfix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(CollectPostfix)));
        harmony.Patch(serialized, postfix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(SerializedPostfix)));

        PatchStep(harmony, AccessTools.TypeByName(CodeWarmupType), "StartAsync", nameof(CodePrefix));
        PatchStep(harmony, patches, "CacheCombatEffectsAsync", nameof(EffectsPrefix));
    }

    // The pack's OpenGL shader pass, long on a first launch. It counts
    // on the pack's screen, and works in long slices only when it has one:
    // hand it one that is never shown, and put its counts on the cover's line.
    private static void WatchShaders(Harmony harmony, Type screen)
    {
        var warmup = AccessTools.TypeByName(ShaderWarmupType);
        var run = warmup == null ? null : AccessTools.Method(warmup, "RunAsync");
        var status = AccessTools.Method(screen, "SetStatus", new[] { typeof(string), typeof(string), typeof(float) });
        if (run == null || status == null)
        {
            DsLog.Warn("deferred preload: shader pass not found; its step goes unnamed");
            return;
        }
        _screenType = screen;
        harmony.Patch(run,
            prefix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(ShadersPrefix)),
            postfix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(ShadersPostfix)));
        harmony.Patch(status, prefix: new HarmonyMethod(typeof(DsDeferredPreload), nameof(StatusPrefix)));
    }

    private static Func<T> Getter<T>(Type type, string name)
    {
        var method = AccessTools.Method(type, name, Type.EmptyTypes);
        return method == null || method.ReturnType != typeof(T) ? null : method.CreateDelegate<Func<T>>();
    }

    private static void PatchStep(Harmony harmony, Type patches, string method, string prefix)
    {
        var target = patches == null ? null : AccessTools.Method(patches, method);
        if (target == null)
        {
            DsLog.Warn($"deferred preload: {method} not found; its step goes unnamed");
            return;
        }
        harmony.Patch(target, prefix: new HarmonyMethod(typeof(DsDeferredPreload), prefix));
    }

    // The boot cover covers the preload instead of the compat screen.
    private static bool ShowScreenPrefix(ref object __result)
    {
        __result = _noScreen;
        return false;
    }

    // The preload was scheduled from the main menu's _Ready: keep the cover,
    // which the menu would otherwise lift a couple of frames later.
    private static void StartPostfix()
    {
        if (Convert.ToInt32(_preloadStarted.GetValue(null)) != 0)
        {
            DsBootCover.HoldTop();
        }
    }

    // The preload's end, success or not: lift the cover on the game thread.
    private static void RunPostfix(Task __result)
    {
        if (__result == null)
        {
            DsBootCover.ReleaseTop();
            return;
        }
        __result.ContinueWith(_ => Godot.Callable.From(DsBootCover.ReleaseTop).CallDeferred());
    }

    private static void GameplayAssetsPrefix() => DsLoadingDetail.SetStep(StepGameplayAssets, DsLoadingDetail.GameplayAt);

    private static void CodePrefix() => DsLoadingDetail.SetStep(StepCode, 0f);

    private static void EffectsPrefix() => DsLoadingDetail.SetStep(StepEffects);

    // The startup pass only; rooms run it too, without a screen.
    private static void ShadersPrefix(object[] __args)
    {
        if (__args[ShaderStartupArg] is not true || __args[ShaderScreenArg] != null)
        {
            return;
        }
        DsLoadingDetail.SetStep(StepShaders);
        _shaderScreen = (Godot.Node)Activator.CreateInstance(_screenType);
        __args[ShaderScreenArg] = _shaderScreen;
    }

    private static void ShadersPostfix(Task __result)
    {
        if (_shaderScreen == null)
        {
            return;
        }
        __result.ContinueWith(_ => Godot.Callable.From(FreeShaderScreen).CallDeferred());
    }

    private static void FreeShaderScreen()
    {
        _shaderScreen?.Free();
        _shaderScreen = null;
    }

    // [details]: "Resources 120/1500 · 300 cache files"
    private static bool StatusPrefix(object __instance, string details)
    {
        if (_shaderScreen == null || !ReferenceEquals(__instance, _shaderScreen))
        {
            return true;
        }
        DsLoadingDetail.SetStep($"{StepShaders} · {details}");
        return false;
    }

    private static void CollectPostfix(ref IReadOnlyList<string> __result) => __result = DsStartup.BeginPackPreload(__result);

    // Success or not; with low-level optimizations off, effects are warmed next.
    private static void SerializedPostfix(Task __result)
    {
        __result.ContinueWith(_ => Godot.Callable.From(() =>
        {
            DsLoadingDetail.SetStep(StepEffects, DsLoadingDetail.CodeAt);
            DsStartup.EndPackPreload();
        }).CallDeferred());
    }

    private static void MenusPrefix() => DsLoadingDetail.SetStep(StepMenus, DsLoadingDetail.MenusAt);

    private static bool SerializedPrefix(ref Task __result)
    {
        try
        {
            if (!_originalCommonPreload())
                return true;
            DsLog.Debug("deferred preload: second Common pass skipped; waiting for the game's own");
            __result = WaitForCommon();
            return false;
        }
        catch (Exception e)
        {
            DsLog.Warn($"deferred preload: running the second Common pass: {e.Message}");
            return true;
        }
    }

    private static async Task WaitForCommon()
    {
        var started = DateTime.UtcNow;
        var done = await Task.WhenAny(DsStartup.CommonPreloadTask, Task.Delay(CommonWaitLimit));
        if (done != DsStartup.CommonPreloadTask)
            DsLog.Warn($"deferred preload: Common still loading after {CommonWaitLimit.TotalSeconds:0} s; warming up anyway");
        else
            DsLog.Info($"deferred preload: waited {(DateTime.UtcNow - started).TotalMilliseconds:0} ms for the game's Common preload");
    }
}
