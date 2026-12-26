# Dual screen design

## Why frames are pushed

Unity (SilksongAndroid) can render a camera straight to a second display.
Godot on Android cannot: its display server owns exactly one window. So the
bottom screen is not a Godot window at all:

1. `DualScreenController` (Java) finds a presentation display other than the
   activity's own and shows `DsPresentation` on it: one `SurfaceView`, not
   focusable (so gamepad input stays on the game), locked landscape (the Thor's
   lower panel is natively portrait).
2. Its surface goes to `libsts2ds.so` as an `ANativeWindow`.
3. `DsBottomScreen` (C#) renders the lower-screen UI into `SubViewport`s sized
   to that surface, with a canvas 1.3× the panel so the game's 1080p UI stays
   readable: the pages, the dock strip and the map's corner tab, each captured
   on its own (`DsCapture`) and only when due (see "Capture pipeline").
4. Touches on the surface are queued natively and drained by C# each frame,
   then pushed into the SubViewport as mouse events in canvas coordinates. On
   pile tabs a vertical drag also produces wheel steps, because the game's card
   grids scroll by wheel. Two fingers always scroll: the first finger's press is
   released, and the midpoint's vertical movement becomes pan gestures on the
   map (which also scrolls in draw mode) or wheel steps on the piles.
5. Controller and keyboard input stays with the game on the top screen. The
   lower screen is touch only: each touch runs with the game in touch mode,
   even while the top is in controller mode (`BeginTouchDispatch`). The root's
   events (`Window.WindowInput`) are only noted, to tell a controller press
   from a touch.

The card tabs are docked along the bottom edge of the lower screen: Draw,
Discard, Exhaust, Deck. Map is a plate in the top-left corner, laid over the
pages with alpha; a pile's first row starts below it and scrolls under it. On
the map, the legend sits in the top-right corner.

## Capture pipeline

- **Pacing.** A part renders (`UpdateMode.Once`) only when a capture is due:
  at the active rate while something on it moves (`MarkChanged`, or the last
  capture differed, for 0.25 s), at an ambient rate while something loops
  forever, else once a second to catch changes nobody announced. A
  `MarkChanged` of unknown length lasts 0.4 s. Its window owes one more
  capture after it ends, so the frame a motion ends on is always drawn. In a
  fight the pile pages stay at 15 FPS even while their cards move
  (`combat_motion_fps`), and lower still while the game is dropping frames.
- **Stagger.** At most one part starts a render per game frame (the one that
  has waited longest; the pages first under a finger, unless another part has
  been owed a frame for 0.25 s or its window is over), and at most one frame
  is handed to libsts2ds per game frame; one that comes back later in the same
  frame is held for the next, except the pages' while a finger is on the
  lower screen or they scroll.
- **Readback.** On OpenGL, the default, inline: `Image.GetData` waits for the
  GPU. On Vulkan, asynchronous: `RenderingDevice.TextureGetDataAsync`. Its
  callback runs on the game's thread inside the engine's frame and reads the
  frame in place (no managed copy); the stats line times all of it
  (`cb_ms_max`).
- **Native side.** With `present_thread` on (the default), the callback's
  only work is one copy into a mailbox; a thread in libsts2ds compares the
  frame with what that part last drew, in bands of 16 rows, composes the
  changed bands (and the corner overlay) into a shadow of the surface, locks
  the window for just the changed rows and posts once per game frame; it
  sleeps through game frames that send nothing. Off,
  the same runs on the game's thread inside the call. A new or destroyed
  surface (`nativeSetSurface`) waits for a post in progress, so a destroyed
  surface is never touched.
- **Settings and measuring.** The switches for all of this, the override
  file and the stats and `hitch` log lines (debug build) are in
  [PERFORMANCE.md](PERFORMANCE.md).

## What is on the lower screen

| Tab | Content | Hook |
|---|---|---|
| Map | a second `NMapScreen` from the game's scene, always shown; the top map's state (run, act map, marker, travel state, drawings) is mirrored into it | `NMapScreen._Ready`/`Initialize`/`SetMap`/`InitMarker`/`SetTravelEnabled` (mirror), `NMapPoint.OnRelease` (no travel from the copy) |
| Draw / Discard / Exhaust | a fresh `NCardPileScreen` bound to the live `CardPile` | `NCombatCardPile.Initialize(Player)`; the top's pile buttons open the game's own overlays as usual |
| Deck | same, with `PileType.Deck` | `NTopBarDeckButton.Initialize(Player)` |
| Card detail | tap a card in a pile or the deck: a second `NInspectCardScreen` over the page, with arrows through the pile, the upgrade view and tips; tap outside the card's buttons to close | `NCardGrid.HolderPressed` (open), `NInspectCardScreen.Close` |

The detail copy (`DsCardDetail`) is opened and closed by this app, not by the
game's own `Open`/`Close`: those block the controller, refocus the top screen
and clear its tips. While it is up, pile changes wait and go in as it closes.

Every game type is looked up by name. A missing type or method logs
`hook skipped` and leaves that feature on the top screen.

Logging has three levels, each including the ones before it, set per build
type (`LOG_LEVEL` in `build.gradle.kts`, shared with libsts2ds as
`DS_LOG_LEVEL`):

| Level | Build | Lines |
|---|---|---|
| Warn | release | failures, missing hooks, degraded behaviour |
| Info | devel (`make dev-apk`) | startup milestones, modes picked, decisions |
| Debug | debug (`make debug-apk`) | per-event detail, perf stats, hitches |

`DsLog.Warn` / `Info` / `Debug` and `LauncherLog.warn` / `log` / `debug`
follow it. Do not log what a failure path already reports, or a setting the
launcher already logged.

## Lifecycle

- Launcher: while it is up, `LowerCover` shows the key art on the lower
  screen (with the lower-screen setting on), so that screen matches the boot
  cover that follows.
- Boot: the presentation shows the launcher's backdrop from launch. The
  lower screen itself (viewports, capture, present thread) is built only once
  the top screen's main menu is up (`DsBootCover.OnMenuReady`), so it doesn't
  compete with the game's boot; the menu art follows the Common preload.
- Activity `onStop` hides the presentation (not focus loss: touching the other
  screen moves focus while the game is still visible), `onStart` brings it back.
- Display added or removed (the Thor can turn its lower screen off): re-evaluated.
- No surface: the SubViewport stops rendering and the top-screen hint hides.
- Pages not shown don't process (`pause_hidden_pages`): the map copy's
  pulsing rooms and the grids' `_Process` and tweens wait until their tab is
  shown again. Mirroring into the map copy is plain calls and signals, which
  still reach it. A pile's card motion is run to its end as its tab is left,
  and a pile changed while hidden rebuilds when its tab opens.

## Known limits

- The map tab is a copy: touch scrolls it, shows room tips and draws, but
  tapping a travelable room doesn't travel (`MapPointReleasePrefix` skips the
  copy's `NMapPoint.OnRelease`). Travel is the top map's, by touch or
  controller there.
- Map drawing: the draw button picks a mouse or controller tool from the game's
  input mode. Touches on the lower screen don't reach `NControllerManager`, so
  a button pressed by touch gets the mouse tool (`NMapDrawingInput.Create`).
  The controller cursor's clamp to the top screen's rect is replaced by the
  lower canvas.
- The compat pack's touch "tap to preview" for hand cards
  (`NPlayerHand.OnHolderPressed` prefix) ignores where a press came from. On a
  controller, A would pin a card and then put it back, never playing it. Its
  prefix is unpatched and re-run through ours only when the game isn't in
  controller mode (debug log: `tap preview limited to touch`). Card rewards,
  "choose a card" and the shop are guarded the same way, so A picks or buys at
  once, as in the game on PC; touch still marks first, then confirms.
- The game's "Controller detected" / "Mouse detected" toast
  (`NControllerManager.ControlModeChanged`) is not shown. The top-screen hint
  copies that toast label's font and outline, and the tabs use its font.
- Every changed frame still crosses the CPU (GPU → staging buffer → mailbox
  → shadow → window). Rendering into an `AHardwareBuffer` the window can post
  directly would remove those copies (see [PERFORMANCE.md](PERFORMANCE.md)).
- Hover tooltips from cards on the lower screen are drawn by the game's global
  hover-tip layer, which is on the top screen.
