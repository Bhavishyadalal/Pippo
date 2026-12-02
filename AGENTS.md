# Pippo fresh-start instructions

- The owner requested restoring the original Mochy source and starting again carefully. Do not rebrand or add features until requested.
- Do not run tests, builds, test/check scripts, GitHub Actions, or other verification workloads unless the owner explicitly asks. Requests to edit or push code do not authorize these runs.
- Keep every GitHub workflow manual-only. Do not add automatic push, pull-request, schedule or other triggers unless explicitly requested.
- Preserve upstream licenses, source copyright notices and history. Make focused source changes and state verification limits honestly.

- The owner removed the four experimental Cassette, Midnight Glass, Pippo Duo and CD Walkman player screens. Keep the existing player screens; do not reintroduce the removed designs unless requested.
- Do not build or publish another APK, or launch GitHub Actions, until the owner explicitly asks for that again.

- The tested design-system pass was merged into main at bd58eae8 at the owner's request. Current customization work belongs on `preview-beta-v0.1.2`; preserve main and the backup branch, and merge only when requested.

- Latest authorized work: playback/network/Bluetooth reliability and module URL copying on `preview-beta-v0.1.2`. The owner explicitly authorized logic/function testing for these fixes. Keep main, stable and backup untouched unless requested. Preserve the restored design; do not reintroduce the reverted mini-player or cozy-settings redesigns.

- The owner clarified that the ENTIRE first customization expansion (bb0a4fef), including its extra settings and backing behavior, must be removed from beta and stable. Preserve later playback/Bluetooth fixes, module URL copying, automatic refresh-rate work, startup changes and icon-preview files. Do not restore a whole old repository snapshot or reintroduce the removed settings sections. Main remains untouched.

- Latest requested beta work: the startup portrait and Home badge must match the selected app icon; do not restore the equalizer morph. Preserve existing Home design while correcting scroll-state capture and forced recommendation-row resets. Main and stable remain untouched for this work; no APK/Actions/tests are authorized by the edit request.

## Current branch policy (supersedes historical branch instructions above)

- Develop on `beta-0.1.8`; synchronize approved source updates to `stable-0.1.8`. Do not modify `main` (v0.1.7) until the owner explicitly approves promotion. Preserve other refs, avoid force pushes, and inspect current branch heads before edits.
- Keep the shared Gradle version resolver: `pippoBaseVersion` is the numeric release version; an exact `stable-<baseVersion>` branch build gets the unsuffixed version, while beta and unknown/detached local checkouts receive the `-beta` suffix. GitHub Actions resolves its selected branch from GITHUB_REF; local named checkouts use Git. Do not replace this with a hard-coded beta versionName or change versionCode just to rename a build. When a future main promotion is approved, explicitly revisit the version resolver for the new main release rather than merging blindly.
- No builds, tests, checks, APK generation or workflows without explicit owner authorization; keep workflows manual.
