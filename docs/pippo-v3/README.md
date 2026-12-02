# Pippo website V3 — Make it yours
Standalone static showcase built specifically for Pippo, with original HTML/CSS/JS and actual launcher artwork from the released Android source. BeatWave's website was consulted for design principles only; no implementation or branding was copied.

## Hosting
GitHub Pages: use website-v3 branch and /docs as publishing source, or import into Vercel selecting website-v3 and root directory docs. Framework preset Other; no build command required. No Android workflow changes. Existing public release is untouched.

## Assets and accuracy
Launcher icon and brand artwork copied by Git blob identity. Interface archive assets are existing repository docs images, not new screenshots from the released APK, and are explicitly labelled. Replace the six WebP assets with current screenshots when available. No live streaming or sound processing is implemented in this site. The live release fetch uses the public GitHub REST API with a static fallback. Font files are loaded via Google Fonts with system fallbacks. No analytics, ad scripts, login or private repository contents are included.

## Local preview
From repository root: python -m http.server 8000 --directory docs
Open http://localhost:8000/
