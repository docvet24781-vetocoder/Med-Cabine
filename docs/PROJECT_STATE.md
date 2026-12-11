# Med-Cabine — Canonical Project State

Last updated: 2026-12-11
Repository: https://github.com/docvet24781-vetocoder/Med-Cabine
Active branch: `feature/android-app-foundation`
PR #1: Draft, open, unmerged — https://github.com/docvet24781-vetocoder/Med-Cabine/pull/1
Latest verified feature implementation: workspace financial dashboard (commit 3060a5d85974ea2d9d54eea2e32bcd49673ee059); transaction history verified on Run #48629135597 (33/33); dashboard verified on Run #48728562395 (36/36). Backup archive hardening verified on Run #48731882956: 8/8 JVM codec tests and 36/36 Room instrumentation tests, all with zero failures/errors/skips. Bundled SQLite snapshotter and concurrency/API 26 proof tests have been added, including reopening the generated snapshot through Room's current schema/migration builder; initial Run #48733832682 and follow-up Run #48734045826 are pending/queued.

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

- Room schema v7 and registered migrations 1→2→3→4→5→6→7. Migration 5→6 adds a separate nullable supplierName field to operations; migration 6→7 adds indexed workspace_transfers with paired operation/workspace foreign keys.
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

## Product details, price history and multi-code management — verified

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
- Verified on Android PR Run #235: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48544375305. Downloaded and inspected android-instrumentation-reports XML: 21 tests, 0 failures, 0 errors, 0 skipped (CatalogueRepositoryTest 10/10, ProductCodeRepositoryTest 8/8, MedCabineMigrationTest 2/2, ProductCodeMigrationTest 1/1). Unit tests, debug APK assembly, instrumentation compilation and emulator-backed Room tests all completed successfully.

## Multi-line purchase entry — implemented and verified

- Added a dedicated purchase screen reachable from the active workspace overview.
- Product selection is scoped to the current workspace, excludes archived products, searches by product name/internal code/assigned Barcode or QR, and is bounded to 30 visible matches.
- Supports scanner lookup of an already registered product code; unknown codes do not silently create products and direct the user to add the product to the catalogue first. A code linked to an archived product is explicitly rejected with a restore instruction.
- Multiple distinct product lines are supported. Each line stores quantity in thousandths and unit price in integer minor units; quantity accepts at most three decimal places and money uses exact currency precision parsing. Line and purchase totals use exact decimal/integer arithmetic and checked overflow.
- The most recent purchase unit price is prefilled as an editable suggestion; products without history require an explicit price.
- Purchase date, supplier and note are entered separately. Supplier is stored in a dedicated nullable operations.supplierName column; Room schema v6 migration 5→6 preserves all existing rows and leaves historical suppliers null.
- Purchase repository commits the operation, all purchase lines and each product's price-history record in one Room transaction. Latest product price is updated only after the purchase is committed and only when the purchase date is not older than the currently recorded latest price.
- Added four Android instrumentation tests for multi-line totals and history updates, workspace/archived/duplicate rejection with rollback, overflow rollback, and workspace-scoped purchase totals; added JVM tests for exact quantity parsing/formatting.
- Current implementation commits: supplier schema f7958fe97ce67d551933e5d481313ee1b61366fa; migration 4065c3ee76846889c85ab42bfaaf216700ccee6f; purchase repository 072ba6bb4643c3a4f5ae1c4f9c55c37f8c9b3353; quantity helper/tests 909b4008ec9ee89a4d5780e9fd377babef02a441, 05eae61c4bd10dfaaeebfbd16aa4c934157dabe9; UI/ViewModel/navigation c1ed2e189f8424ac336c20135fe228428d0836b5, fa57f92447c7d738f69e9d507395468be64e1c76, 42e10fd8d7dafd10abd847b5b13a526079445754, e253745734f50bfb1d4fcbb653b71af9d8bef133; instrumentation 792101c2d1bc05c243ac343692a98b91d3feb15c; final test/UX adjustments 0dc4471733fab181623f44d50896a8de2296fdf4, dc6c5b812693fae843b48af1b480ce19091146f0, 97494338d04914ddd3322f2d83d57c905adad243, archived-product scanner guard f32970570985f6aa16170ea100a0e4899bf7d05d, and formatter call-site fix 81ee31ea2fcd276eb3c26fb5abb0f1ebd6e93490.
- First Android PR Run #259 failed before Gradle project configuration: Gradle could not resolve the Compose plugin marker for Kotlin 2.4.10. The Gradle Plugin Portal currently lists/publishes this exact version; therefore no dependency-version change was made based on one repository-resolution failure. Retries are running: Push #260 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48552551760, PR #261 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48552566995, and latest PR #262 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48552636049. After the final formatter call-site hardening, current PR validation #266 is queued on the updated branch head: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48553007027. Verified on current-head Android PR Run #275: unit tests, debug APK assembly, instrumentation compilation and emulator-backed Room tests all passed. The uploaded XML report contains 27 tests, 0 failures, 0 errors and 0 skipped. Artifact: `android-instrumentation-reports` from https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48590136751.

