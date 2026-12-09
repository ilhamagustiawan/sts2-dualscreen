# Native code (AOT)

Status: **planned, not started.** Nothing here ships yet; the game runs as it
always has, its C# compiled by Mono's JIT as it goes.

## Why

The game's managed code (`sts2.dll`, its dependencies, the .NET class library,
GodotSharp, the compat pack and ours) is IL. The engine's Mono 9.0.7 compiles
each method the first time it runs, on the main thread. That is one of the
first-use costs in [PERFORMANCE.md](PERFORMANCE.md): a new card, relic, event
or enemy pays for its code the first time it appears. Combat warmup hides part
of it, at the cost of load time.

Ahead-of-time (AOT) compilation turns that IL into an arm64 shared library per
assembly (`sts2.dll.so`) before the game starts. Mono loads it beside the
assembly and only JITs what the image does not cover. The aim is fewer
first-use hitches and a faster start, with the JIT still there for everything
else: Harmony, generics the image lacks, mods.

## How this differs from SilksongAndroid

SilksongAndroid compiles the whole game to native code on the phone: Unity's
IL2CPP turns the depot's IL into C++, and a clang fetched from Termux compiles
that into `libil2cpp.so`, which the stock Unity engine loads in place of a
shipped one. Nothing is left as IL, so nothing is patched at run time and mods
are woven in before the compile.

Godot has no IL2CPP. The equivalent here is Mono's own AOT compiler,
`mono-aot-cross`, which Microsoft publishes on NuGet for android-arm64 targets
in every runtime version, 9.0.7 included, hosted on macOS, Linux, Windows and
**linux-musl-arm64**. That last one can run on the phone. Mono keeps its JIT in
this mode ("normal" AOT, not full AOT), so Harmony and the compat pack keep
working, with one open question below.

What carries over from SilksongAndroid (MIT, credited in the README when used):
build steps gated on a record of their inputs, the compiler in a process of its
own, and tool binaries run from the app's native library directory.

## Open questions

Each of these can stop the plan; the probe answers them before anything else
is built.

1. **Is the runtime's Mono stock 9.0.7?** An AOT image is checked against the
   runtime that loads it: file format version, GC, and the GUID of every
   assembly it was compiled against. The engine's `libmonosgen-2.0.so` comes
   prebuilt from Sts2MobileLauncher. If it is 9.0.7 with no changes to
   object layout or AOT format, the published compiler fits. If not, this
   plan needs that compiler built from the same source, which we don't have.
2. **Does the engine load AOT images, and from where?** Mono in normal mode
   looks for `<assembly path>.so` when it loads an assembly. The custom Godot
   host may set another mode or path. Mono's own log (`MONO_LOG_LEVEL=debug`,
   `MONO_LOG_MASK=aot`) says which images it tried and why it refused them.
3. **Can Harmony detour an AOT-compiled method?** A detour writes a jump into
   the method's code. For JIT code that is anonymous memory; for AOT code it is
   a file mapping, and Android's SELinux policy may refuse making that
   writable (`execmod`). If it does, patched methods must stay out of the
   image (see "Patched methods" below).
4. **Does the musl compiler run under Android's seccomp filter?**
   SilksongAndroid found that a glibc .NET dies on Android at its first
   syscall bionic never makes. musl makes fewer such calls, but it has to be
   tried.
5. **Is the gain worth it?** Mono's non-LLVM AOT code is about as fast as its
   JIT code once warm; the win is in first use and start-up. Measure before
   building the on-device half.

## Plan

### Probe

On a dev build and a Mac, no app changes beyond logging:

- Compare the runtime's `libmonosgen-2.0.so` and `dotnet_bcl` with the
  official `Microsoft.NETCore.App.Runtime.Mono.android-arm64` 9.0.7: version
  strings, exported `mono_aot_*` symbols, assembly MVIDs.
- AOT-compile our own `STS2Mobile.dll` with the 9.0.7 `mono-aot-cross`
  (osx-arm64 host) and the NDK's assembler and linker, push the `.so` beside
  the DLL, start the game with the Mono AOT log on and read what it says.
- In the same build, Harmony-patch one method of that image and see whether
  the detour holds or SELinux refuses it.
- Run the linux-musl-arm64 `mono-aot-cross` on the device through musl's
  loader, from the app's native library directory, on one small assembly.

Done when each open question has a yes or no in this document.

### Host AOT, for development

`make aot`: a script in `tools/aot/` that pulls the staged assemblies from a
dev build (`run-as`), compiles each with the host's `mono-aot-cross` 9.0.7,
links with the NDK, and pushes the images back. Like `make compat`, it works
on the developer's own game files and nothing it makes is committed or put in
an APK.

Measure with the method in [PERFORMANCE.md](PERFORMANCE.md): time to the main
menu, first fight's first turn, frame-time spikes on first sight of new cards
and enemies, with and without images, and with LLVM on and off. Stop here if
the gain is small.

### AOT images in the APK

Compile, at `make apk` time, what we may redistribute: the .NET class library
(MIT), GodotSharp (MIT), Harmony and MonoMod (MIT), and our own assemblies.
They are keyed to the runtime's `libmonosgen` hash, which `make-runtime.sh`
already records, so a new runtime rebuilds them. `GamePrep` stages them beside
their assemblies, or where the probe found Mono looks.

This alone may cover much of the start-up cost, with no compiler on the phone.

### AOT on the device

The game's own assemblies are the copyrighted part, so, like SilksongAndroid's
`libil2cpp.so`, their images are made on the device from the user's own copy
and never leave it.

- **Toolchain in the APK.** `mono-aot-cross` (linux-musl-arm64), musl's loader,
  `libc++`, `libgcc_s`, an assembler and a linker, packed as `lib*.so` so they
  land in the native library directory, the one place an app targeting API 29
  and above may execute files from (`extractNativeLibs` is already on). The
  app keeps targeting API 35; SilksongAndroid's alternative, targeting API 28
  so downloaded tools can run, is not taken. LLVM (`llc`, `opt`, 57 MB each)
  stays out unless the host build shows it pays.
- **A process of its own.** The compiler runs in an `:aot` service, so the
  launcher survives a crash and a cancel can kill it.
- **When it runs.** After a download or game update, behind a progress bar in
  the launcher ("Optimising game"), cancellable and resumable. One assembly at
  a time, each with a stamp of what it was built from: assembly SHA-256,
  runtime hash, compiler version, and the patched-method list. A stamp that
  doesn't match means that image is rebuilt; an image without a stamp is
  deleted.
- **Patched methods.** If the probe shows detours on AOT code fail, the game
  JIT-runs once, the compat pack's and our Harmony targets are recorded
  (`Harmony.GetAllPatchedMethods`), and the images are built from an AOT
  profile of every other method. Mods change the list and so trigger a
  rebuild. Inlining of a patched method into an AOT caller is the same risk the
  JIT already has.
- **Fallback.** Any failure deletes that image and the game runs as today.
  A setting turns AOT off; it starts off until it has been played on.

### Finish

Settings and logs as in [DUALSCREEN.md](DUALSCREEN.md) (Warn only on
failure), JVM tests for the stamps and invalidation, CI building the
redistributable images, and this document and PERFORMANCE.md updated with
what was measured.

## Not taken

- **IL2CPP or a C++ conversion.** Unity-only, and the engine expects IL.
- **.NET NativeAOT.** A CoreCLR feature; the engine hosts Mono.
- **Full AOT (no JIT).** Breaks Harmony, the compat pack and mods.
- **Building images on a PC and shipping them.** They are compiled from the
  game, so they cannot be redistributed. `make aot` exists for development
  only.
