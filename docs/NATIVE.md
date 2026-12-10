# Native code (AOT)

Status: **probing.** `make aot` builds images on a Mac and pushes them to a
dev build on the device (see [Host AOT](#host-aot-make-aot)); the device run
that answers questions 1 to 3 is next. Nothing ships: release builds run as
they always have, their C# compiled by Mono's JIT as it goes.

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

### Answers so far

1. **Close enough, so far.** The runtime's `libmonosgen-2.0.so` is not the
   published binary: it was rebuilt from 9.0.x source with another clang and
   carries no commit stamp. But it reports 9.0.7.0, exports the same 1322
   symbols, and expects AOT file format 186, as stock 9.0.7 does. Its class
   library (`dotnet_bcl`) is the stock 9.0.7 one: all 169 framework
   assemblies, `System.Private.CoreLib` included, are byte for byte those of
   `Microsoft.NETCore.App.Runtime.Mono.android-arm64` 9.0.7, so their MVIDs
   match. The compiler does not stamp images with its build string by
   default, so the missing stamp does not matter. On the Thor, Mono takes
   all 200 images and none of its asserts fire. One link flag matters: lld
   relaxes `adrp`+`add` into `nop`+`adr` in the PLT entries, which Mono
   rewrites at run time and asserts on, so images link with `--no-relax`.
2. **Not by itself.** Mono looks for an assembly's image at
   `<image name>.so`. The engine's Android preload hook (Godot's
   `load_assembly_from_pck`) opens each assembly from memory under its bare
   file name, so Mono asks the linker for `sts2.dll.so`, which searches only
   the APK's native library directory. This host has no way to pass Mono an
   AOT path either (`--aot-path` and `MONO_ENV_OPTIONS` only apply to
   `mono_main`). Dev and debug builds therefore register a Mono dl fallback
   (`mono_dl_fallback_register`) before the engine starts; when the linker
   fails, it opens `<publish dir>/<name>.dll.so` instead. Assemblies loaded
   by path (CoreLib, the compat pack) get their image from Mono directly.
3. **Yes, once the code is writable.** MonoMod's Android backend writes a
   detour straight into the method's code without `mprotect`, as Mono's JIT
   code is writable; into an image's read-only text that write faults, and
   the process dies a moment later with an unrelated-looking JNI abort. The
   dev build makes each image's code segments RWX when it is mapped (the dl
   fallback) and again before any Harmony patch (`ds_aot_unlock`, called by
   the entry shim and the dual-screen layer). No SELinux denial on the Thor
   (whose policy is permissive; an enforcing one may refuse `execmem` here).
   A detour misses copies inlined into callers, so the assemblies the game's
   patches touch compile with `-O=-inline` (`AOT_NOINLINE`).
4. Not tried in this step.
5. **Start-up, yes.** Main menu 10.3 s with no images, 8.3 s with all of
   them (dev build, one launch each). Play is smoother but still hitches;
   not yet measured with the debug build.

## Host AOT (`make aot`)

For development, on the developer's own device. Images of the game's
assemblies are made from the game: never commit them or put them in an APK.

```bash
make aot                          # every staged assembly, about 200
make aot AOT_ONLY="STS2Mobile.dll STS2DualScreen.dll"
make aot AOT_LLVM=1               # Mono's LLVM backend
make aot AOT_LOG=1                # and Mono's AOT log, next launch on
make aot-remove                   # delete the images: JIT only again
```

`tools/aot/make-aot.sh` needs a dev or debug build on adb that has launched
the game once (so `GamePrep` has staged the assemblies). It:

1. downloads `mono-aot-cross` 9.0.7 for the host from NuGet
   (`Microsoft.NETCore.App.Runtime.AOT.<host>.Cross.android-arm64`) into
   `.cache/aot`;
2. pulls `files/.godot/mono/publish/arm64/*.dll` with `run-as`, and compiles
   against those, the assemblies the device loads (an image is checked
   against the GUID of every assembly it references);
3. compiles each to assembly (`--aot=asmonly`, normal mode: the JIT stays for
   what the image lacks), assembles it with the NDK's clang and links it with
   `ld.lld -shared` into `<name>.dll.so`, all CPUs at once; native Windows
   DLLs from the depot are skipped;
4. pushes the images beside their DLLs.

`GamePrep` never deletes or overwrites `*.dll.so`: it only removes game files
it staged and `sts2*.dll`/`.json`. When it restages a changed DLL (a new APK,
a game update), Mono refuses that DLL's old image ("doesn't match assembly")
and JITs it; run `make aot` again.

What the build logs (logcat tag `STS2DualScreen`), only when the publish dir
holds images:

- dev: at the main menu, `AOT: <n> of <m> images mapped`. Mapped means Mono
  kept the image (it unmaps those it refuses), read from `/proc/self/maps`.
  Also which assemblies Harmony patched (the default `AOT_NOINLINE`), and the
  patched methods small enough to be inlined.
- with `AOT_SELFTEST=1`: the same line ends `Harmony self-test passed on AOT
  code`. The self-test patches a `NoInlining` method of `STS2DualScreen.dll`
  with a Harmony postfix and checks the result; "on AOT code" means the
  method's code was in the image. A failure warns with the exception.
- debug: also which images are mapped, and which not (yet).
- with `AOT_LOG=1`: Mono's own log, tag `Mono`: `AOT: image '…' found`,
  `… is unusable: <reason>`, and a line for every method it takes from an
  image. Leave it off when measuring.

### Testing on the device

With the Thor on adb and a dev build installed (`make dev-apk`; installing it
over the release build needs an uninstall first, which deletes the game files
and local saves):

1. Launch the game to the main menu once, then close it.
2. Our assemblies first:
   `make aot AOT_ONLY="STS2Mobile.dll STS2DualScreen.dll" AOT_LOG=1`.
   Launch with `adb logcat -v time -s STS2DualScreen Mono DEBUG` running.
   If it aborts at start, save the log and `make aot-remove`.
3. Everything: `make aot AOT_LOG=1`, launch, play a fight.
4. `make aot-remove`, launch: the AOT lines are gone and the game runs as
   before.

Send back the logs of steps 2 and 3, and from step 3 also
`adb logcat -d | grep -i avc | grep -i sts2ds` (SELinux denials, such as
`execmod`, if the self-test failed).

### Measuring

With the debug build (`make debug-apk`; it installs over the dev build), as
in [PERFORMANCE.md](PERFORMANCE.md), with no `AOT_LOG`. For each of: no
images (`make aot-remove`), `make aot`, `make aot AOT_LLVM=1`:

1. Force-stop the app, `adb logcat -c`, then
   `adb logcat -v time -s STS2DualScreen > aot-<case>.log`.
2. Launch and wait for `main menu ready <ms> ms after engine start`: the
   time to the main menu. Take it from three launches.
3. Start the same run (same character, the first fight), play its first turn
   and the next two fights.
4. From the log: `hitch` lines in the first fight's first turn, the stats
   lines' `hitches=` and frame maximum, and the hitches with no compiles or
   GC counts, when new cards and enemies first appear (most of those are
   JIT).

Send back the three logs.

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

Built: [`make aot`](#host-aot-make-aot). Measure as described there; stop here
if the gain is small.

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
