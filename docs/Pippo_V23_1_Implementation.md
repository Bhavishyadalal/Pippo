# V23.1 — Reduce redundant queries, image work and hidden-player ticks

Parent 130d0cc89f3ec9d3f722147c2b21a63f7ac77a2c. Authorized beta and stable only. Main and renamed remain frozen pending V24. No change to version, audio quality, provider priorities, layouts, signatures or workflows.

- Local search uses a cancellable 120ms quiet interval before new nonempty Room queries; empty search clears immediately. Stops upstream database observation five seconds after the last subscriber leaves, while preserving latest result for return.
- Online search cancels pagination jobs for inactive filters before returning cached results; rejects stale error publication after tab switch. Existing accumulated pages and retry behavior remain.
- CoverThemeColor coalesces matching in-flight URL/offline-policy requests, rechecks the bounded color cache inside a two-permit sampling gate, and uses application context for shared work. Preserves bottom sampling, palette math, image resolution and successful cache contents.
- SkinPulse and SkinAudio gate their visible clock / CPU and volume polling on STARTED lifecycle as well as the existing player visibility/obscured state. Playback continues independently; no change to actual audio, media timestamps or visualizer design.
- ImageRetry observes cancellation and offline mode before retrying after backoff. No retry loop or policy expansion.

These are targeted source optimizations, not measured performance improvements. No builds, tests, APK, workflows, benchmarks or physical device validation. Existing V21/V22 risks remain in the release gate.
