# Med-Cabine — Canonical Project State

Last updated: 2026-12-10
Repository: https://github.com/docvet24781-vetocoder/Med-Cabine
Active branch: `feature/android-app-foundation`
PR #1: Draft, open, unmerged — https://github.com/docvet24781-vetocoder/Med-Cabine/pull/1
Latest feature-branch fix commit: `c54845d6603ddd9fb245e305d0e7c11bc213e0a2`

## Fixed product scope

- Native Android first: Kotlin, Jetpack Compose, Material 3, Room/SQLite.
- Offline-first. No cloud, account, PC client or multi-device synchronization in first release.
- Independent workspaces, each with isolated catalogue and operations.
- Database starts completely empty. No sample data and no automatic HMiDAT/Excel import.
- No fixed 10,000-row limit; use indexed and bounded/paginated queries.
- Product catalogue is the product master. Purchase prices are stored in history and update the latest suggested price only after a successful purchase.
- Versement is allocated against a purchase and is not counted again as a purchase/expense.
- Money uses integer minor units; quantities use thousandths. No floating-point financial arithmetic.
- Keep occurrence time distinct from record creation time.
- Never commit private workbooks, transactions, exports or backups.
- Never push feature work to main or merge PR #1 without explicit user approval.

## Implemented data foundation

