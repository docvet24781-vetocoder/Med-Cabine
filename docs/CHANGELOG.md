# Med-Cabine — Development Changelog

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
