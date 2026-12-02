# V24.1 — Release-candidate source hardening

Parent 4b15e0b53351655c5f5a0b4846b620624eebd8d3. Beta and stable only. Main and renamed remain frozen until candidate validation and promotion approval.

- Playlist mirror shares the existing non-blocking PlaylistMutationGate per playlist. Check local eligibility and current account before remote creation, then acknowledge the fresh local link in a Room transaction; never blindly overwrite a concurrently linked playlist. Cancellation propagates instead of being swallowed. Already-linked playlists are not recreated.
- Only attach remote occurrence IDs when the complete remote song list matches the ordered eligible local snapshot exactly, the remote IDs are nonblank and unique, the local mapping and link still match within the commit, and account ownership still holds. No stale full-row write, duplicate-ID assignment or deletion of local songs. Local-file entries remain excluded.
- Deliberately conservative: remote create/add may already have committed before a cancellation, conflict or lost response. No unsafe automatic deletion/rollback/recreate; a linked partial copy must be reconciled, an unlinked remote orphan may need user review. Durable idempotent remote operations and complete cross-feature account fencing are still open.
- Explicit semantics receiver for V22 StyleCircle click action avoids shadowing by the same-named function parameter.
- Existing successful APK workflow 46822531523 corresponds to 6dde0c62, not the V21–V24 candidate. No new build, tests, workflow, APK, tag or release executed by this source pass. No release-ready or zero-bug claim. Validate before advancing main or the separately migrated renamed branch.
