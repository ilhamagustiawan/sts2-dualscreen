using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.CompilerServices;
using HarmonyLib;

namespace STS2DualScreen;

/// <summary>
/// Reports on the AOT images `make aot` pushed beside the assemblies
/// (docs/NATIVE.md): at the main menu, which images Mono kept mapped and which
/// assemblies Harmony patched, since a patch on AOT code kills the process.
/// Mono unmaps an image it refuses, so /proc/self/maps tells what it uses
/// whatever its own log says. With `make aot AOT_SELFTEST=1`, it also patches
/// a method of ours to show whether Harmony works on AOT code. Silent when
/// the publish dir holds no image.
/// </summary>
internal static class DsAotProbe
{
    private const string ImageSuffix = ".dll.so";
    private const string OwnImage = "STS2DualScreen" + ImageSuffix;
    private const string MainMenuType = "MegaCrit.Sts2.Core.Nodes.Screens.MainMenu.NMainMenu";
    // Left by `make aot AOT_SELFTEST=1`; keep the name in step.
    private const string SelfTestFlag = "aot_selftest";

    // The self-test's patch adds this to the target's result.
    private const int ProbeInput = 1;
    private const int PatchOffset = 100;

    private static string[] _present;
    private static string _selfTest;
    private static bool _reported;

    public static void Apply(Harmony harmony)
    {
        try
        {
            _present = Directory.GetFiles(DsPaths.PublishDir, "*" + ImageSuffix).Select(Path.GetFileName).ToArray();
        }
        catch (Exception)
        {
            return;
        }
        if (_present.Length == 0)
            return;

        // The compat pack has loaded more images by path since the entry shim
        // unlocked them; ours patch next.
        try
        {
            DsNative.AotUnlock();
        }
        catch (Exception ex)
        {
            DsLog.Warn($"AOT: images not unlocked, Harmony patches on them will crash: {ex.Message}");
        }

        if (File.Exists(Path.Combine(DsPaths.FilesDir, SelfTestFlag)))
            _selfTest = SelfTest(harmony);

        // Most assemblies are loaded by the time the menu shows.
        var ready = AccessTools.TypeByName(MainMenuType) is { } type ? AccessTools.Method(type, "_Ready") : null;
        if (ready == null)
        {
            Report();
            return;
        }
        harmony.Patch(ready, postfix: new HarmonyMethod(typeof(DsAotProbe), nameof(MainMenuReadyPostfix)));
    }

    private static void MainMenuReadyPostfix()
    {
        if (_reported)
            return;
        _reported = true;
        Report();
    }

    private static void Report()
    {
        DsLog.Info($"AOT: Harmony patches in {PatchedAssemblies()} (make aot: AOT_NOINLINE)");
        if (InlineCandidates() is { Length: > 0 } inlined)
            DsLog.Info($"AOT: patched methods small enough to inline: {inlined}");
        var mapped = MappedImages();
        var used = _present.Where(mapped.ContainsKey).ToList();
        var unused = _present.Where(name => !mapped.ContainsKey(name)).ToList();
        if (used.Count == 0)
        {
            DsLog.Warn($"AOT: none of {_present.Length} images mapped; Mono refused or never looked (debug build: logcat tag Mono)");
            return;
        }
        var selfTest = _selfTest == null ? "" : $"; Harmony self-test {_selfTest}";
        DsLog.Info($"AOT: {used.Count} of {_present.Length} images mapped{selfTest}");
        DsLog.Debug($"AOT mapped: {string.Join(", ", used)}");
        if (unused.Count > 0)
            DsLog.Debug($"AOT not mapped (not loaded yet, or refused): {string.Join(", ", unused)}");
    }

    // Patches ProbeTarget, which is in our own image when that is mapped, and
    // checks the patch took. A detour writes into the method's code: for AOT
    // code that is a file mapping, which SELinux may refuse to make writable.
    private static string SelfTest(Harmony harmony)
    {
        var target = AccessTools.Method(typeof(DsAotProbe), nameof(ProbeTarget));
        string where;
        try
        {
            // Called first, so the pointer is its code, not a trampoline.
            ProbeTarget(ProbeInput);
            var code = (ulong)target.MethodHandle.GetFunctionPointer();
            var inImage = MappedImages().TryGetValue(OwnImage, out var ranges) && ranges.Any(r => code >= r.Start && code < r.End);
            where = inImage ? "on AOT code" : "on JIT code (own image not used)";
        }
        catch (Exception e)
        {
            where = $"(code not located: {e.GetType().Name})";
        }

        try
        {
            harmony.Patch(target, postfix: new HarmonyMethod(typeof(DsAotProbe), nameof(ProbePostfix)));
            var result = ProbeTarget(ProbeInput);
            harmony.Unpatch(target, HarmonyPatchType.Postfix, harmony.Id);
            if (result == ProbeInput + 1 + PatchOffset)
                return $"passed {where}";
            DsLog.Warn($"AOT: Harmony self-test failed {where}: patch did not take (got {result})");
            return $"failed {where}";
        }
        catch (Exception e)
        {
            DsLog.Warn($"AOT: Harmony self-test failed {where}: {e}");
            return $"failed {where}";
        }
    }

    // "sts2.dll 120, GodotSharp.dll 3": assemblies with patched methods, most first.
    private static string PatchedAssemblies() =>
        string.Join(", ", Harmony.GetAllPatchedMethods()
            .GroupBy(method => method.Module.Name)
            .OrderByDescending(group => group.Count())
            .Select(group => $"{group.Key} {group.Count()}"));

    // Mono inlines bodies of up to this many IL bytes.
    private const int InlineLimit = 20;

    // Patched methods that AOT code compiled with inlining may hold
    // inlined copies of, which a detour misses: "Type.Method 12", ...
    private static string InlineCandidates() =>
        string.Join(", ", Harmony.GetAllPatchedMethods()
            .Select(method => (method, size: method.GetMethodBody()?.GetILAsByteArray()?.Length ?? int.MaxValue))
            .Where(entry => entry.size <= InlineLimit)
            .Select(entry => $"{entry.method.Module.Name}:{entry.method.DeclaringType?.Name}.{entry.method.Name} {entry.size}"));

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static int ProbeTarget(int value) => value + 1;

    private static void ProbePostfix(ref int __result) => __result += PatchOffset;

    private readonly record struct Range(ulong Start, ulong End);

    // "<start>-<end> r-xp <offset> <dev> <inode>   /path/sts2.dll.so", by file name.
    private static Dictionary<string, List<Range>> MappedImages()
    {
        var images = new Dictionary<string, List<Range>>();
        foreach (var line in File.ReadLines("/proc/self/maps"))
        {
            if (!line.EndsWith(ImageSuffix, StringComparison.Ordinal))
                continue;
            var dash = line.IndexOf('-');
            var space = line.IndexOf(' ');
            if (dash <= 0 || space <= dash)
                continue;

            var name = Path.GetFileName(line.Substring(line.LastIndexOf(' ') + 1));
            var range = new Range(
                Convert.ToUInt64(line.Substring(0, dash), 16),
                Convert.ToUInt64(line.Substring(dash + 1, space - dash - 1), 16));
            if (!images.TryGetValue(name, out var ranges))
                images[name] = ranges = new List<Range>();
            ranges.Add(range);
        }
        return images;
    }
}
