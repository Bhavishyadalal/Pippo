# V21.3 — Coordinate user cache eviction with active playback data sources

Parent d3888e28153677ba65ddb3d8249250ef24c99a06. Only beta-0.1.8 and stable-0.1.8 may advance. No builds, tests, APK generation or workflows.

- New PlaybackCacheAccess wraps the inner player-cache DataSource created by MusicService (not the independent download cache). Its key matches the existing default CacheDataSource key: DataSpec.key or URI string. Each open/close owns a count, including failed-open cleanup. Bounded lock stripes serialize idle-removal and new-open admission for a key, without a long-lived lock during streaming.
- CachedSongs user remove/clear now skips currently owned keys and reports incomplete deletion through its existing failure path. It does not delete bytes beneath a covered active loader. Playback/read-ahead/share/analysis that use the existing shared factory participate; downloads remain separate. An idle resource can be cached again by a later open, as normal.
- This is deliberately scoped to user-facing eviction. Service-driven quality/rendition invalidation, Media3's automatic eviction policy, metadata mutation, loaders outside this factory, and full cross-cache coordination are not covered. No hardware/runtime or concurrent loader verification was performed. STG-07 gets a targeted partial mitigation, not a verified closure.

Source inspection only. No changes to provider order, cache keys, signing, version or designs.