- Room schema v5 and registered migrations 1→2→3→4→5.
- Workspace, product, product-code, price history, operation, purchase-line and payment-allocation entities.
- Workspace-scoped repositories and product-code uniqueness per workspace.
- Product codes have composite FK protection to prevent a code in one workspace pointing to a product in another.
- Multiple external identifiers per product; preserve raw values and leading zeroes.
- Financial helpers, purchase math and bounded operation queries.
- Database/repository instrumentation baseline previously passed: 11 tests, 0 failures/errors/skips (Runs #170/#171).

## Implemented scanner foundation

- CameraX 1.6.2 stable and bundled ML Kit Barcode Scanning 17.3.0.
- Reusable `OfflineBarcodeScanner`; CAMERA permission requested only when opened.
- Lifecycle-bound Preview + ImageAnalysis, KEEP_ONLY_LATEST, serialized ML Kit processing, one-shot delivery and ImageProxy closure.
- Supports EAN-8/13, UPC-A/E, Code 128/39, ITF, Codabar, QR, Data Matrix, PDF417 and Aztec. Unknown formats map to UNKNOWN.
- Manual entry remains available; raw code values and leading zeroes are preserved.
- Scanner CI passed on commit `f69669c0655caad3bb3b2a6d6187d41c25f8fad1`, Run #48515746245.
- Real-device camera acceptance has not been performed.

## Initial Catalogue integration — verified

- Workspace-scoped product listing and offline code lookup.
- `ProductCodeInput` keeps scanner/UI types out of the data layer.
- Product creation and optional code assignment are one Room transaction; duplicate/invalid code rolls back both writes.
- Catalogue screen supports manual creation, scanner, manual code entry, known-code resolution and unknown-code creation.
- Android CI on commit `84e440fc45b02563fbf3d91950778fe6989286cb` passed:
  - PR Run #204: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48528275612
  - Push Run #203: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48528267119
- Downloaded and inspected the PR Run #204 XML report: 15 instrumentation tests, 0 failures, 0 errors, 0 skipped. CatalogueRepositoryTest 4/4, ProductCodeRepositoryTest 8/8, MedCabineMigrationTest 2/2, ProductCodeMigrationTest 1/1.
- Debug APK assembly, unit tests, instrumentation compilation and emulator-backed connected tests all completed successfully.

## Catalogue search/edit/archive — verified

Latest implementation commit: `a7d675118b768a9687c534c13a5e4018dfcc4166`.

- Added reactive, workspace-scoped catalogue query with a hard upper bound of 200 rows per observed result (repository permits bounded page sizes up to 500).
- Search matches product name, internal code and assigned Barcode/QR values; uses substring matching and does not treat user-entered '%' or '_' as SQL wildcard operators.
- Added edit of product name and unit. The SQL update intentionally changes only name, unit and updatedAt; it does not overwrite latest purchase price, purchase timestamp, identifiers or price history.
- Added reversible archive/restore. Archived products are hidden by default; the optional include-archived view allows restoration. Archive does not delete product rows, identifiers, historical prices or related operations.
- UI provides live search, archive visibility toggle, edit dialog, archive confirmation and restore action.
- Added 3 Room instrumentation tests for workspace-scoped search by name/code, editing while preserving latest purchase price, and archive/restore preserving product and barcode.
- Relevant commits:
  - `4ed9758f27b3377712a2fa999155b07dbcd2d8cb` — DAO query and update/archive operations.
  - `a0af90325ce1f4dca98ee8a860d3458bcb2b909b` — repository validation and transactional edit/archive.
  - `f6522ce77c8af1a26604a9d669a14b2a32c1e1ca` — ViewModel actions.
  - `3a76a5929d262412c45e3a0436df686f771b7129` — Compose search/edit/archive UI.
  - `0219e4bab4742bdb266786f2c98db354f73682b3` — instrumentation coverage.
- Validation: Android PR Run #217 completed successfully:
  - https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48535091110
  - Downloaded and inspected artifact `android-instrumentation-reports`, XML confirms 18 tests, 0 failures, 0 errors, 0 skipped.
  - CatalogueRepositoryTest 7/7; ProductCodeRepositoryTest 8/8; MedCabineMigrationTest 2/2; ProductCodeMigrationTest 1/1.
  - Unit tests, debug APK assembly and instrumentation compilation also passed.
  - The first emulator attempt had ADB/Broken pipe instability; the successful rerun produced the complete XML report. Treat the rerun evidence, not the earlier empty artifact attempt, as the validation source.

## Product details, price history and multi-code management — implementation committed, CI pending

Feature implementation commit: `a7d675118b768a9687c534c13a5e4018dfcc4166`. Latest compile-fix commit: `c54845d6603ddd9fb245e305d0e7c11bc213e0a2`.

- Added a product details screen reachable from each catalogue row.
- Displays product unit/internal code, latest purchase price and latest purchase date.
- Displays a bounded price-history list (maximum 200, default 100), newest purchase first, with purchase time and record time kept distinct.
- Added manual and camera-scanned identifier association; one product can retain multiple Barcode/QR identifiers.
- Added per-identifier removal with confirmation; removing a code does not delete the product or price history.
- Repository mutations are workspace-scoped and transactional. Adding identifiers to archived products is rejected; duplicate values remain prohibited within a workspace.
- Added instrumentation coverage for multi-code add/remove, duplicate protection, cross-workspace isolation, archived-product rejection, bounded history and ordering.
- First validation attempt failed before unit tests could execute: Android PR Run #229 (`48543033721`) stopped at Kotlin compilation because `ProductCodeRepository.removeCode` still called the older two-argument DAO delete after the DAO had been tightened to require workspace + product + code ownership. APK assembly, instrumentation compilation and emulator tests were skipped; no instrumentation artifact was produced.
- Corrected the mismatch without weakening the ownership guard: DAO now resolves the code ID inside the supplied workspace and performs the product-scoped deletion inside a Room transaction. The repository retains its existing public `removeCode(workspaceId, codeId)` API. Fix commit: `c54845d6603ddd9fb245e305d0e7c11bc213e0a2` (DAO change `f030f2c5e585ca73608134d352382ec0e4cd9889`).
- CI must rerun on the latest PR head and the instrumentation XML must be inspected before marking this phase verified.

## Remaining work

1. Purchase entry: multi-line purchase, quantity/unit, entered price, latest-price suggestion/edit, purchase date and supplier/note.
2. Payments/Versement allocation, outstanding balance and overpayment prevention UI.
3. Expense/income and transfer forms.
4. Transaction history, filters and pagination.
5. Dashboard metrics and monthly charts after data-entry flows stabilize.
6. Backup/restore, recovery tests and data export/import workflows.
7. Arabic/French localization, RTL, accessibility and usability.
8. Real-device acceptance: camera permission, barcode/QR focus, lifecycle, lighting, APK installation.
9. Extend workspace-level DB constraints to remaining related tables where appropriate.

## Continuity and quality protocol

At each resume: read this file, verify branch/PR/latest CI, then inspect source. Continue from the first incomplete item without asking the user to repeat settled decisions. Commit only on the feature branch. Inspect CI logs and test reports; never equate a commit or successful unit test with full release readiness.
