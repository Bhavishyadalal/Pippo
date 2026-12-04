# V23.2 — Bound speculative artwork work and trigger animation jobs

Parent 286e45310cd181f78592cb5df991a959348961d7. Preserve V23.1 changes and all earlier work. Beta and stable only; main and renamed frozen until V24.

- ArtworkLoader: move disk snapshot lookup for previews off the caller/drawing thread; capture the existing memory-preview flag before launching the preview child; serialize speculative prefetch execution to one permit, rechecking disk/offline/data-saver policy after admission. Keep visible decode budget separate. Bound cached-only requests with the same existing four-second timeout and recheck offline mode before starting a queued remote visible request. No change to cover resolution, cache keys, preferred artwork order or audio.
- SkinAnimator: one collector per configured trigger, filtering before collectLatest. A repeated matching event cancels the earlier animation instead of spawning overlapping jobs; unrelated events do not interrupt it. No changes to trigger timing or skin format. Existing event collection lifecycle remains.
- These are source-level resource bounds, not measured FPS, startup or battery improvements. A slow cached-only decode can now time out and rely on existing fallback paths. Noncooperative calls retain permits until return. Device validation and benchmarks are deferred to V24. No build, test, workflow, APK or release generated.

