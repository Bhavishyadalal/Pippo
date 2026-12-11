# Amber — Provider Workspace Polish

Checkpoint: December 11, 2026. Based on GitHub branch `amber-redesign`, commit `bfac97aeb5dfc8660ad0736e9050f38f7d27accd`. Both desktop entrypoint files, shared backend, and the previous policy tests were matched against the latest GitHub ZIP by size and CRC32 before editing. The library ZIP has a different outer compression/size; the matching source files were used as the baseline. No repository writes were made.

## Implemented in both editions

- Native palette, embedded typography and edition-specific shell retained. Redesigned provider workspace with separate discovery/playback, provider priority and add-module groups, enabled counts, clear quality labels, dedicated drag grip, numbered ranks, arrows and switches.
- Adaptive compact layout and keyboard focus states. Reordering controls disabled at the boundaries; drag target highlighted; settings updates serialized; focus restored where possible.
- Strict mode disables irrelevant fallback and saved-file controls; disabled preferred provider and all-disabled configurations are explained without silently changing user settings.
- Validate settings responses before accepting them; show failed saves and restore the last confirmed configuration. Show clear feedback for saved settings.
- Unsupported per-provider quality overrides removed during normalization; reset to global works. Reject malformed API settings rather than silently overwriting valid preferences. Report disk-write errors.
- Handle invalid catalog list shapes and malformed recommendation lists, and reset candidate-specific request headers between candidates.
- Guard source panel against stale track selection after asynchronous settings refresh; prevent inappropriate YouTube prefetch in strict/manual modes and when no providers are enabled.

## Verification performed in this session

- Both Python desktop entrypoints and identical shared backend parsed successfully; embedded scripts checked with Node.
- 18 offline resolver-policy tests passed in Classic and 18 in Studio (36 executions, same suite). These are offline unit tests, not upstream streaming tests.
- 10 mocked Chromium UI checks passed per edition; zero uncaught page errors during those flows. Browser rendered the actual edited embedded frontend; the API adapter supplied deterministic fixture responses. UI persistence assertions are against that adapter, not Windows disk storage.
- Classic screenshots: setup, provider list, strict mode, narrow layout. No generated mockup images.

## Limits / follow-up

- Native pywebview/Flask/yt-dlp/Crypto environment dependencies were not installed, and direct GitHub download/network access was unavailable. Native Windows installer/build, real audio playback/provider connectivity, device/audio routing, live source switching, remote/microphone integration, security and complete performance regression were not verified. The earlier verification JSON files are historical, not new test evidence.
- No promise of zero bugs. This pass focuses on provider settings, shared resolver/configuration and integration review rather than claiming a complete audit of every line of the application.
- No Pippo Android, website, or GitHub branch changes. Use authorized audio sources only. Review the updated source ZIP before committing it to the Amber branch.
