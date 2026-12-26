# Development

How the app is put together, how to build it, and how to debug and release it.

## How it works

```
LauncherActivity  ──  sign in → download depot → GamePrep → GodotApp
GodotApp (top screen)  ─ custom Godot engine ─ STS2DsEntry (our entry shim)
                                                 ├─ Sts2MobileLauncher compat pack
                                                 └─ STS2DualScreen.dll ─┐
DualScreenController ─ Presentation on display 2 ◄─ libsts2ds.so ◄───────┘
```

1. The **launcher** signs in to Steam, downloads the game's depot, syncs
   Steam Cloud saves and stages the files the engine needs (`GamePrep`).
2. **GodotApp** starts the custom Godot 4.5.1 C# engine on the top screen, on
   CoreCLR 11 or Mono 9 ([Runtimes](#runtimes)).
   Its hard-wired entry assembly, `STS2Mobile.dll`, is ours: it loads the
   compat pack in its own AssemblyLoadContext, forwards both entry points to
   it, then starts `STS2DualScreen.dll`.
3. **STS2DualScreen** hooks the game with Harmony and renders the lower
   screen into SubViewports. It finds game types by name at runtime, so it
   builds without the game's `sts2.dll`.
4. **libsts2ds** takes those frames and posts them to the second display's
   surface, and queues its touches back to C#.

The lower screen's design: [DUALSCREEN.md](DUALSCREEN.md). Frame costs and
settings: [PERFORMANCE.md](PERFORMANCE.md). Mono AOT experiment:
[NATIVE.md](NATIVE.md).

## Layout

| Path | What |
|---|---|
| `launcher/` | Gradle project (`:app`, package `dev.sts2ds`) |
| `launcher/app/src/main/kotlin/dev/sts2ds/launcher/` | launcher, Steam (JavaSteam), download, cloud saves, `GamePrep` |
| `launcher/app/src/main/java/com/godot/game/GodotApp.java` | the game activity; the compat pack calls static methods on this class by name |
| `launcher/app/src/main/java/dev/sts2ds/dualscreen/` | the Presentation on the second display |
| `launcher/app/src/main/cpp/` | `libsts2ds`: surface blit, touch queue, performance hint |
| `managed/STS2DsEntry/` | the entry shim, built as an assembly named `STS2Mobile` |
| `managed/STS2DualScreen/` | the lower screen |
| `tools/runtime/` | runtime extraction, engine and Mono build, compat pack rebuild |
| `scripts/` | `build.sh`, `release.sh` |

C# rules: no compile-time reference to `sts2.dll` (types by name through
`AccessTools`), and no Godot subclasses (the assembly is built without the
source generators): use `SceneTree.ProcessFrame` and signals.

## Building

On macOS:

```bash
make setup     # JDK 21, Android SDK/NDK, .NET 9, GNU bash/coreutils, dex2jar (no sudo)
make apk       # → dist/sts2-dualscreen-<version>.apk
make test
```

`make apk` first runs `tools/runtime/make-runtime.sh`, which downloads the
[Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher)
release APK and takes its prebuilt runtime: the custom Godot 4.5.1 Mono
engine, Mono, FMOD, spine-godot and the compat packs. The Godot Java library
comes from Maven Central.

It then rebuilds your game version's compat pack from source with the
patches in `tools/runtime/compat-patches/` (the VSync default).
That needs your own `sts2.dll` and `Steamworks.NET.dll` once per
game version, pulled from the device after the game downloads:

```bash
D=/sdcard/Android/data/dev.sts2ds/files/depot/data_sts2_windows_x86_64
mkdir -p g && adb pull $D/sts2.dll g/ && adb pull $D/Steamworks.NET.dll g/
make compat COMPAT_REF=g   # saved under .cache; later builds reuse it
```

`make apk COMPAT=release` skips this and ships the released pack as is.

It also builds Godot 4.5.1 and Mono 9.0.7 from source with Sts2MobileLauncher's
performance patches, in place of the prebuilt pair (`make engine`: sources
pinned, into `.cache`; a few minutes the first time, seconds after).
The same step adds CoreCLR 11.0.1 from NuGet (`stage-coreclr.py`).
`make apk ENGINE=release` keeps the prebuilt pair, which has only Mono; run
`make runtime` first if a source-built one is staged.

Every APK also carries the AOT toolchain the app runs on the device
(`make toolchain`: NuGet and Alpine packages, pinned, into `.cache`; see
[NATIVE.md](NATIVE.md#aot-on-the-device)).

The APK is signed with the Android debug key, or with your own when
`STS2DS_KEYSTORE`, `STS2DS_KEYSTORE_PASSWORD`, `STS2DS_KEY_ALIAS` and
`STS2DS_KEY_PASSWORD` are set.

Never commit game files or the extracted runtime (see `.gitignore`).

## Runtimes

The APK carries two .NET runtimes, as Sts2MobileLauncher's dual builds do. A
process loads one, picked by the Game runtime setting: CoreCLR 11 (default) or
Mono 9.

```
                     CoreCLR                           Mono
class library        dotnet_bcl + dotnet_coreclr       dotnet_bcl
native half          libSystem.*.so                    libmono9_System.*.so
our entry            STS2DsEntry.dll                   STS2Mobile.dll
compat pack          STS2Mobile.dll                    STS2AndroidPortCompat.dll
sts2.dll             copy marked ARM64                 as downloaded
AOT images           none                              yes
```

- **Names.** CoreCLR refuses a DLL whose file and assembly names differ, so the
  entry has its own name there. `engine-patches/godot-entry.patch` makes the
  engine open it when staged.
- **ARM64 mark.** CoreCLR refuses the game's x64-marked DLLs, though they hold
  only IL. `Arm64Image` changes the mark on the staged copy.
- **Languages.** Android hides its ICU libraries, so CoreCLR runs without
  culture data and calls every language `iv`, which breaks the game's plural
  texts. `DsCultures` gives the game's cultures their language back. Numbers
  and dates keep the invariant format.
- **Switching** empties `.godot/mono/publish/arm64` and stages it again.
- **Fallback.** A compat target must list `coreclr` in `supported_runtimes`.
  Targets `make compat` rebuilds do; the release's, and so CI's APKs, run on
  Mono. Rebuild each game version you want on CoreCLR with its own
  `COMPAT_REF`.

## Dev and debug builds

```bash
make dev-apk   # → dist/sts2-dualscreen-<version>-dev.apk, debuggable
make dev       # dev-apk, install, launch, follow the log
make debug-apk # → dist/sts2-dualscreen-<version>-debug.apk, dev plus per-event detail
make logcat    # follow the log
make aot       # AOT-compile on this Mac and push the images (NATIVE.md); make aot-remove undoes it
```

Dev and debug builds are debuggable, so `adb shell run-as dev.sts2ds` reaches
the app's files: logs, saves, `dualscreen_overrides.json`. They share the
release build's package name but not its debuggable flag: uninstall one
before installing the other.

## Logs

| Build | Level | Lines |
|---|---|---|
| release | Warn | failures, missing hooks, degraded behaviour |
| dev | Info | startup milestones, modes picked, decisions |
| debug | Debug | per-event detail, perf stats, hitches |

Dev and debug builds have a **Logs** button in the launcher that shows,
shares, saves or copies the launcher and game logs. They hold no account
name, Steam ID or token. For a bug report, reproduce with one of them and
attach the logs with your device and game version.

## Releasing

`scripts/build.sh` runs the tests and `make apk`.

`scripts/release.sh [VERSION] [NOTES_FILE]` publishes a release from your
machine: it bumps the version, builds, checks the APK is signed like the
latest release, then asks before pushing `main` and the tag and uploading
the APK.

GitHub Actions (`.github/workflows/build.yml`) tests and builds every push
and pull request; it publishes nothing. CI has no `sts2.dll`, so its APKs
carry the released compat pack, without that patch.
