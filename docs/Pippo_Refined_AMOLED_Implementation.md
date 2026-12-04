# Pippo — Refined AMOLED Library visual pass

## Baseline and scope
Owner approved the prior VIS-01–VIS-11 visual audit. Stable baseline c1b43ecb (Monument). The supplied Library screenshot showed a peach active filter and purple raised pills on pure black, plus an empty state referring to an import banner that may be dismissed. This is a focused native Compose visual pass, not a global rebrand.

## Implemented
- VIS-01/02: scoped PippoFilterColors with neutral AMOLED values; single quiet outlined track, transparent inactive segments, white selected pill, compact spacing. Existing intrinsic wrapping, full labels, relative placement, 48dp minimum width/height targets and saved LibraryTab retained. The non-AMOLED accent palette remains.
- VIS-03/06: reusable centered empty state, real Add music callback even when import banner hidden. All empty predicate includes liked songs. Cached empty state offers existing Manage cache action once; Local keeps existing import/scan/management paths with contextual copy; Imported keeps original source cards and adds non-assertive guidance when displayed counts are zero. No permissions or transfer flow changes.
- VIS-04/10: Inter family unchanged. Shared Material text styles for Library headings, labels and metadata; consistent press/focus feedback and expandable minimum heights on category/wide cards, press/focus feedback on local cards, clearer manage button targets. Preserve cover crops, shared-element keys, counts and navigation.
- VIS-05: Library-only search icon and accessible clear button using existing SearchField slots. Preserve keyboard and player focus handling and scoped search. No changes to shared header height or glass recording.
- VIS-07/08: scoped monochrome Search category styling with explicit selected semantics and press/focus feedback. Selection snaps deliberately to avoid transient low-contrast interpolation and geometry remeasurement; existing app motion controls press indications. No new animation loop. Labels keep a constant measured weight across selection.
- VIS-09: retain measured wrapping, RTL placement, 48dp height and current player-aware insets; new text may wrap rather than truncate. Layout and large-font device validation remain pending.
- VIS-11: use existing nullable Local/Cached shelf readiness before reporting search results; display loading text instead of false no-results. All/Imported flows still expose empty initial collections, so full initial-read readiness is not added in this UI-only pass. No database/ViewModel redesign.

## Intentional limits
Home/Settings/player/mini-player, artwork-derived colors, Monument, storage/playback/download/provider/import logic, navigation state, workflows, signing and identity are unchanged. Broader app typography or shared header changes need actual populated-screen evidence; do not apply a blanket palette or font replacement. New English resource strings have default resource fallback; translations may need follow-up. No build/tests/workflows run. Source review and exact branch commit scope only; native appearance and compile/runtime still require owner-authorized verification.
