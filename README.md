# Slay the Spire 2 — Dual Screen

Play **Slay the Spire 2** on Android, across **both screens** of a dual-screen
handheld. The game runs on the top screen; the **run map** and your **draw,
discard, exhaust and deck piles** live on the lower touchscreen.

<p align="center">
  <img src="docs/images/thor.webp" width="480" alt="Slay the Spire 2 on an AYN Thor: a fight on the top screen, the draw pile on the lower one">
</p>

Built for the **AYN Thor**. The second screen is found through Android's
display API, not by device model, and with one screen the game plays as it
would anywhere else.

> The app ships none of the game's files, only its key art as the launcher
> backdrop. You need your own copy of Slay the Spire 2 on Steam; the app
> downloads it from your account.

## Screenshots

A fight on the AYN Thor. Top screen: the game. Lower screen: the run map,
or the draw pile one tap away.

<p align="center">
  <img src="docs/images/gameplay-top.webp" width="640" alt="Top screen: a fight with the hand of cards"><br>
  <img src="docs/images/gameplay-map.webp" width="316" alt="Lower screen: the run map with legend and drawing tools">
  <img src="docs/images/gameplay-piles.webp" width="316" alt="Lower screen: the draw pile">
</p>

## What it does

- **Steam sign-in** (QR code or password + Steam Guard), then the game is
  downloaded straight from your Steam library onto the device. The public
  beta branch by default, or Stable.
- **Steam Cloud saves**: newer saves are downloaded before you play and yours
  uploaded after, with a prompt when both sides changed.
- **Lower screen**
  - **Map**: the game's own map screen, always shown. Scroll it, read room
    tips and draw on it by touch.
  - **Draw / Discard / Exhaust / Deck**: the game's own pile views, updated
    live. The pile buttons on the top screen switch the lower screen instead
    of covering the fight.
- **Controller and touch** both work; the controller always drives the top
  screen.
- **Tuned for handhelds**: settings for frame pacing, refresh rate, particle
  density, warmups and more. See [docs/PERFORMANCE.md](docs/PERFORMANCE.md).

## Requirements

- An arm64 Android 8.0+ device. A second display is optional; the AYN Thor is
  the one it is built and tested on.
- Slay the Spire 2 in your Steam library, and room on the device for the game.

## Install

1. Download the APK from the
   [releases page](https://github.com/ilhamagustiawan/sts2-dualscreen/releases),
   or build it (below), and install it:
   `adb install -r sts2-dualscreen-<version>.apk`.
2. Open **STS2 Dual Screen**, **Log in to Steam**, then **Download game**.
3. **Launch game**.

The first launch prepares the game and takes longer; later ones start in
seconds.

## Building

On macOS:

```bash
make setup     # JDK 21, Android SDK/NDK, .NET 9, GNU bash/coreutils, dex2jar (no sudo)
make apk       # → dist/sts2-dualscreen-<version>.apk
make test
```

`make apk` first runs `tools/runtime/make-runtime.sh`, which downloads the
[Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher)
release APK (MIT) and takes its prebuilt engine runtime: the custom Godot 4.5.1
Mono engine, Mono, FMOD, spine-godot and the compatibility packs. The Godot Java
library comes from Maven Central.

It then rebuilds your game version's compatibility pack from source with the
patches in `tools/runtime/compat-patches/` (the combat VFX pool). That needs
your own `sts2.dll` once, pulled from the device after the game downloads:

```bash
mkdir -p g && adb pull /sdcard/Android/data/dev.sts2ds/files/depot/data_sts2_windows_x86_64/sts2.dll g/
make compat COMPAT_REF=g   # saved under .cache; later builds reuse it
```

`make apk COMPAT=release` skips this and ships the released pack as is.

The APK is signed with the Android debug key, or with your own key when
`STS2DS_KEYSTORE`, `STS2DS_KEYSTORE_PASSWORD`, `STS2DS_KEY_ALIAS` and
`STS2DS_KEY_PASSWORD` are set.

`scripts/build.sh` runs the tests and `make apk`. `scripts/release.sh [VERSION]
[NOTES_FILE]` publishes a release from your machine: it bumps the version,
builds, checks the APK is signed like the latest release, then asks before
pushing `main` and the tag and uploading the APK.

GitHub Actions (`.github/workflows/build.yml`) tests and builds every push
and pull request; it publishes nothing. CI has no `sts2.dll`, so its APKs
carry the released compat pack, without the VFX pool.

### Development

```bash
make dev-apk   # → dist/sts2-dualscreen-<version>-dev.apk, debuggable
make dev       # dev-apk, install, launch, follow the log
make debug-apk # → dist/sts2-dualscreen-<version>-debug.apk, dev plus per-event detail
make logcat    # follow the log
make compat COMPAT_REF=<dir with sts2.dll>   # rebuild the game's compat target with the VFX pool
make aot       # AOT-compile the assemblies staged on the device; make aot-remove undoes it
```

`make aot` is an experiment: it compiles the device's managed assemblies
ahead of time with Mono's `mono-aot-cross` (downloaded from NuGet) and pushes
the images to a dev or debug build. See [docs/NATIVE.md](docs/NATIVE.md).

The dev and debug builds are debuggable, so `adb shell run-as dev.sts2ds`
reaches the app's files (logs, saves, `dualscreen_overrides.json`). They share
a package name with the release build but not its debuggable flag: uninstall
one before installing the other.

## Logs and bug reports

The release build has no Log screen and records warnings and failures only.
To report a problem, reproduce it with the dev build (`make dev-apk`: startup
steps, settings) or the debug build (`make debug-apk`: also per-event detail
and performance stats).

Their **Logs** button shows the launcher and game logs and can share, save or
copy them. They hold no account name, Steam ID or token. Attach them to an
issue together with your device and game version.

## How it works

```
LauncherActivity  ──  sign in → download depot → GamePrep → GodotApp
GodotApp (top screen)  ─ custom Godot engine ─ STS2Mobile.dll (our entry shim)
                                                 ├─ Sts2MobileLauncher compat pack
                                                 └─ STS2DualScreen.dll ─┐
DualScreenController ─ Presentation on display 2 ◄─ libsts2ds.so ◄───────┘
```

See [docs/DUALSCREEN.md](docs/DUALSCREEN.md) for the design and its known
limits, and [docs/PERFORMANCE.md](docs/PERFORMANCE.md) for performance and its
settings.

## Licence and credits

MIT — see [LICENSE](LICENSE).

- [SilksongAndroid](https://github.com/jakobkhansen/SilksongAndroid) (MIT) by
  jakobkhansen: the launcher, Steam sign-in, depot download, cloud saves and
  the second-screen touch handling are adapted from it.
- [Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher)
  (MIT) by ModinMobileSTS: the Android engine runtime, its compatibility pack
  and launch staging rules.

Slay the Spire 2, its key art (the launcher backdrop) and the game shown in
the screenshots are © Mega Crit.
This is an unofficial fan project, not
affiliated with or endorsed by Mega Crit.
