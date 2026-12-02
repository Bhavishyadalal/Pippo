# Pippo website V3.1 — AMOLED / Soft Noir
Standalone static showcase built specifically for Pippo, with original HTML/CSS/JS and actual launcher artwork from the released Android source. BeatWave's website was consulted for design principles only; no implementation or branding was copied.

## Hosting
GitHub Pages: use website-v3 branch and /docs as publishing source, or import into Vercel selecting website-v3 and root directory docs. Framework preset Other; no build command required. No Android workflow changes. Existing public release is untouched.

## Assets and accuracy
Launcher icon and brand artwork copied by Git blob identity. The current collection uses the four original owner-supplied WebP screenshots of Pippo v0.1.8 (exact bytes, no resizing). The archive collection preserves the existing six repository WebP images and labels them separately. The hero uses the new player, home and search captures. No live streaming or sound processing is implemented in this site. The live release fetch uses the public GitHub REST API with a static fallback. Font files are loaded via Google Fonts with system fallbacks. No analytics, ad scripts, login or private repository contents are included.

## Local preview
From repository root: python -m http.server 8000 --directory docs
Open http://localhost:8000/

V3.1: true black page backgrounds, soft graphite surfaces and borders, stronger font weights, current/archived screenshot selector, current hero assets and keyboard-aware gallery controls. No APK or Android code modifications.
