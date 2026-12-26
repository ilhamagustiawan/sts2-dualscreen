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

- **Card tabs** along the bottom: Draw Pile, Discard Pile, Exhausted Cards and
  Deck, each with a live card count. **Map** sits in the top-left corner.
- **Map**: a live copy of the run's map, always shown. Scroll it 1:1 with
  flings (two fingers scroll anywhere), read room tips, and draw on it with
  the game's pen and eraser. Drawings are shared with the top map and saved
  with the run. Travel stays on the top screen.
- **Piles and deck**: the game's own card views, updated as cards move. Tap a
  card for its detail: full size, tips, upgrade view, arrows to the next. A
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
- **Local multiplayer**: host, or join by IP address, over the same network.
  Player ID, player limit and mod list are in Settings.

### Performance

- **Light lower screen**: it redraws only what changed, on its own thread,
  spread across frames, and hidden tabs pause.
- **Fewer combat stutters**: combat code compiled while loading, effects
  pre-warmed per room and reused within it, assets preloaded, and compiled
  shaders kept between sessions.
- **Native code**. The launcher compiles the game on your handheld before
  you play. A full build takes about half a minute on the Thor.
  Later launches reuse the compiled files. You can turn compilation off in Settings.

## Install

1. Install the APK from the
   [releases page](https://github.com/ilhamagustiawan/sts2-dualscreen/releases).
2. Open **STS2 Dual Screen**, **Sign in to Steam**, then **Download game**.
3. **Play**. The first launch takes longer: the app compiles the game's code
   first.

## Bug reports

Reproduce the problem with a dev or debug build, share its logs from the
launcher's **Logs** button, and attach them to an issue with your device and
game version. See [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md#logs).

## Development

Building, debugging, releasing and how it works:
[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).

## Licence and credits

MIT — see [LICENSE](LICENSE).

- [SilksongAndroid](https://github.com/jakobkhansen/SilksongAndroid) (MIT) by
  jakobkhansen: the launcher, Steam sign-in, depot download, cloud saves and
  the second-screen touch handling are adapted from it.
- [Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher)
  (MIT) by ModinMobileSTS: the Android engine runtime, its compatibility pack,
  the performance patches for Godot and Mono, launch staging rules, and the
  settings layout and multiplayer options.
- [Godot](https://github.com/godotengine/godot) (MIT) and Mono from
  [dotnet/runtime](https://github.com/dotnet/runtime) (MIT), built from source
  with those patches. Their licences are in the APK (`assets/native-licenses`).
- CoreCLR 11.0.1 from [dotnet/runtime](https://github.com/dotnet/runtime) (MIT)
  and [MonoMod](https://github.com/MonoMod/MonoMod) (MIT), staged as in
  Sts2MobileLauncher's dual builds. Its cache-flush helper derives from LLVM
  compiler-rt (Apache-2.0 with LLVM exception).

The APK carries an AOT toolchain, run on the device only (see
[docs/NATIVE.md](docs/NATIVE.md)): Mono's `mono-aot-cross` 9.0.7 (MIT, .NET
Foundation), and from Alpine Linux 3.21 (aarch64) musl 1.2.5 (MIT), GNU
Binutils 2.43.1 `as` and `ld` (GPL-3.0-or-later), libgcc 14.2.0 (GPL-3.0 with
the GCC Runtime Library Exception), zlib, zstd (BSD) and Jansson (MIT). Their
sources: [dotnet/runtime](https://github.com/dotnet/runtime) v9.0.7 and
[Alpine aports](https://gitlab.alpinelinux.org/alpine/aports/-/tree/3.21-stable)
at the package versions pinned in `tools/aot/make-toolchain.sh`.

Slay the Spire 2, its key art (the launcher backdrop) and the game shown in
the screenshots are © Mega Crit. This is an unofficial fan project, not
affiliated with or endorsed by Mega Crit.
