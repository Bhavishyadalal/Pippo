# V18 — Player integrity and motion refinement

Scope: beta-0.1.8 only. Parent: 2deed64182a49fcf83aff91bc02e0854c95365fa (V17).
This is a source-level implementation pass, not a claim that all 75 original findings are closed or that the application compiles. No Gradle, tests, APK generation, workflows or Actions were run. Preserve V16 Autograph, V17 Settings, Monument Credits and all thirteen existing designs. No version bump or broad redesign.

## Implemented changes
- P01–06, P16: central transport and replay behavior, conditional temporary-speed restoration, guarded iPod scrubbing, immediate carousel skips, reduced-motion settling.
- P07–15: reactive Canvas network/Data Saver policy, playing-state gating, generation-owned decoder callbacks, readiness cleanup, sampler/session keys, mini-player availability and interaction semantics.
- P17–20: seek stretch cancellation, current audio volume range, finite/clamped volume requests, release on disposal and Flagship drag cancellation. Universal reduced-motion and accessible hit areas remain incomplete.
- P22–28: occurrence-based queue identity, live lookup and guarded reorder admission, acknowledged/timeout optimistic state, atomic queue snapshot consumers, labeled drag handle. Alternative accessible reorder commands and fully unified carousel metadata remain open.
- P29–33: both lyrics layouts apply offsets; centralized seeks, generation and song checks, track-owned offset sheet and automatic synchronization; filter mismatched lyrics and liked state.
- P38–41: video selection-aware timeline state, keyed lookup cancellation, negative-cache TTL (60 seconds; retry on subsequent lookup), exception cleanup.
- P44: cancelable latest video-pane drag/settle/open/close.
- P46–47: module seek guard, generation ownership and finite valid duration/fraction.
- P52–60: grouped style/return-style save, revision-aware write outcomes, bounded Studio opening wait, transition generation checks, visible menu action guard, stable menu keys, motion-aware menu delays. Complete exit hit-testing and general nested overlay ownership remain open.
- P63–64: global/per-track speed and pitch ownership checks, refresh on external playback changes, pitch range consistency.

## Remaining scope
P02 service-level speed ownership and player replacement; P03 remaining direct seek call sites; P10–12 real decoder handoff verification; P15/P27 localized labels and complete accessibility; P17/P21 all seek/volume motion and touch sizes; P28 complete atomic metadata; P34–37 lyric clocks/visibility/word matching; P40 explicit retry UI; P42–43 idle video loops/sampling; P45 shared video session handoff; P48–51 module fallback/collectors/lifecycle and bedside runtime verification; P54/P57 additional editor/gesture race paths; P58 true removal of exiting hit targets; P61–62 anchors and nested sheets; P65 link feedback; P66–68 sharing export ownership; P69–75 broader refresh gating, reduced motion, contrast, responsive layouts, RTL/TV/keyboard, morph interaction and allocations. Retain original audit classifications (confirmed defects vs conditional risks vs design work). No new settings controls added; grouped persistence change reuses existing serialized preferences writer.

## Changed source files
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/PlayerControls.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/flagship/FlagshipTransport.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/TurntableControls.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/ipod/IpodController.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/LyricsScreen.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/menu/LyricsOffsetSheet.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/YouTubeVideoLookup.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/styles/ModulePlayerStyle.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/studio/PlayerStudioState.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/menu/PlaybackSpeedSheet.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/BottomSheetPlayer.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/MorphingCover.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/utils/DataSaver.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/CanvasArtworkPlayer.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/playback/PlayerConnection.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/QueueScreen.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/PlayerUiState.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/SongCarousel.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/PlayerProgressSlider.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/video/VideoModeState.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/utils/DataStore.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/PlayerVolumeBar.kt`
- `app/src/main/kotlin/com/mochyy/mochymusic/ui/player/flagship/FlagshipBottomBar.kt`

## Verification
Pinned V17 source inspected for targeted changes and dependencies; exact replacement matches checked. Build, runtime, accessibility, rendering, cast and audio device behavior remain unverified. Do not mark all audit targets fixed. Continue by reviewing the changes against actual compiler/device evidence when explicitly authorized; never modify other branches or start workflows without owner permission.
