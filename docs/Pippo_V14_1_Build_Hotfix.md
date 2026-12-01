# Pippo V14.1 build hotfix — continuation record

## Verified failure
- Workflow: Android Release APK, .github/workflows/android.yml, workflow_dispatch.
- Failed stable commit: f05394d75d05e8a267504bc6e83986e126deb1cc.
- Run: https://github.com/Bhavishyadalal/Pippo/actions/runs/46628595026
- Job: 142576824715, Optimized arm64 APK.
- Task: :app:compileArm64GmsReleaseKotlin.
- Compiler: TvSongMenu.kt:62:60 Cannot access 'fun onTv(): Set<String>': it is private in TvPhoneSync.
- Actual cause: V13 made TvPhoneSync.onTv private while TvSongMenu still calls it. V14 retained the error. Only one Kotlin error was reported in this failed run.

## Exact fix
Change private fun onTv(): Set<String> to internal fun onTv(): Set<String> in each branch's existing TvPhoneSync.kt. The UI and synchronization code live in the same app module. Internal restores module-level visibility without changing behavior or widening it to public API. Preserve the entire function body and V14 changes. No other source edits.

## Build logic
Existing Android Release APK workflow checks out the selected branch and invokes .github/actions/build-optimized-apk with architecture and signing inputs. Checkout succeeded and the action reached Kotlin compilation. No workflow, composite action, Gradle, signing, secrets, app identity, or schema changes are needed for this diagnostic; all are intentionally untouched. This does not certify subsequent assembly, R8, signing or artifact upload.

## Verification and next steps
Fresh workflow_dispatch on the updated stable ref is required; rerunning the old failed run would build its original SHA. Use the user's usual architecture/signing choices (the failed run selected arm64). Verify run head_sha matches the hotfix branch and conclusion is success, then confirm APK artifact exists before calling the APK build verified. Do not claim the build passed based on a source-only fix. No automatic dispatch requested in this hotfix. The V14 implementation record and handover remain applicable: the unresolved download UI, journal/SAF recovery, TV legacy migration, provider transport, and runtime checks are not closed by this visibility change. Continue from latest branch head; do not revert V14 or change workflows to bypass compilation.
