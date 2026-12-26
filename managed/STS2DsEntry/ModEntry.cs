using System;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Runtime.Loader;

namespace STS2Mobile;

// The engine's entry point, shimmed.
//
// The custom Godot engine opens this file and calls STS2Mobile.ModEntry:
// first InitializeGodotSharp (GodotSharp's native interop), then Apply
// (Harmony patches, before the game's own startup). On Mono it is staged as
// STS2Mobile.dll, the one name the prebuilt engine opens; on CoreCLR, which
// wants file and assembly names to agree, as STS2DsEntry.dll. Its assembly name
// is STS2DsEntry either way, so the Sts2MobileLauncher compat pack, staged next
// to it, can be loaded into the default context under its own name,
// STS2Mobile. That matters:
// Harmony's generated patch wrappers reference the compat pack by assembly
// name, and an earlier version that loaded it into a separate context had
// every wrapper resolve to this shim instead and fail.
//
// The compat pack is used unmodified. After it has run, the dual-screen layer
// starts. A failure there is logged and leaves the game single-screen.
public static class ModEntry
{
    // The compat pack's file on Mono, where this one is STS2Mobile.dll, and on CoreCLR.
    private const string MonoCompatFile = "STS2AndroidPortCompat.dll";
    private const string CoreClrCompatFile = "STS2Mobile.dll";
    private static Type _compatEntry;
    private static bool _applied;

    [UnmanagedCallersOnly]
    public static int InitializeGodotSharp(
        IntPtr godotDllHandle,
        IntPtr outManagedCallbacks,
        IntPtr unmanagedCallbacks,
        int unmanagedCallbacksSize
    )
    {
        try
        {
            var entry = CompatEntry();
            unsafe
            {
                var fn = (delegate* unmanaged<IntPtr, IntPtr, IntPtr, int, int>)
                    EntryPointer(entry, "InitializeGodotSharp");
                return fn(godotDllHandle, outManagedCallbacks, unmanagedCallbacks, unmanagedCallbacksSize);
            }
        }
        catch (Exception e)
        {
            Log($"compat InitializeGodotSharp failed: {e}");
            return 0;
        }
    }

    [UnmanagedCallersOnly]
    public static void Apply()
    {
        if (_applied)
            return;
        _applied = true;
        UnlockAotImages();
        try
        {
            unsafe
            {
                var fn = (delegate* unmanaged<void>)EntryPointer(CompatEntry(), "Apply");
                fn();
            }
        }
        catch (Exception e)
        {
            Log($"compat Apply failed: {e}");
        }

        try
        {
            STS2DualScreen.DsEntry.Init();
        }
        catch (Exception e)
        {
            Log($"dual screen failed to start, continuing single-screen: {e}");
        }
    }

    // Makes the code of AOT images (docs/NATIVE.md) writable for Harmony.
    // Without images it does nothing.
    [DllImport("libsts2ds.so", EntryPoint = "ds_aot_unlock")]
    private static extern void ds_aot_unlock();

    private static void UnlockAotImages()
    {
        try
        {
            ds_aot_unlock();
        }
        catch (Exception e)
        {
            Log($"AOT images not unlocked: {e.Message}");
        }
    }

    private static Type CompatEntry()
    {
        if (_compatEntry != null)
            return _compatEntry;
        // Assembly.Location is empty on this engine; see DsPaths.
        var path = Path.Combine(STS2DualScreen.DsPaths.PublishDir, MonoCompatFile);
        if (!File.Exists(path))
            path = Path.Combine(STS2DualScreen.DsPaths.PublishDir, CoreClrCompatFile);
        var assembly = AssemblyLoadContext.Default.LoadFromAssemblyPath(path);
        _compatEntry = assembly.GetType("STS2Mobile.ModEntry", throwOnError: true);
        if (STS2DualScreen.DsLog.Enabled(STS2DualScreen.DsLogLevel.Info))
            Log($"compat pack loaded: {assembly.FullName} from {path}");
        return _compatEntry;
    }

    private static IntPtr EntryPointer(Type type, string name)
    {
        var method = type.GetMethod(name, BindingFlags.Public | BindingFlags.Static)
            ?? throw new MissingMethodException(type.FullName, name);
        return method.MethodHandle.GetFunctionPointer();
    }

    internal static void Log(string message) => Console.Error.WriteLine($"[STS2DualScreen] {message}");

}
