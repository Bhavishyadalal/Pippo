# Pippo Monument — native About / Credits redesign

## Approved reference
The owner approved the offline Pippo_Monument_Final.html prototype: pure black (#000000), centered two-line name, fixed heavy Inter type, restrained circular Instagram / GitHub / source-code icons (peach #FFAB80 / white #F0F0F0 / mint #B3E2BB), and a quiet version/notices/license footer. This replaces the old multi-scene cinematic credits, not the entire Settings navigation.

## Implementation
- AboutSheet.kt: keep the existing showAboutSheet signature and exact popup-handle ownership so Profile, update and support entry points still work. Full-screen Compose Dialog, safe-drawing insets, bounded 560dp content, scrollable minimum viewport height, compact typography and large-font social/footer fallbacks.
- Existing bundled Inter Black, Bold, SemiBold and Regular resources are used directly; this brand layout is independent of user-selected look fonts. No network font, images, WebView, library or permission changes.
- One 1090ms nominal entrance timeline, with the approved staggered header, two name lines, expanding divider, three social icons and footer; 230ms nominal exit. Respect AppMotion/system duration scale, skip reveals when reduced motion is enabled, stop entrance on exit, no continuous background animation. Normal reopen starts fresh. Native touch/focus semantics and press feedback. Actual animation speed follows user settings.
- Social destinations and existing link icons retained. Version comes from BuildConfig. NOTICE.md remains accessible via Notices and the packaged GPL text via the native License view. Back from License returns to credits; closing dismisses only the owning popup. No upstream attribution or license file removed. Main display identifies Pippo design/development rather than claiming authorship of upstream code.
- pippo_brand.xml adds only six Monument labels; existing credit strings left intact for compatibility. Old HTML preview is historical, not the new native screen.

## Scope and checks
Changes limited to AboutSheet.kt, pippo_brand.xml and this document. Existing app identity, playback, download, update, navigation, source notices, license and workflow configuration are preserved. Branch-specific packages retained. Source diff inspection only; no tests, Gradle compilation, APK or GitHub Actions requested or run. The Compose adaptation is not a pixel-perfect browser render: density, font scaling, insets, native focus, and system motion settings can vary. Build and device verification remain pending. Continue from the actual latest branch head; do not revert prior Audio Lab changes or replace the entire project.
