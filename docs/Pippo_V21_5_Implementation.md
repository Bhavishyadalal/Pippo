# V21.5 — Full-sync admission ownership

Parent e7eda26637c91a57518711f694293700d1c02eaa. Only beta and stable advance. Main and renamed remain frozen until V24 authorization.

- Preserve public Unit-returning full-sync API. Pass the original queued/manual/direct generation and account revision into internal full sync rather than recapturing after login/undo preference suspension. Check owner before/after eligibility and between operations, and inside the final preference edit. Clear stale state while still owning the existing operation mutex. Guard playlist reconcile before reading original rows, before applying remote snapshot, and before publishing the remembered remote list. No new locks or schema change.
- This reduces late old-account publication; it does not atomically bind all remote HTTP and database transactions to account changes. Existing in-flight child operations, mirror and undo ownership remain important review targets. All designs, signing, version and provider ordering retained.
- No builds, tests, APK, workflow or physical-device validation. V21 source pass ends here for the current roadmap; unresolved source/architecture items must be carried into subsequent work and V24 release gating. Not a certification of zero bugs.
