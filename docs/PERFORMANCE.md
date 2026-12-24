# Performance

The top screen should hold 60 FPS through a busy fight. This page lists what
costs frames, what the app does about each cost, the settings behind it and
how to measure.

## Where frames go

- **The lower screen.** Every frame shown down there is rendered by the game's
  engine, read back from the GPU and copied to the second display. Card
  draws and discards make the piles, the dock badges and the counters move
  together, in the same frames as the top screen's heaviest work.
- **Garbage collection.** Mono's minor collections pause the game thread, and
  tweens, node paths and closures made per card all add to them.
- **First-use compiles.** Godot 4.5 compiles each new shader pipeline the first
  time it is drawn, and Mono JIT-compiles every new code path on the main
  thread, for whatever the AOT images ([NATIVE.md](NATIVE.md)) do not cover.
- **CPU clocks.** A sudden burst of work runs at idle clocks until the governor
  catches up.

## What is done about it

### Lower screen

- **Paced captures.** A part of the lower screen renders only when a capture
  is due: at the active rate while something on it moves, at an ambient rate
  for endless loops, otherwise once a second. In a fight the pile pages stay
  at 15 FPS even while cards move (`combat_motion_fps`), and the ambient rates
  drop further while the game itself is dropping frames.
- **Staggered captures.** At most one part starts a render, and one finished
  frame is handed over, per game frame (`stagger_captures`).
- **Native present thread.** The readback callback only copies the frame into
  a mailbox. A thread in `libsts2ds.so` compares it with the last one in bands
  of 16 rows, copies just the changed bands and posts to the window, off the
  game thread (`present_thread`).
- **One rebuild per burst.** Pile changes are debounced (trailing, capped), a
  rebuild waits for the pile's running motion, and at most one pile rebuilds
  per frame. All cards of a change move under one tween, and badge counts are
  applied once per frame.
- **Quiet when idle.** The dock's selected-tab loops settle after one cycle in
  combat, and tabs that aren't shown don't process (`pause_hidden_pages`).
- **Cached reflection.** Game members are resolved once into delegates; node
  paths used by tweens are static.

### Engine and runtime

- **Particle thinning.** New particle emitters draw a share of their particles
  (Particle effects setting), patched where the game adds nodes rather than on
  every node.
- **AOT images.** Before launch, the launcher compiles every staged
  assembly to native code on the device, so Mono loads most methods instead
  of JIT-compiling them on first use ([NATIVE.md](NATIVE.md)). Main menu in
  8.3 s instead of 10.3 s on the Thor.
- **Combat code warmup.** The compat pack JIT-compiles the combat code while
  the game loads (`preload_combat_code_enabled` in `settings.save`).
- **Card and attack pipelines.** With **Pre-warm combat effects** enabled,
  the launcher requests shader resource loading and render replicas. The
  patched v0.114.0 pack draws copies of card holders, common attacks and
  matching card, hit, impact and projectile effects under the startup
  cover. At combat entry it scans mounted visuals for additional draw
  combinations. Batches of up to six replicas are drawn over two frames.
  The original detached scenes never enter the tree. Dynamic states that
  only exist during actual play can still trigger first-use compilation.
  In the game log, compare `Render replica warmup` for
  `startup-cards-and-attacks` and `combat-mounted-visuals` with first-turn
  hitch logs. `pipeline_delta` counts engine-wide compiles during the pass.
  A submitted draw alone cannot establish GPU completion or cache residency.
