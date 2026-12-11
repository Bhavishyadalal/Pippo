# Amber desktop app

Run from source: `python amber_app.py` (Python dependencies install on first run).
To build the Windows installer, run `build_exe.bat` on Windows. It installs the
build dependencies, builds the app folder, then runs Inno Setup when available.
The output is `dist/AmberSetup.exe`.

Read `../README_FINAL.md` for coexistence, storage paths and the current logic
update. `../UX_AND_COEXISTENCE_UPDATE.txt` describes validation and its limits.
No compiled EXE is supplied in this source package. Rebuild old EXEs to apply
the fixes. Install Classic and Studio using their own default folders.

Virtual microphone audio update: see ../VIRTUAL_MIC_AUDIO_UPDATE.txt.
Rebuild the EXE with build_exe.bat to use these source changes in the installed app.

Music sources and provider settings are documented in ../MUSIC_SOURCES_UPDATE.md.

Ordered audio downloads: JioSaavn first, YouTube Music fallback. Use Save audio or Download > Audio only, for audio you have permission to save. FFmpeg is required. See ../04_Documentation/ORDERED_DOWNLOADS_UPDATE.md.
