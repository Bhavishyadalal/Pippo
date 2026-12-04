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

- Owner approved promotion of 0.1.9 source to main. Develop on `beta-0.1.9` and synchronize approved changes to `stable-0.1.9`. Main is the approved public source; published APK releases remain separate. Promote further updates only when the owner authorizes it. Maintain the separately migrated `renamed-pippo-0.1.8` source branch with its namespace and compatibility identifiers intact when explicitly requested. Do not blindly copy the unrenamed tree to the renamed branch. Preserve historical refs and use non-force expected-parent updates.
- Keep the shared Gradle version resolver: numeric `pippoBaseVersion`, unsuffixed for main, exact stable and exact renamed release branches, `-beta` for beta and unknown/detached local checkouts. Actions selects via GITHUB_REF; local named checkouts use Git. Do not change versionCode just to rename a build.
- No builds, tests, check scripts, APK generation or workflows without explicit owner authorization; keep workflows manual.
