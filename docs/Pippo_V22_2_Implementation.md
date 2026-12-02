# V22.2 — Long-title typography and popup settling

Parent abf86e303f52b2c7b850ca72c2e49ec184872f68. Only beta and stable advance. Preserve approved artwork, layouts, fonts, themes, signatures and player styles.

- ExpressiveTitle (Poster typography): bound the entire word-stagger to 55% of the reveal, preventing later words from remaining invisible in long titles; normalize whitespace, allow ellipsis on overlong words and show a two-line fallback while asynchronous fitting completes. Font and text direction are included in fit cache identity; captured font is used consistently during background measurement and rendering. Layout remains the existing FlowRow with mixed word sizes. Extremely long titles/large fonts still need device verification.
- PopupSheet FrameMotion: clamp travel to its defined 0..1 bounds, sanitize non-finite incoming velocity and publish exact final anchor before removal. Preserve spring, stack geometry, gesture thresholds and ownership.
- Source-only. No build, tests, APK, workflow or device rendering. No claim of complete visual or accessibility verification. V22 source pass can hand off to V23; retain open adaptive layout, color contrast, RTL, focus and asynchronous-sheet work in audit.

