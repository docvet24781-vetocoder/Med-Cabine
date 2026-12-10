# Med-Cabine — Canonical Project State

Last updated: 2026-12-10
Repository: https://github.com/docvet24781-vetocoder/Med-Cabine
Active branch: `feature/android-app-foundation`
PR #1: Draft, open, unmerged — https://github.com/docvet24781-vetocoder/Med-Cabine/pull/1
Latest code commit: `476b7d4b118e90dacd65650627da11895db84bfa`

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
- Earlier verified DB/repository instrumentation: 11 tests, 0 failures/errors/skips (Runs #170/#171):
  - https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48488771486
  - https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48488776972

## Implemented scanner foundation

- CameraX 1.6.2 stable and bundled ML Kit Barcode Scanning 17.3.0.
- Reusable `OfflineBarcodeScanner` composable; CAMERA permission requested only when opened.
- Lifecycle-bound Preview + ImageAnalysis, KEEP_ONLY_LATEST, serialized ML Kit processing, one-shot delivery and ImageProxy closure.
- Supported formats: EAN-8/13, UPC-A/E, Code 128/39, ITF, Codabar, QR, Data Matrix, PDF417 and Aztec. Unknown formats map to UNKNOWN.
- Manual entry remains available; raw code values are preserved.
- Scanner code was validated by Android CI on commit `f69669c0655caad3bb3b2a6d6187d41c25f8fad1`: Run #48515746245 passed:
  https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48515746245
- No real-device camera acceptance test has been performed.

## Current Catalogue phase — implementation committed, CI pending

- Added `CatalogueRepository` for workspace-scoped product listing and code lookup.
- Added `ProductCodeInput` as a data-layer type; UI scanner types do not leak into the data layer.
- Product creation and optional scanned/manual code assignment run inside one Room transaction. A duplicate or invalid code rolls back product creation instead of leaving an orphan product.
- Added `CatalogueViewModel` and a Catalogue screen reachable from the active workspace.
- Screen supports listing products, adding a product, opening the camera scanner, manual code entry, resolving known codes within the active workspace, and offering creation/association for unknown codes.
- Known code displays the matched product. Unknown code opens product creation and attaches the code atomically.
- Added Android instrumentation tests for transactional creation, duplicate-code rollback, workspace isolation, and invalid product names.
- Code commits:
  - `dbcd78f3aa795ade5a396e3671ec2e0594551340` repository
  - `0ff079543577278fe10083bc9ee274e09e400295` ViewModel
  - `e5a69b949d17ecd20a07f170894f0d80b6360b69` Catalogue UI
  - `567c103322f9f0f3cefab206cdd55099c30e127e` app dependency wiring
  - `4a8cfd03045025c0dfa9def5adf221f0b2d7f523` workspace Catalogue entry point
  - `4f49fe4e2e5d7cfbde5be111bfb10e1306a62712` instrumentation tests
  - `83167c81164a8574c6003d4735f88228eb4b3f61`, `922a451c6f869c0ff46eebc389f77789bf90cee8`, `ba36a0f84acabb86be24fbc75fdcfbf65c477007`, `476b7d4b118e90dacd65650627da11895db84bfa` — keep data/domain boundaries and tests aligned.
- Latest Android CI runs for current HEAD `476b7d4...`:
  - Push #48522863367: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48522863367
  - PR #48522869409: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48522869409
- These runs were still executing at last inspection. Do not claim the Catalogue phase passes until both the Android build and instrumentation report are inspected.

## Remaining work

1. Catalogue: search/filter, edit/archive, product detail and multi-code management.
2. Purchase entry: multi-line purchase, quantity/unit, entered price, latest-price suggestion/edit, purchase date and supplier/note.
3. Payments/Versement allocation, outstanding balance and overpayment prevention UI.
4. Expense/income and transfer forms.
5. Transaction history, filters and pagination.
6. Dashboard metrics and monthly charts after data-entry flows stabilize.
7. Backup/restore, recovery tests and data export/import workflows.
8. Arabic/French localization, RTL, accessibility and usability.
9. Real-device acceptance: camera permission, barcode/QR focus, lifecycle, lighting, APK installation.
10. Extend workspace-level DB constraints to remaining related tables where appropriate.

## Continuity and quality protocol

At each resume: read this file, verify branch/PR/latest CI, then inspect source. Continue from the first incomplete item without asking the user to repeat settled decisions. Commit only on the feature branch. Inspect CI logs and test reports; never equate a commit or successful unit test with full release readiness.
