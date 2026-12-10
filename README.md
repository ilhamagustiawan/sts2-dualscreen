# Slay the Spire 2 — Dual Screen

Play **Slay the Spire 2** on Android, across **both screens** of a dual-screen
handheld such as the **AYN Thor**. The game runs on the top screen; the **run
map** and your **card piles** live on the lower touchscreen.

<p align="center">
  <img src="docs/images/thor.webp" width="480" alt="Slay the Spire 2 on an AYN Thor: a fight on the top screen, the draw pile on the lower one">
</p>

> You need your own copy of Slay the Spire 2 on Steam: the app downloads it
> from your account and ships none of the game's files.

## Screenshots

<p align="center">
  <img src="docs/images/gameplay-top.webp" width="640" alt="Top screen: a fight with the hand of cards"><br>
  <img src="docs/images/gameplay-map.webp" width="316" alt="Lower screen: the run map with legend and drawing tools">
  <img src="docs/images/gameplay-piles.webp" width="316" alt="Lower screen: the draw pile">
</p>

## Features

### Lower screen

- **Five tabs** along the bottom: Map, Draw Pile, Discard Pile, Exhausted
  Cards and Deck, each with a live card count.
- **Map**: a live copy of the run's map, always shown. Scroll it 1:1 with
  flings (two fingers scroll anywhere), read room tips, and draw on it with
  the game's pen and eraser. Drawings are shared with the top map and saved
  with the run. Travel stays on the top screen.
- **Piles and deck**: the game's own card views, updated as cards move. A
  fight opens on the draw pile; after it, the screen returns to the map.
- **Looks like the game**: its icons, font, names and animations.
- **Touch only**: the controller always drives the top screen, which stays
  the stock game.

### Launcher and Steam

- **Steam sign-in** by QR code or password + Steam Guard.
- **Download from your library**: the public beta branch by default, or
  Stable. Downloads resume, and updates fetch only the files that changed.
- **Steam Cloud saves**: synced before and after you play, with a prompt
  when both sides changed.

### Performance

- **Light lower screen**: it redraws only what changed, on its own thread,
  spread across frames, and hidden tabs pause.
- **Fewer combat stutters**: combat code compiled while loading, effects
  pre-warmed per room and reused within it, assets preloaded, and compiled
  shaders kept between sessions.

## Install

1. Install the APK from the
   [releases page](https://github.com/ilhamagustiawan/sts2-dualscreen/releases).
2. Open **STS2 Dual Screen**, **Sign in to Steam**, then **Download game**.
3. **Play**. The first launch takes longer.

## Building

On macOS:

```bash
make setup     # JDK 21, Android SDK/NDK, .NET 9, GNU bash/coreutils, dex2jar (no sudo)
make apk       # → dist/sts2-dualscreen-<version>.apk
make test
```

`make apk` takes the engine runtime from the
[Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher)
release APK, then rebuilds the game's compatibility pack with the patches in
`tools/runtime/compat-patches/`. That needs your own `sts2.dll` once, pulled
from the device after the game downloads:

```bash
mkdir -p g && adb pull /sdcard/Android/data/dev.sts2ds/files/depot/data_sts2_windows_x86_64/sts2.dll g/
make compat COMPAT_REF=g   # saved under .cache; later builds reuse it
```

`make apk COMPAT=release` skips this and ships the released pack as is.
The APK is signed with the debug key unless `STS2DS_KEYSTORE`,
`STS2DS_KEYSTORE_PASSWORD`, `STS2DS_KEY_ALIAS` and `STS2DS_KEY_PASSWORD` are set.

### Development

```bash
make dev-apk   # → dist/sts2-dualscreen-<version>-dev.apk, debuggable
make dev       # dev-apk, install, launch, follow the log
make debug-apk # → dist/sts2-dualscreen-<version>-debug.apk, dev plus per-event detail
make logcat    # follow the log
make aot       # experimental: AOT-compile on the device, see docs/NATIVE.md
```

Dev and debug builds are debuggable (`adb shell run-as dev.sts2ds`). They
share the release build's package name but not its debuggable flag: uninstall
one before installing the other.

## Logs and bug reports

The release build logs warnings only. To report a problem, reproduce it with
the dev or debug build, open **Logs**, share them (they hold no account name,
Steam ID or token) and attach them to an issue with your device and game
version.

## How it works

```
LauncherActivity  ──  sign in → download depot → GamePrep → GodotApp
GodotApp (top screen)  ─ custom Godot engine ─ STS2Mobile.dll (our entry shim)
                                                 ├─ Sts2MobileLauncher compat pack
                                                 └─ STS2DualScreen.dll ─┐
DualScreenController ─ Presentation on display 2 ◄─ libsts2ds.so ◄───────┘
```

Design and limits: [docs/DUALSCREEN.md](docs/DUALSCREEN.md). Performance and
settings: [docs/PERFORMANCE.md](docs/PERFORMANCE.md).

## Licence and credits

MIT — see [LICENSE](LICENSE).

- [SilksongAndroid](https://github.com/jakobkhansen/SilksongAndroid) (MIT) by
  jakobkhansen: the launcher, Steam sign-in, depot download, cloud saves and
  the second-screen touch handling are adapted from it.
- [Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher)
  (MIT) by ModinMobileSTS: the Android engine runtime, its compatibility pack
  and launch staging rules.

Slay the Spire 2, its key art (the launcher backdrop) and the game shown in
the screenshots are © Mega Crit. This is an unofficial fan project, not
affiliated with or endorsed by Mega Crit.
