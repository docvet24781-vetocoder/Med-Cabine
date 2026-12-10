# Med-Cabine — Canonical Project State

Last verified: 2026-12-10
Repository: https://github.com/docvet24781-vetocoder/Med-Cabine
Active branch: `feature/android-app-foundation`
Pull request: #1 (Draft, open, not merged): https://github.com/docvet24781-vetocoder/Med-Cabine/pull/1
Latest code commit: `9011f5d5dde61aefbf92c154b406f53e18683354`

## Product scope and fixed decisions

- Native Android first; Kotlin, Jetpack Compose, Material 3, Room/SQLite.
- Offline-first. No cloud, sign-in, PC client or multi-device sync in the first release.
- Workspaces are independent, file-like areas (shop, personal, clinic, etc.); all records remain workspace-scoped.
- The first database is completely empty: no demo records, no HMiDAT import and no automatic Excel import.
- No artificial 10,000-row limit; use indexed, bounded/paginated queries.
- Catalogue is the product master. Purchases can contain multiple lines; the entered purchase price is retained in immutable price history and updates the latest suggested catalogue price only after a successful purchase.
- Versement is a payment allocation against a purchase, not a second expense. Allocations cannot exceed the outstanding balance.
- Money is stored as integer minor units; quantities as thousandths. Never use binary floating point for financial values.
- Preserve operation occurrence time separately from creation time.
- Public repository: never commit private workbooks, financial records, exports or backups.
- Never push feature work to `main` or merge PR #1 without explicit user approval.

## Implemented foundation

- Room database schema v5 and production migrations registered through v5.
- Independent workspaces, product catalogue and price history.
- Purchase header/lines; PURCHASE, EXPENSE, PAYMENT, INCOME and TRANSFER operation model.
- Payment allocations, exact financial helpers and bounded operation queries.
- Product codes: multiple Barcode/QR identifiers per product; unique within a workspace; offline workspace-scoped lookup and assignment.
- Composite SQLite foreign key protects product-code workspace/product ownership.
- ProductCodePolicy validates raw values and persisted format identifiers.
- Room migration/repository instrumentation suite verified: 11 tests, 0 failures/errors/skips. Run #170 and #171:
  - https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48488771486
  - https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48488776972

## Scanner implementation — code committed, CI validation pending

- Version catalog adds CameraX 1.6.2 and bundled ML Kit Barcode Scanning 17.3.0. Bundled artifact is selected so scanning does not depend on a first-use model download.
- `OfflineBarcodeScanner` is a reusable Compose component using CameraX Preview + ImageAnalysis and ML Kit.
- CAMERA permission is requested only when the scanner composable is opened, never at app startup.
- CameraX is bound to the visible LifecycleOwner. Analyzer uses KEEP_ONLY_LATEST, serializes ML Kit frame processing, delivers only one result, and closes ImageProxy for missing-image, completed-task and synchronous-error paths.
- `BarcodeFormatMapper` maps EAN-8/13, UPC-A/E, Code 128/39, ITF, Codabar, QR, Data Matrix, PDF417 and Aztec to persisted ProductCode identifiers; unknown formats map to UNKNOWN.
- Raw scanned values are returned unchanged (including leading zeroes); the component does not write to Room.
- Manual code entry remains visible as a fallback, including when permission is denied or camera setup fails.
- JVM tests cover all supported format mappings, unknown formats and preservation of leading zeroes.
- Scanner is NOT yet connected to Catalogue or Purchase UI; no scanner navigation route or active-workspace lookup flow exists yet.
- Code commits:
  - `631021049138e30bf95b18efbc3f043cd23ff04f` — dependencies, manifest, scanner component and mapping tests.
  - `58994c8c4fef874858857d4c5d69c1aaa9173102` — analyzer error-path cleanup and persistent manual-entry fallback.
  - `e7793526b415fe0774402618e6c8ff55a29a8679` — stop frame processing after the first result.
  - `9011f5d5dde61aefbf92c154b406f53e18683354` — serialize ML Kit frame analysis to avoid concurrent in-flight tasks.
- Latest Android CI runs for current code commit:
  - Push #48515490752: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48515490752
  - PR #48515500794: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48515500794
- Both latest runs were still in progress at the time of this update. Do not claim the scanner implementation has passed CI until the latest run finishes and its steps/reports are inspected.
- Earlier scanner CI runs are also in progress; do not treat them as final evidence.
- No real-device camera test has been performed. Emulator CI cannot prove camera behavior on the user's phone.

## Current build and CI configuration

- JDK 17; Android Gradle Plugin 9 built-in Kotlin support; do not re-add the legacy Kotlin Android plugin.
- compileSdk API 37.1; targetSdk 36; minSdk 26.
- GitHub Actions: `.github/workflows/android.yml`; unit tests, debug APK assembly, instrumentation Kotlin compile, API 35 emulator and connected Room instrumentation.
- Inspect run/job steps and instrumentation reports before reporting success.

## Not yet finished

1. Connect scanner results to active-workspace ProductCodeRepository lookup and navigation:
   - known code → resolve product in the active workspace;
   - unknown code → offer product creation and code assignment;
   - duplicate/invalid code → recoverable message;
   - manual entry remains available.
2. Catalogue UI (browse/search/add/edit/archive and product-code management).
3. Purchase-entry UI with multiple lines and latest-price suggestion/editing.
4. Expense/income, Versement and outstanding-balance UI.
5. Transaction history, filters and pagination UI.
6. Dashboard summaries, monthly trends and charts after data-entry flows are complete.
7. Backup/restore and recovery validation.
8. Arabic/French localization, RTL, accessibility and usability checks.
9. Real Android device tests (camera permission, barcode/QR recognition, lifecycle and low-light behavior), APK installation and release validation.
10. Extend database-level workspace constraints to other related tables where appropriate.

## Required continuity protocol

At the start of each resumed session: read this file, verify branch HEAD, PR #1 and latest CI, then inspect the actual source before changing it. Continue from the first incomplete item above; do not ask the user to repeat settled requirements.

After meaningful work: commit on the feature branch only, inspect CI and test reports, update this file and CHANGELOG, and record architecture changes in DECISIONS. Never claim code is complete solely because it was committed or compiled.