## Payment allocation — implemented and verified

- Added a workspace-scoped reactive query for purchases with a positive unpaid balance. Results are bounded to 100 by default and 200 maximum.
- Added a read-only purchase-balance projection with purchase total, allocated total, occurrence date, supplier and note.
- Added a Versements screen reachable from the active workspace overview. It displays total purchase amount, already-paid amount and outstanding balance, and supports partial or full payments.
- Payment amount uses the existing exact integer-minor-unit parser. The UI blocks zero, malformed and over-balance amounts; the repository independently validates them inside a Room transaction.
- `recordPayment` creates a PAYMENT operation and its PaymentAllocation in one transaction. The allocation reduces the selected purchase balance and does not create a second PURCHASE or EXPENSE.
- Added defensive validation for corrupt/over-allocated purchase balances and payment-note length. Foreign-workspace purchase IDs are rejected by workspace-scoped lookup.
- Added `PaymentAllocationRepositoryTest` for partial + final payment, live balance changes, purchase/payment totals remaining distinct, overpayment rollback and foreign-workspace isolation.
- Implementation commit: `1c7caa7049027ea0e2cc11fe797d275f1d0d6931`; instrumentation test commit: `cfcc7d6a0a2746a9090dd3a31281aa90b72ecc57`; allocation-query hardening: `59fec2f48d9e000cf0490ff1d3a85ea72a2c8e20`.
- Verified with purchase and payment phases on Android PR Run #275: 27 instrumentation tests, 0 failures, 0 errors, 0 skipped. Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48590136751.

## Transaction history — implemented and verified

- Added a workspace-scoped Room projection for purchase, expense, income, payment and transfer history, including transfer direction and counterparty workspace.
- Added operation-type, literal substring search, occurrence-date range, date/amount sorting and bounded pagination (50 rows per UI page; repository maximum 100).
- Each workspace sees only its own side of a transfer; the paired record is visible in the destination/source workspace separately.
- Added three Room instrumentation tests for workspace isolation, literal search, type/date filters, transfer metadata and bounded page ordering.
- First attempt #48625426244 correctly failed its report gate after emulator PackageManager/StorageManager installation failure; XML contained 0 tests. The duplicate unrelated-workspace fixture row was removed and emulator readiness was hardened.
- Verified on Android quality run #48629135597: all workflow steps passed. Downloaded and inspected artifact android-instrumentation-reports (artifact ID 16451082797): 33 tests, 0 failures, 0 errors, 0 skipped. OperationHistoryRepositoryTest passed 3/3.
- Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48629135597. Code/test fix commit: 92d5635dcf0f0dc28ba27e21c36bede37614f788.

## Dashboard and monthly financial analytics — implemented; validation pending

