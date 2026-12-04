# Pippo website V4 — multi-page AMOLED product site

Eight standalone, directly linkable HTML documents with shared CSS and JavaScript. No client router, build dependency, login, analytics or Android changes. The original V3.1 icon and all ten screenshots remain byte-identical. The home page is a concise overview, while Experience, Audio, Ecosystem, What's new, About, Support and Download have their own content and navigation. V4 adds progressive page transitions on supporting browsers, a global motion toggle, visibility-aware animation, scoped interactive modules, and release checksum copying. The signal illustration does not play audio. Release information is summarized from the public v0.1.9 notes; release fetch is scoped to Download. Private provider repositories are not exposed.

## Hosting
Use branch website-v3, publishing directory /docs, with GitHub Pages or Vercel (static / Other preset, no build). Existing third-party preview links may be used for review but are not permanent hosting. Local: python -m http.server 8000 --directory docs.

## Verification
Source-level structure, navigation targets, asset references and Git diff verified; browser/device and hosting verification not performed unless separately reported. Original Android app branches, tags and releases are not modified.

### December 3, 2026 release refresh

The stable v0.1.8 APK was replaced in GitHub Releases without a version or filename change. The recorded checksum and asset date are refreshed. Download now updates the version, size, timestamp and digest together from GitHub; an absent live digest disables copying instead of showing a stale checksum. The release page distinguishes source-level playback changes from independently verified APK contents.

### Production checkpoint

V4.1 source commit `8978c6556093a268d20bde5bbbd550f38a1c9645` was deployed to the existing production project and reported READY, with `pippo-listening.vercel.app` assigned and no alias error. The December 3 APK metadata was read from GitHub. APK contents and browser/device rendering were not independently validated. Later README-only changes do not alter the site's HTML, JavaScript, screenshots or styles.


## V4.2 maintenance

The website features v0.1.8 consistently. Live checks refresh the asset of that exact tag; the latest-release link is separate. A failed check leaves only the official release link and disables checksum copying. For a future featured version, update all eight pages, release JS constants, compatibility facts, structured data and screenshot captions together. Keep the shared static header/footer and SVG definitions synchronized across pages. Preserve the approved screenshot bytes, upstream notices and existing static architecture. Vercel header rules are intended to discourage indexing historical documents; they are not access control. Review production routing before restricting public documentation. Google Fonts retain system fallbacks; local redistribution has not been added. CSS changes are targeted rather than a broad rewrite. Real browser/device tests remain necessary for final acceptance.

## V4.3 — December 4, 2026 release refresh

The featured stable release is v0.1.9. The published ARM64 GMS APK is 40,979,239 bytes and GitHub reports SHA-256 `7876bb08e7e17f28d881cd93aa986de2e2dc02b6cc368c493279e0a1f5269487`. Download validates live metadata for that exact tag; the site does not claim to have hashed the binary independently. The earlier v0.1.8 screenshots remain labeled with their actual version. Android source and historical assets remain unchanged.

## V4.4 — December 5, 2026 (IST) playback update

Updated the featured v0.1.9 release, Download metadata, What's New, Audio and Support pages for the same-version replacement uploaded December 4 at 18:47:21 UTC. GitHub reports 41,001,475 bytes and SHA-256 `be709a7f02c4d6da2c40d9786bd9c10bd63f4a56f45ff5b134bb4cc7a9441baf`. Live asset checks still use the exact tag and fail closed to the official release. Existing v0.1.9 users must manually download the replacement. No APK binary hashing or browser rendering was performed. Prior screenshot labels, styling and assets remain intact.
