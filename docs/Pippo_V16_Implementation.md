# Pippo V16 — Refined Home / Autograph Atelier

## Baseline and owner approval

Only beta-0.1.8 is authorized for development. Baseline: 3765f6a11d76260b2a211299fd6276f369c8d6ad (0.1.8-beta, version code 84). This branch contains the successfully built 0.1.7 release source including V15 and the Monument compilation hotfix. Stable, main and all previous beta/experimental/renamed refs must remain untouched.

The owner approved all ten designs in Pippo_V16_Autograph_Atelier.html. The native footer retains their approved letter geometry, stroke widths, metallic color palettes and Chancery's pre-shaped Z003 lettering. The compact artwork viewport is at most 212dp wide (with internal padding), 80dp high, in a 112dp footer. No network fonts, font files, WebView, decorative scenery or new dependencies. Native rendering approximates the browser gradient and timing rather than promising pixel-identical output.

## Source changes

| ID | Implementation |
| --- | --- |
| H01 | Remove HomeArtworkFooter.kt and all ten pippo_home_scene WebP resources. Replace with HomeAutographDesigns.kt and HomeAutographFooter.kt. Native Canvas/Compose PathParser/Android PathMeasure, prepared geometry, metallic gradient and short moving pen highlight; plain Pippo label if path preparation fails; Chancery reveals its filled letter outlines sequentially. |
| H02 | Move paging retry outside artwork logic. Observe live continuation and launch/load/error gates using rememberUpdatedState and snapshotFlow; no automatic reattempt loop after a failed page. Keep the retry action while the failure is present. Hide signature during initial/paging load and paging failure. |
| H03 | Scope adaptive 18/24/32dp Home insets to phone Home via composition locals, align hero, skeleton, titles and rows. Shared Profile/Recap defaults remain 36dp. |
| H04 | Two-line cover-card titles with reserved line height for alignment; retain actual cover images and grid-size preference. |
| H05/H07 | Refined Home headings use 18sp/23sp, higher contrast and less negative tracking, improved secondary contrast, heading semantics. Existing Inter family and hero typography retained. |
| H06/H09 | Consistent 26dp section gaps; remove redundant inner Hop In spacer. Match startup skeleton spacing. |
| H08 | Strengthen existing collapsing header scrim; preserve glass renderer and transition; constrain title before avatar, present one header semantics label. |
| H10 | Adapt Hop In row height to font scale, permit two title lines at larger sizes and match skeleton height. Existing track row adaptive sizing retained. |
| H11 | 48dp avatar and Home track overflow targets, section click target min 48dp, explicit button/heading semantics. Existing navigation, press feedback and long presses retained. |
| H12 | Stable occurrence-aware card/grid keys and namespaced local/account playlist keys, deduplicate repeated section identities, guard empty grid against zero rows. No recommendation reranking, forced scroll reset, or changed media IDs. |

## Rotation and lifecycle

The saved Home session chooses one random permutation of all ten designs. Each substantial visit to the bottom plays the current design once, then leaves the completed mark visible. Once the footer has been visited and the user scrolls back above it, the next design is selected. After all ten it returns to the first in the same shuffled order. No idle continuous slideshow or timer. State is saved with the Home composition; a new session can choose a new permutation. Pause/resume animation via the resumed lifecycle, respect reduced motion, and do not publish finished state for a superseded design. No animation added to background playback or other screens.

## Preservation and verification

Only Home-specific visual and reliability code, the dedicated footer resources, the now-unused artwork-specific MainActivity scrim hook, and these records are changed. Dynamic player-aware bottom padding remains, and the ordinary navigation scrim is restored to its former full opacity strength. No changes to mini-player/full player layouts, media service, audio DSP, download behavior, provider ordering, database schema, app version, signing, workflows, or existing Home style choices. Existing docs and upstream notices preserved.

This is a source-only patch. No Gradle builds, tests, emulator, device or Actions runs have been started. Verify a fresh build when the owner authorizes it; check all three Home styles, compact/wide displays, large font and RTL, loading/offline/paging-failure recovery, repeat footer visits through all ten, rotation/restoration, reduced motion, navigation/player insets, duplicate recommendations and scroll position. Visual fidelity, compilation and runtime behavior remain unverified. Do not claim elimination of all bugs. Continue from the actual latest beta-0.1.8 head and preserve the approved design geometry.