- Added reactive workspace-scoped monthly aggregates for purchases, expenses, income and payments over a six-month default window (repository supports 3–24 months).
- Dashboard fills months with no activity with zero values and groups timestamps by the device's local calendar month.
- Added an outstanding-purchase balance aggregate derived from non-voided purchases minus valid, same-workspace payment allocations. No mutable balance is stored.
- Transfers are excluded from revenue/expense/purchase metrics. Payment totals are displayed separately from purchase totals to prevent double-counting.
- Added a dashboard screen with current-month metric cards, outstanding purchase balance and a four-series monthly bar chart; it is reachable from the active workspace overview.
- Added three Room instrumentation tests for workspace isolation, voided/transfer exclusion, valid payment allocation, month boundaries and empty-month filling.
- Implementation commit: 3060a5d85974ea2d9d54eea2e32bcd49673ee059.
- Android quality run #48635327059 is pending; dashboard is not verified until all 36+ instrumentation tests pass and the XML artifact is inspected.

## Expense, income and workspace transfers — implemented and verified

- Added a unified operation-entry screen for expenses, income and transfers, with exact money parsing, date, note and active-workspace context.
- Expense and income remain distinct operation types and reject non-positive amounts and overlong notes.
- Added Room schema v7 and migration 6→7 for `workspace_transfers`, with source/destination workspaces, paired operation IDs, amount, occurrence/record timestamps and note.
- A transfer is represented by two linked TRANSFER operations, persisted with the relation row in one Room transaction. Transfers reject same-workspace targets, missing/archived workspaces, currency mismatches and non-positive amounts; they are not EXPENSE or INCOME.
- Earlier PR Run #280 exposed a test-builder defect: the v4 migration fixture omitted 6→7. Corrected the fixture to register the complete 4→5→6→7 chain; production migration registration was already complete.
- Verified on Android quality run #48617805352: all workflow steps passed, including emulator instrumentation and mandatory XML validation. Downloaded and inspected artifact `android-instrumentation-reports`: **30 tests, 0 failures, 0 errors, 0 skipped**. All three FinancialOperationRepositoryTest cases passed, and v1→v7 plus v4→v7 migration tests passed. Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48617805352.

## Android instrumentation CI integrity

- PR Run #283 was initially reported as success despite an XML report with 0 tests. That false green was rejected; the job logs showed Android services unavailable during installation.
- Added readiness and mandatory XML validation. The first readiness script had a shell multiline-splitting defect; it was replaced by a single-line Python probe and verified by Run #48617805352 (30 tests, all passing).
- The later history run #48625426244 uncovered a separate emulator system-service failure during APK installation. The report gate rejected its 0-test XML. The latest workflow change wipes emulator data and requires stable package, activity and storage service responses before starting Gradle.
- Never treat Gradle's `BUILD SUCCESSFUL` alone as proof of instrumentation success. Acceptance requires a non-empty XML report meeting the explicit test-count and zero-failure/error/skip gate, followed by manual artifact inspection.

## Remaining work

1. Complete backup/restore and recovery. `BackupArchiveCodec` creates a versioned ZIP with SHA-256 integrity metadata and stages extraction without touching the live database. Baseline Android quality Run #48730514682 passed the JVM unit-test task (the original five codec tests were present), debug APK assembly, instrumentation compilation and the inspected 36/36 Room instrumentation XML report (0 failures/errors/skips). Follow-up hardening added strict manifest key/duplicate validation, app-version character validation, caller-owned stream preservation and three regression tests; CI now explicitly gates the eight `BackupArchiveCodecTest` cases and uploads JVM XML reports alongside instrumentation reports. Follow-up Run #48731882956 has passed the unit-test task and codec-specific report gate; APK assembly is in progress. ADR-021 records the proposed bundled SQLite snapshot approach, pending concurrent-writer and minSdk 26 proof. Still required: a proven consistent SQLite snapshot mechanism compatible with minSdk 26, SAF export/import, SQLite integrity and Room schema validation, staged atomic restore/rollback, and interrupted-swap recovery tests. Do not treat the archive codec as a complete backup feature.
2. Backup/restore, recovery tests and data export/import workflows.
3. Arabic/French localization, RTL, accessibility and usability.
4. Real-device acceptance: camera permission, barcode/QR focus, lifecycle, lighting, APK installation.
5. Extend workspace-level DB constraints to remaining related tables where appropriate.