- **Room warmups.** As each room loads, its VFX are played once out of sight
  (the compat pack's preload options). Its animation and hit-effect warmups
  are forced off: fights still crashed with them on. That they were the
  cause is unproven; fights crashed with them off too (see below).
- **Startup warmup every launch.** The startup tree warmup runs in full on
  each launch, cached shaders or not: a skipped one left effects to compile
  in the first rooms. It and the rest of the compat preload run under the
  boot cover ("Loading..."), whose line names each step; the compat pack's
  "Optimizing startup..." screen is not shown.
- **Pipeline cache saved often.** `override.cfg` next to the game sets
  `rendering_device/pipeline_cache/save_chunk_size_mb=0.25`, since Android
  seldom gives the engine the clean exit that otherwise saves it.
- **VFX pool.** Some 60 combat effect families are reused within a room
  instead of instantiated per card play (`preload_vfx_pool_scope`, `all`).
  `make apk` builds it into the game version's compat target from
  `tools/runtime/compat-patches/vfx-pool.patch` over the pinned compat commit
  (`COMPAT=release` skips it); card-moving families stay unpooled.
- **Upload warmup.** Before the first preload session, one thread per core
  uploads a small texture at the same moment while the main thread waits
  (`upload_warmup`). That grows the renderer's pool of texture upload workers
  to full size. Grown later by the game's threaded preload, it sometimes
  aborted the engine (`Index p_index = 1 is out of bounds` under
  `CompressedTexture2D::load`).
- **Power icons preloaded.** Every power's big icon (some 320, 64 KB each)
  joins the run's asset set, loaded in the background as a run starts and
  kept through each room (`preload_power_icons`). Otherwise the effect a
  card plays as it applies a power loaded the icon on the game thread, the
  first time in each room ("Asset not cached: res://images/powers/...").
- **Cheaper pool returns.** A card or grid card holder going back to the
  game's node pool has all its subtree's signal connections cut. The game
  lists every signal of every node to do it, a dictionary each; with a pile
  page's grid rebuilt as a turn starts, that was 200-300 ms and two GCs on
  the Thor. The same connections are cut from signal names read once per
  node type, asking only signals that have connections
  (`fast_pool_signals`).
- **Garbage collection as upstream.** Mono runs with its own collector
  settings and finalizer thread: no nursery size, no forced collection
  between rooms, no finalizer redirect. Each was tried here and dropped;
  the destroyed-mutex abort after a map pick (`FORTIFY:
  pthread_mutex_lock called on a destroyed mutex`, then `Unreferenced
  static string` lines) was still seen with them on. Both are symptoms of
  the process exiting after an earlier native fault (see Crash reports).
- **Cheaper effect shaders off.** The compat pack's shader compatibility
  mode (cheaper mobile versions of some effect shaders) is forced off every
  launch: a GPU saving the Thor doesn't need, and it broke the Scrying
  event's reveal. If its in-game switch turns it on, game fields holding a
  swapped material are pointed at the copy (`DsCompatMaterials`).
- **CPU boost hint.** On Android 13+, each frame's work time is reported to
  Android's performance hint API (ADPF) against a one-frame target.
- **Pacing.** The top screen is locked to 60 Hz by default, vsync is off and
  the game's 60 FPS limit sets the pace; vsync, the FPS limit and the Swappy
  frame pacing mode are settings. With vsync off, keep the limit: None is
  uncapped.

## Settings

Launcher settings apply from the next launch. Lower-screen ones are written
to `files/dualscreen.json`; engine ones to `override.cfg`, the environment
or the game's `settings.save`.

| Setting | Key | Default |
|---|---|---|
| Map and piles on the lower screen | `enabled` | on |
| Smoother lower screen | `fps` | 30 (60 when on) |
| Opens on | `default_tab` | map |
| Advanced › Draw on its own thread | `present_thread` | on |
| Advanced › Spread lower-screen updates | `stagger_captures` | on |
| Advanced › Pause hidden tabs | `pause_hidden_pages` | on |
| Particle effects | `particle_amount` | low (a quarter) |
| CPU boost hint | `perf_hint` | on |
| Compile game code ahead of time | launcher only (`aot`) | on |
| Keep compiled shaders | `override.cfg` | on |
| Frame pacing | `override.cfg` | steady |
| VSync | `vsync` (`settings.save`) | off |
| FPS limit | `fps_limit` (`settings.save`) | 60 |
| Top screen refresh rate | — | 60 Hz |
| Pre-compile combat code | `preload_combat_code_enabled` | on |
| Pre-warm combat effects | compat pack preload keys | on |
| Pool combat effects | `preload_vfx_pool_scope` (`settings.save`) | on (`all`) |
| Use OpenGL instead of Vulkan | `--rendering-method` | off |

### Overrides

The launcher rewrites `dualscreen.json` on every launch.
`files/dualscreen_overrides.json`, if present, is laid over it (same keys; it
wins). It can force any key above, and also takes five that have no setting:

| Key | Default | Range |
|---|---|---|
| `combat_motion_fps` | 15 | 10–60 |
| `canvas_scale` | 1.3 | 1–2 |
| `upload_warmup` | true | true/false |
| `preload_power_icons` | true | true/false |
| `fast_pool_signals` | true | true/false |

The development build (`make dev-apk`) is debuggable, so it can be pushed with
`run-as`:

```sh
echo '{"present_thread": false}' > overrides.json
adb push overrides.json /data/local/tmp/
adb shell run-as dev.sts2ds cp /data/local/tmp/overrides.json files/dualscreen_overrides.json
```

## Measuring

`make logcat` follows the log (tag `STS2DualScreen`). Use the debug build
(`make debug-apk`): the release and dev builds log less, so the stats and
`hitch` lines below are not in them.

- **Stats line, every 10 s:** frames posted and unchanged, frame average and
  maximum, `hitches=` (frames over 20 ms) out of all frames, `gc_minor` and
  `gc_major` deltas, pipeline compile deltas (`canvas`, `draw`, `spec`), the
  most capture callbacks in one frame (`captures_cb_max`), the longest
  callback and present (`cb_ms_max`, `present_ms_max`), and `pile_rebuilds`.
  Each part (page, dock, corners) adds a line with its captures, readback and
  render times.
- **`hitch` lines:** one per frame over 20 ms (rate-limited), with that
  frame's compiles, GC counts, capture callbacks and whether a pile rebuild or
  tween started. Together these tell shader, JIT, GC and lower-screen spikes
  apart.
- **Perfetto:** the app is profileable. `libsts2ds` and the C# side add app
  trace sections (submit, lock, copy, post; tick, frame data, present, pile
  refresh). Record with the `gfx`, `view`, `sched` and `freq` categories plus
  the app's atrace. `gfxinfo` doesn't see Godot's SurfaceView; use
  `dumpsys SurfaceFlinger --latency`.

### Crash reports

When the game's process ends in a crash, the launcher saves
`crash-<time>.log` (newest 5) to `files/logs` and
`Android/data/dev.sts2ds/files`, and asks the player to report it on
GitHub with the file attached. A report holds:

- Android's exit reason for the game's process.
- `native-fault.log` from `libsts2ds` (`fault.c`): the thread name and
  frames (library + offset) of the native fault, and of the thread that
  called `exit()`. When Mono calls `exit()` during a native fault, the recorder
  writes both records and calls `_exit(EXIT_FAILURE)` to skip the remaining
  destructors. This prevents Godot from releasing static strings and locks
  while other threads still use them. In older reports, look before the
  `Unreferenced static string` messages for the first fault.
- The game process's last 2000 logcat lines.

Pull them with `adb pull /sdcard/Android/data/dev.sts2ds/files/`.

## Limits and ideas

- Every changed lower-screen frame still crosses the CPU (GPU → staging buffer
  → mailbox → shadow → window). Rendering into an `AHardwareBuffer`-backed
  image (`VK_ANDROID_external_memory_android_hardware_buffer`) that the window
  posts directly would remove those copies, at the cost of GPU sync and
  driver risk.
