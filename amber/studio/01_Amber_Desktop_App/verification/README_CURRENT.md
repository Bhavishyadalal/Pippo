# Current verification — ordered downloads

Run `python verification/redesign_policy_tests.py` and `python verification/ordered_download_tests.py` from the desktop source folder. New results: `ordered_policy_results.txt`, `ordered_download_results.txt`, `ORDERED_DOWNLOAD_UI.json`. Export tests require FFmpeg on PATH and requests/urllib3; they use original generated WAV fixtures and no service access. Chromium results are from the actual embedded frontend with a mocked API. All other earlier reports are historical; see `04_Documentation/ORDERED_DOWNLOADS_UPDATE.md` for scope and limits.