## Continuity and quality protocol

At each resume: read this file, verify branch/PR/latest CI, then inspect source. Continue from the first incomplete item without asking the user to repeat settled decisions. Commit only on the feature branch. Inspect CI logs and test reports; never equate a commit or successful unit test with full release readiness.


## Backup snapshot investigation — 2026-12-11 latest result

- Current candidate SqliteSnapshotter is **not safe to accept**. Run #48734045826 completed with failure. Downloaded and manually inspected artifact 16496244471: 38 Android instrumentation tests, 37 passed, 1 failed, 0 errors, 0 skipped. All existing 36 Room tests passed; both snapshot tests ran; overwrite protection passed.
- createsConsistentSnapshotWhileRoomHasAnUncommittedWriteTransaction failed with SQLiteDiskIOException: disk I/O error (code 522 SQLITE_IOERR_SHORT_READ) while querying the live Room database after the separate bundled-driver snapshot operation. JVM tests and 8/8 BackupArchiveCodecTest cases passed; APK assembly and instrumentation compilation passed. API 26 job was skipped because the API 35 dependency job failed.
- This is a real database-integrity warning, not a CI false-green. The current test combines Room's framework SQLite connection with a separate bundled SQLite driver against the same live DB while a Room write transaction is active. Mixed-driver concurrency is the leading hypothesis, not yet a proven low-level root cause. Keep the candidate out of production and do not start SAF UI.
- Next engineering task: redesign snapshot creation around a database maintenance gate. Block new repository operations, wait for active Room transactions, checkpoint WAL through Room's own connection, close all Room handles, create a unique staged snapshot only after clean closure, validate it, then reopen Room and release the gate. Prove no lost commits, no partial transactions, valid WAL/SHM handling, Room v7 reopen, rollback behavior and API 26/API 35 compatibility before acceptance. A raw file copy while Room is open remains prohibited.
- Branch remains feature/android-app-foundation; PR #1 remains Draft/open/unmerged; main remains untouched.


## Backup snapshot architecture decision — 2026-12-11

- Rejected both the current separate BundledSQLiteDriver connection against a live Room database and the tempting shortcut of running VACUUM INTO through the existing platform SupportSQLiteDatabase connection. The latter is not API 26 compatible because VACUUM INTO was introduced in SQLite 3.27, while the Android API 26 platform SQLite is older.
- Official Room 2.8.5 documentation confirms that Room can itself use BundledSQLiteDriver through setDriver. This gives one SQLite implementation for normal Room work and snapshotting, including on API 26. However, enabling setDriver disables SupportSQLite compatibility; direct openHelper calls and SupportSQLiteDatabase-based migration callbacks cannot remain as-is.
- Current source inventory confirms the migration work is non-trivial: MedCabineDatabase migrations currently use SupportSQLiteDatabase; repositories use Room withTransaction; MainActivity accesses database.openHelper only indirectly via tests; instrumentation tests use openHelper / SupportSQLiteDatabase and several direct runInTransaction calls.
- Next implementation stage is a controlled Room 2.8 driver migration: convert migrations to SQLiteConnection, convert repository transactions to the Room driver writer-connection API, update tests, then set BundledSQLiteDriver once compatibility blockers are gone. Do not implement SAF or ship snapshotting until the full Room test suite and API 26/API 35 pass with the single configured driver.
- Existing verified status is unchanged: 36 Room instrumentation tests plus 8/8 archive codec JVM tests previously passed; snapshot candidate Run #48734045826 remains failed (37/38 instrumentation tests, SQLITE_IOERR_SHORT_READ). API 26 snapshot job did not run.
