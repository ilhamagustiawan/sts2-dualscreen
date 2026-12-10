using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

namespace STS2DualScreen;

// P/Invoke into libsts2ds.so (launcher/app/src/main/cpp/sts2ds.c). Java loads
// the library before the engine starts; these calls bind to that copy.
internal static unsafe class DsNative
{
    private const string Lib = "libsts2ds.so";

    public const int PhaseDown = 0;
    public const int PhaseMove = 1;
    public const int PhaseUp = 2;
    public const int PhaseCancel = 3;

    [StructLayout(LayoutKind.Sequential)]
    public struct Touch
    {
        public int Id;
        public int Phase;
        public float X;
        public float Y;
    }

    [DllImport(Lib, EntryPoint = "ds_state")]
    private static extern int ds_state(int* outState);

    [DllImport(Lib, EntryPoint = "ds_poll_touches")]
    public static extern int PollTouches(Touch* touches, int max);

    [DllImport(Lib, EntryPoint = "ds_submit_frame")]
    public static extern int SubmitFrame(byte* rgba, int width, int height, int stride);

    /// <summary>Writes part of the surface at (x, y) in surface pixels, for Present; region is 0..3.</summary>
    [DllImport(Lib, EntryPoint = "ds_submit_region")]
    public static extern int SubmitRegion(byte* rgba, int width, int height, int stride, int x, int y, int region);

    /// <summary>Posts the regions written since the last call as one buffer (on the present thread, if on).</summary>
    [DllImport(Lib, EntryPoint = "ds_present")]
    public static extern int Present();

    /// <summary>Starts (true) or stops the native present thread; true if it runs.</summary>
    [DllImport(Lib, EntryPoint = "ds_present_thread")]
    private static extern int ds_present_thread(int on);

    public static bool PresentThread(bool on) => ds_present_thread(on ? 1 : 0) == 1;

    [DllImport(Lib, EntryPoint = "ds_aot_unlock")]
    private static extern void ds_aot_unlock();

    /// <summary>Makes the code of mapped AOT images writable for Harmony (aot.c).</summary>
    public static void AotUnlock() => ds_aot_unlock();

    [DllImport(Lib, EntryPoint = "ds_stats")]
    private static extern void ds_stats(long* outStats);

    [DllImport(Lib, EntryPoint = "ds_log_level")]
    private static extern void ds_log_level(int level, [MarshalAs(UnmanagedType.LPUTF8Str)] string message);

    /// <summary>Logs to logcat; libsts2ds drops levels above its own.</summary>
    public static void Log(DsLogLevel level, string message) => ds_log_level((int)level, message);

    [DllImport(Lib, EntryPoint = "ds_log_threshold")]
    private static extern int ds_log_threshold();

    /// <summary>The most detailed level libsts2ds was built to log (a <see cref="DsLogLevel"/>).</summary>
    public static int LogThreshold() => ds_log_threshold();

    [DllImport(Lib, EntryPoint = "ds_fault_install")]
    private static extern int ds_fault_install([MarshalAs(UnmanagedType.LPUTF8Str)] string dir);

    /// <summary>Records native aborts and exit() to dir/native-fault.log (fault.c); true if installed.</summary>
    public static bool FaultInstall(string dir) => ds_fault_install(dir) == 1;

    [DllImport(Lib, EntryPoint = "ds_trace_begin")]
    private static extern void ds_trace_begin(IntPtr name);

    [DllImport(Lib, EntryPoint = "ds_trace_end")]
    private static extern void ds_trace_end();

    // Each name is turned into UTF-8 once and kept: a marker every frame
    // must not allocate. Main thread only.
    private static readonly Dictionary<string, IntPtr> TraceNames = new();
    private static bool _traceOff;

    /// <summary>Opens an app trace section (Perfetto/systrace); pair it with TraceEnd on the same thread.</summary>
    public static void TraceBegin(string name)
    {
        if (_traceOff || name == null)
            return;
        try
        {
            if (!TraceNames.TryGetValue(name, out var utf8))
                TraceNames[name] = utf8 = Marshal.StringToCoTaskMemUTF8(name);
            ds_trace_begin(utf8);
        }
        catch (Exception)
        {
            // No libsts2ds, or one without the markers: tracing stays off.
            _traceOff = true;
        }
    }

    public static void TraceEnd()
    {
        if (_traceOff)
            return;
        try
        {
            ds_trace_end();
        }
        catch (Exception)
        {
            _traceOff = true;
        }
    }

    /// <summary>Ready, width, height, generation of the bottom-screen surface.</summary>
    public static (bool Ready, int Width, int Height, int Generation) State()
    {
        int* s = stackalloc int[4];
        ds_state(s);
        return (s[0] != 0, s[1], s[2], s[3]);
    }

    public static (long Posted, long Skipped, long Overflows) Stats()
    {
        long* s = stackalloc long[3];
        ds_stats(s);
        return (s[0], s[1], s[2]);
    }
}
