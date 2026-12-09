# Med-Cabine — Development Changelog

## 2026-12-10 — Room migration instrumentation coverage
- Added Android instrumentation tests that upgrade a version-1 database through v4 and verify workspace preservation, schema creation, indexes and foreign-key integrity.
- Added a version-2 fixture with existing product and price-history records; verifies the price-history data survives v2→v3→v4 and that migration creates an explicit legacy PURCHASE operation with amount zero because the original purchase total cannot be reconstructed.
- Added emulator-backed `connectedDebugAndroidTest` to `.github/workflows/android.yml` using Android API 36.
- Test commit: `ccb18ba43d709a71d0817e09878a633cb9f270ee`.
- CI workflow commit: `66b97eef464197e4fdda15c11518c79ed1c79f7d`.
- Current Android CI Run #113 is in progress; do not treat emulator tests as passed until its result is confirmed: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48432052815.


## 2026-12-10 — Barcode validation policy and tests
- Extracted pure `ProductCodePolicy` for safe code-value trimming/length validation and supported format normalization.
- Updated `ProductCodeRepository` to use the shared policy.
- Added five JVM unit tests for whitespace, blank values, maximum length, format normalization and unsupported formats.
- Commit containing the test addition: `94c72a2f999c739b0c3a277613eeb884e460d445`.
- Verified by Android CI Run #109 (commit `fdebd64cb71fa2be9b235641f0073db86a3ce6e0`): unit tests PASS and debug APK assembly PASS. https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48430496635


## 2026-12-10 — Permanent cross-chat project memory
- Added `docs/PROJECT_STATE.md` as the canonical handoff with mission, settled requirements, architecture, verified CI, unfinished work and ordered next steps.
- Added `docs/DECISIONS.md` for accepted product and architecture decisions.
- Added this `docs/CHANGELOG.md` as the dated engineering history.
- Linked the documents from the repository root README.
- Updated Android README to require compileSdk API 37.1 (targetSdk 36, minSdk 26).
- Resume protocol: read PROJECT_STATE, verify branch/PR/CI, then continue from the first unfinished task; update all project logs at the end of each session.


Append newest entries at the top. Each entry should reference commit, PR and CI evidence when available.

## 2026-12-10 — Barcode/QR data foundation and CI recovery
- Added workspace-scoped `product_codes` Room entity/table and indexes.
- Added ProductCodeDao and ProductCodeRepository for offline lookup and code assignment/removal.
- Added Room migration v3→v4 and registered it in MainActivity.
- Documented supported barcode/QR format identifiers.
- Resolved Android build configuration: removed redundant Kotlin Android plugin declaration and moved compileSdk/CI platform to API 37.1 to match current AndroidX dependencies.
- Verified Android CI Run #87: unit tests PASS; debug APK assembly PASS.
- Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48426787633
- Commit: `99ab4f89ba222051f8fd09d400f4d2c66320914a`
- Still pending: migration/repository tests, camera scanning, purchase UI integration, actual device validation.

## Earlier foundation
- Native Android Kotlin/Compose/Material 3 app foundation.
- Room persistence, independent workspaces, product catalogue and price history.
- Purchase/expense/income/payment operation data model and repositories.
- Exact integer-based money and quantity calculations.
- See git history and `android-app/README.md` for implementation details.
