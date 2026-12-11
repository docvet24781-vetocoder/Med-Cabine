## ADR-021 — Single-driver SQLite architecture for consistent snapshots

- Status: The first mixed-driver snapshot candidate is rejected and removed from application source and CI. It is not a production backup mechanism.
- Evidence: Android quality Run #48734045826 and current-head Run #48736439535 both failed the concurrent-writer snapshot test with `SQLiteDiskIOException / SQLITE_IOERR_SHORT_READ`. The latest inspected artifact (16496852524) contains 38 instrumentation tests: 37 passed, 1 failed, 0 errors, 0 skipped. All 36 non-snapshot Room instrumentation tests passed. The API 26 snapshot job was skipped because the API 35 dependency job failed.
- Root cause is not yet proven at the SQLite implementation level. The test opened the same live database through Room's platform SupportSQLite connection and a separate BundledSQLiteDriver connection while a Room write transaction was active. Mixed-driver concurrent access is the leading hypothesis; do not state it as a confirmed root cause.
- A direct platform `VACUUM INTO` shortcut is not acceptable for minSdk 26: that API-level platform SQLite predates SQLite 3.27, where `VACUUM INTO` was introduced.
- Chosen direction: migrate Room itself to one `BundledSQLiteDriver` instance. Do not open a second SQLite implementation against Room's live database. Keep SAF, export and restore blocked until this architecture is proven.
- Incremental migration order:
  1. Convert each Room migration to the Room 2.8 `SQLiteConnection` callback while retaining the legacy `SupportSQLiteDatabase` callback during compatibility mode.
  2. Convert repository writes from `withTransaction` to `useWriterConnection { it.immediateTransaction { ... } }`.
  3. Replace test-only `openHelper`, `SupportSQLiteDatabase` and `runInTransaction` usage with driver-compatible connection APIs.
  4. Prove fresh creation, the complete v1→v7 migration chain, repository atomicity, Flow invalidation and close/reopen with the bundled driver on API 26 and API 35.
  5. Only then set the single driver in the production database builder and design a Room-owned snapshot operation.
- Room 2.8 compatibility mode permits incremental adoption before `setDriver`; the legacy migration callback is used without a driver, while the SQLiteConnection callback is used when a driver is configured. Both overloads now delegate to the same SQL statements to avoid migration drift.
- Acceptance rule: no SAF or restore implementation until the complete Room test suite and API 26/API 35 driver-backed migration tests pass with the single configured driver.
- References: https://developer.android.com/training/data-storage/room/migration-2-to-3 ; https://developer.android.com/reference/androidx/room/migration/Migration ; https://developer.android.com/jetpack/androidx/releases/room ; https://www.sqlite.org/releaselog/3_27_0.html .

## ADR-020 — Local backup, restore and recovery (planned)

- Status: In progress; archive codec verified, full backup/restore not release-ready. Run #48731882956 passed all workflow steps; downloaded and inspected XML: 8/8 `BackupArchiveCodecTest` JVM tests and 36/36 Room instrumentation tests, zero failures/errors/skips. Strict manifest parsing, stream ownership and CI report gates are in place. The mixed-driver snapshot implementation and its failing proof test were removed after SQLITE_IOERR_SHORT_READ. A single-driver Room migration is now the prerequisite; no snapshot implementation is currently accepted. SAF UI, snapshot Room schema/migration validation, atomic live-database replacement, rollback and interrupted-restore recovery remain unimplemented.
- Backup must be user-initiated through Android Storage Access Framework (SAF), with no implicit cloud upload or account requirement.
- Export a consistent SQLite snapshot, not a live database file copied while writes may be occurring. Do not assume that a WAL checkpoint followed by raw file copy is safe under concurrent Room access. Snapshot research identified a platform compatibility blocker for native VACUUM INTO on minSdk 26; see ADR-021. A bundled SQLite snapshot connection is being evaluated and must pass concurrent Room-writer and minSdk 26 runtime tests before acceptance.
- Archive format must be versioned and self-describing, include schema/app version, creation time, database payload and cryptographic SHA-256 integrity metadata. Reject malformed, truncated, unsupported-future-version and hash-mismatched archives before touching the live database.
- Restore must never overwrite the active database in place. Validate in staging, run SQLite integrity and Room schema/migration validation, create a rollback copy, then perform an atomic file swap/reopen. On any failure, retain the original database and recover it on next launch if the process is interrupted.
- Backups may contain sensitive financial/product data; do not log payloads or commit user archives to GitHub. No encryption claim until key management, password recovery and Android Keystore behavior are designed and tested.
- Acceptance tests: empty DB backup/restore, populated multi-workspace backup, integrity/hash tampering, truncated archive, unsupported format version, schema migration, restore rollback, interrupted swap recovery, and no cross-workspace data loss.

## ADR-019 — Workspace financial dashboard and reporting semantics
- Status: Implemented and verified on Android quality Run #48728562395. Downloaded and inspected XML: 36 tests, 0 failures, 0 errors, 0 skipped; DashboardRepositoryTest 3/3. The earlier Run #48635327059 timed out before instrumentation due emulator boot, not an app-test failure. CI recovery commit 83ce5915b5c4b79b2f952bfcd1f6e9e24ff72ae5 enables KVM when available, uses google_atd and allows 900 seconds.
- Dashboard queries must always be scoped to one active workspace. No cross-workspace aggregation is permitted.
- Monthly summaries use the device's local calendar month and fill months without activity with zero values. The default chart window is six months; repository bounds are 3–24 months.
- Purchase value, operating expenses, income and payment events are distinct series. Payments are not added to purchases a second time; transfers are excluded from revenue/expense metrics.
- Outstanding purchase balance is derived from non-voided purchase operations less valid, non-voided PAYMENT allocations in the same workspace. Do not persist a second mutable balance.
- Money remains integer minor units. Do not convert financial values to floating point for persistence or aggregation.
- Instrumentation must verify workspace isolation, transfer/voided-row exclusion, payment allocation semantics, month-boundary handling and zero-filled months. The complete suite must contain at least 36 tests with zero failures/errors/skips.

## ADR-018 — Workspace-scoped searchable transaction history

- Status: Implemented and verified on Android quality run #48629135597 (33 instrumentation tests, 0 failures/errors/skips).
- History reads are scoped to exactly one workspace and return a projection that includes paired transfer identity, incoming/outgoing direction and the counterparty workspace name.
- Filters include operation type, literal substring search, occurrence-time range and deterministic date/amount sort modes.
- Keep each page bounded: UI page size 50; repository accepts a hard maximum of 100 rows. Use SQL LIMIT/OFFSET; do not load the complete transaction table into memory.
- A workspace sees only its own TRANSFER operation. The matching operation in the other workspace is a separate view of the same transfer relation, not a duplicate within the current workspace.
- Payments remain PAYMENT entries and are not reclassified as purchases or expenses.
- Instrumentation must prove workspace isolation, literal search, date/type filtering, paired transfer metadata and bounded page ordering. A test suite is accepted only when its XML report contains at least 33 tests with zero failures/errors/skips.

## ADR-017 — Expense, income and inter-workspace transfer semantics
- Status: Implemented and verified on Android quality run #48617805352 (30 instrumentation tests, 0 failures/errors/skips).
- Expenses and incomes are separate operation types, use positive integer minor-unit amounts, and are not interchangeable.
- A transfer between workspaces of the same currency creates a source-side TRANSFER operation and destination-side TRANSFER operation plus one durable workspace-transfer relation. All three records are committed atomically.
- Reject transfers to the same workspace, missing or archived workspaces, and different currency codes. No implicit exchange rate or currency conversion is allowed.
- A transfer must never be counted as an expense or income. It is a movement between workspace balances, not new revenue or a cost.
- Schema v7 stores transfer linkage and timestamps. Room foreign keys and indexes protect references; repository validation enforces workspace and currency rules.
- Money remains integer minor units. Date of occurrence remains distinct from record creation time.
- Consequences: instrumentation must prove paired records, correct workspace totals, no expense/income double counting, invalid-input rejection and v6→v7 migration integrity.

## ADR-016 — Purchase payment allocation and outstanding balances
- Status: Implemented; current-head Android CI and emulator-backed instrumentation pending.
- A payment is a PAYMENT operation, not a purchase or expense. It must be allocated to exactly one valid purchase in the same workspace.
- Persist the PAYMENT operation and PaymentAllocation row atomically in one Room transaction.
- Reject zero/negative payments, foreign-workspace or voided/non-purchase targets, overpayment, and existing allocation totals outside the valid purchase amount.
- Derive outstanding balance as purchase amount minus valid allocations; do not store a separately mutable balance.
- Expose unpaid purchases through a workspace-scoped reactive query with bounded pagination. The UI shows total, paid and outstanding amounts and permits partial or final settlement.
- Money remains integer minor units; no floating-point arithmetic.
- Consequences: instrumentation verifies partial/final payment, no double-counting in purchase totals, overpayment rollback and workspace isolation.

## ADR-011 — Bounded searchable Catalogue and reversible product archive
- Status: Implemented and verified; Android PR Run #217 reports 18 instrumentation tests with 0 failures/errors/skips.
- Catalogue observation is workspace-scoped and bounded to at most 200 rows by default (repository permits an explicitly bounded page size up to 500). Search matches product name, internal code and assigned Barcode/QR values using literal substring matching.
- Product editing is restricted to name and unit in this phase. The update statement must not touch latest purchase price, purchase timestamp, product identifiers, immutable price history or transaction records.
- Product removal is archival, not physical deletion. Archived products are excluded from the normal catalogue; the user may reveal them and restore them. Existing product codes and all historical/financial relations remain intact.
- All mutations verify workspace ownership and run through repository transactions. Invalid names/units and attempts to edit archived products are rejected.
- Rationale: avoid accidental historical data loss, keep large catalogues responsive, and preserve financial traceability.
- Consequences: instrument tests must prove search workspace isolation, price-field preservation on edit, and barcode/product retention through archive/restore. Product detail and multi-code management remain the next Catalogue work.

## ADR-015 — Separate supplier field and Room schema v6
- Status: Accepted; implementation committed, Android CI pending.
- Purchase supplier is stored as nullable operations.supplierName, separate from the free-form purchase note.
- Upgrade schema v5→v6 with a nullable column migration; preserve existing rows and leave supplier null for historical operations.
- Rationale: supplier must remain independently queryable and must not be encoded into the note field, which is reserved for free-form context.

## ADR-014 — Atomic multi-line purchase entry
- Status: Implemented; Android CI validation pending.
- The purchase screen supports multiple distinct products, quantity in thousandths, unit price in integer minor units, purchase date, supplier and note. Last recorded unit price is a suggestion only and remains editable.
- Product selection, code lookup and scan resolution are scoped to the active workspace. Archived products are excluded; unknown scanned codes never create catalogue records implicitly.
- Persist the purchase operation, all line items and per-product immutable price-history rows in one Room transaction. Update the catalogue's latest price only after successful commit and only if the purchase date is not older than the current latest price.
- Rationale: prevent partial invoices, preserve historical price traceability and keep currency/quantity calculations deterministic.
- Consequences: instrumentation covers multi-line totals, history, workspace isolation, archived/duplicate rejection and rollback on overflow.

## ADR-013 — Workspace-scoped transactional product-code removal
- Status: Implemented; awaiting current-head CI verification.
- Preserve the repository API `removeCode(workspaceId, codeId)` while enforcing the DAO's stricter product ownership predicate.
- Resolve the identifier by `(workspaceId, codeId)` inside a Room transaction, then delete by `(workspaceId, productId, codeId)` using the resolved row. A missing or foreign-workspace identifier returns zero affected rows and cannot delete another workspace's code.
- Rationale: keep existing callers stable while making identifier removal atomic and explicitly scoped to the selected workspace and product.

## ADR-012 — Product detail, price history and multiple identifiers
- Status: Implemented and verified on Android PR Run #235 (21 instrumentation tests, 0 failures/errors/skips).
- Product detail is a read-focused view of the product master, latest purchase suggestion and bounded historical purchase prices.
- Price history remains immutable and sorted by purchase timestamp descending, then record timestamp and stable ID. The UI displays purchase time separately from record time.
- A product may have multiple identifiers; manual entry and scanner results share the same normalization and format policy. Code values remain unique per workspace, preserve leading zeroes and are not globally unique across separate workspaces.
- Add/remove identifier operations are transactional and require exact workspace/product/code ownership. Archived products cannot receive new identifiers; removal only dissociates the selected code and never deletes product or financial history.
- History reads require a product belonging to the requested workspace and are bounded (default 100, hard maximum 200).
- Consequences: instrumentation must prove multi-code behavior, duplicate rejection, archive/workspace protections, history ordering and bounded reads before phase sign-off.

## ADR-010 — Transactional Catalogue creation and scanner integration
- Status: Accepted; initial Catalogue screen and repository are committed, Android CI pending.
- The Catalogue screen is scoped to the selected active workspace. All product listing and code lookup APIs require the workspace identifier.
- Keep scanner camera/ML Kit types in the UI layer. The data layer receives a small `ProductCodeInput(value, format)` value object and must not depend on Compose or scanner implementation classes.
- Creating a product and assigning its scanned/manual code must be one Room transaction. A duplicate or invalid code must roll back both writes, not leave a product with a missing requested identifier.
- Known codes resolve only within the current workspace. Unknown codes prompt explicit product creation; manual code entry is a first-class fallback.
- Rationale: prevent cross-workspace leakage, avoid partial writes and keep persistence independent from camera UI.
- Consequences: test repository behavior with Room instrumentation, including duplicate-code rollback and workspace isolation. Camera hardware behavior remains a separate real-device acceptance test.

## ADR-009 — Offline-first camera barcode scanning stack
- Status: Accepted; initial reusable scanner implementation and mapping tests are committed, with CI validation pending. Catalogue/Purchase integration and real-device validation remain open.
- Use CameraX 1.6.2 stable for lifecycle-bound camera preview and image analysis. Avoid adopting the 1.7 release-candidate line until it becomes stable or a concrete required fix justifies it.
- Use the bundled ML Kit Barcode Scanning artifact `com.google.mlkit:barcode-scanning:17.3.0`, not the Play-services unbundled artifact, because the barcode model must be available immediately after installation and scanning must not require a first-use model download or network access. This adds roughly 2.4 MB to the app according to Google's current documentation.
- Scan only when a user explicitly opens the scan flow. Request CAMERA runtime permission at that point, not at app launch. Bind CameraX to the visible lifecycle and release analyzer/camera resources when leaving the scan screen.
- Initial supported scan formats follow the product-code policy: EAN-8, EAN-13, UPC-A/E, Code 128/39, ITF, Codabar, QR Code, Data Matrix, PDF417 and Aztec. Preserve raw code values and leading zeros; map scanner format IDs through one explicit tested mapping.
- The scanner returns a normalized scan result to the caller; it does not directly mutate the database. The caller performs workspace-scoped offline lookup through ProductCodeRepository, then handles known code, unknown code (offer add-to-catalogue flow), duplicate/no-result, and manual-entry fallback.
- Require throttling/one-shot delivery so repeated camera frames cannot trigger duplicate navigation or writes. Always close ImageProxy in every analyzer path. Add unit tests for format mapping and result normalization; keep camera hardware validation as a separate real-device acceptance test.
- Rationale: ML Kit's bundled model is immediately available and runs on-device/offline; CameraX provides custom UI/lifecycle control. Official references: https://developers.google.com/ml-kit/vision/barcode-scanning/android and https://developer.android.com/jetpack/androidx/releases/camera.

# Med-Cabine — Architecture and Product Decisions

This file records decisions that should not be silently changed. Add new decisions with date, context, decision and consequences.

## ADR-001 — Android-first, offline-first
**Status:** Accepted  
**Decision:** Deliver the first version as a native Android application using local Room/SQLite storage. Defer PC, multi-device synchronization and cloud services until after the Android version is stable.  
**Reason:** Keep the first release focused, responsive and independent of recurring cloud costs or connectivity.

## ADR-002 — Independent workspaces
**Status:** Accepted  
**Decision:** Each workspace behaves like a separate file/account, with all products and operations scoped to that workspace.  
**Consequence:** Repository and DAO methods must enforce workspace ownership. Add database-level composite constraints where practical.

## ADR-003 — Empty initial database and privacy
**Status:** Accepted  
**Decision:** First launch contains no demo data and no automatic import from HMiDAT or the earlier workbook. The public repository must never contain private user records or backups.

## ADR-004 — Financial precision
**Status:** Accepted  
**Decision:** Store money in integer minor units and quantities in thousandths. Preserve entered purchase prices in immutable history. Do not use floating-point for financial calculations.

## ADR-005 — Payments are not purchases
**Status:** Accepted  
**Decision:** Versement/payment is a separate operation allocated to an existing purchase. It reduces the outstanding balance but is not added again to purchase/expense totals.

## ADR-006 — Barcode and QR identity
**Status:** Accepted — data foundation implemented; camera workflow pending  
**Decision:** A product may have multiple external or internal identifiers. Store identifiers in a separate workspace-scoped table, with unique code values within a workspace. Support common 1D barcode formats and QR Code. Keep scanning offline for identifiers already stored locally, and retain manual entry as fallback.  
**Consequences:** Room schema v4 adds `product_codes`; camera scanning and purchase-form integration remain explicit follow-up work. Do not make product creation depend on an external lookup service.

## ADR-007 — GitHub as canonical project memory
**Status:** Accepted  
**Decision:** The public GitHub repository is the durable source of truth for product requirements, architecture decisions, implementation status, test evidence and next steps. `docs/PROJECT_STATE.md` is the canonical handoff file.  
**Consequences:** Update it after every meaningful development session. A new ChatGPT conversation must read it and verify the repository/CI state before continuing.

## ADR-008 — Branch and review discipline
**Status:** Accepted  
**Decision:** Develop on `feature/android-app-foundation` through PR #1. Do not push feature work directly to `main`, and do not merge without explicit user approval.


## ADR-021 addendum — Reject concurrent mixed-driver snapshot candidate (2026-12-11)

- Status: **Candidate rejected in its current form; redesign required.** Do not use the current SqliteSnapshotter in production or proceed to SAF integration.
- Inspected Android quality Run #48734045826 and downloaded artifact 16496244471. The report contains 38 instrumentation tests: 37 passed, 1 failed, 0 errors, 0 skipped. All 36 pre-existing Room tests passed; both snapshot tests were discovered, but createsConsistentSnapshotWhileRoomHasAnUncommittedWriteTransaction failed.
- Exact failure: after the bundled-driver VACUUM INTO call returned and the snapshot assertions had run, querying the still-open Room database failed with SQLiteDiskIOException: disk I/O error (code 522 SQLITE_IOERR_SHORT_READ) at the live-DB assertion. The overwrite-protection test passed. JVM unit tests, all 8 archive codec tests, APK assembly and instrumentation compilation passed. The API 26 dependent job did not run because the API 35 job failed.
- This is a data-integrity warning, not an emulator boot or test-discovery problem. The test opens the same live DB concurrently through Room's Android framework SQLite and a separate BundledSQLiteDriver connection while a Room write transaction is active. The observed live-database I/O failure is consistent with unsafe mixed-driver concurrent access, but the exact low-level cause is not yet isolated. Do not dismiss it as a flaky test.
- Design correction: a snapshot mechanism must not open the live Room database through a second SQLite implementation while Room connections/transactions remain active. Evaluate a coordinated maintenance protocol that blocks new repository work, waits for in-flight transactions to finish, checkpoints WAL using the Room-owned connection, closes all Room connections, then creates and validates a staged snapshot before reopening Room. Any file-copy fallback is permitted only after a verified clean close/checkpoint and must prove WAL/SHM handling and crash safety; never copy an actively used DB or simply suppress the failing assertion.
- Required next proof: tests must demonstrate that writes are serialized around snapshot creation, no committed records are lost, no partial transaction appears, the live DB remains readable after reopen, the staged snapshot passes SQLite integrity/FK checks and opens through the full Room v7 schema, and both API 35 and API 26 pass. Only then reconsider ADR-021 acceptance.
- Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48734045826 (artifact 16496244471).


## ADR-021 addendum 2 — Move snapshotting onto Room's configured SQLite driver (2026-12-11)

- The mixed-driver candidate remains rejected. Do not patch around SQLITE_IOERR_SHORT_READ or downgrade the concurrency test.
- A Room-owned SupportSQLiteDatabase VACUUM INTO call is not an acceptable universal fix: the app minimum is API 26, whose platform SQLite is older than the SQLite 3.27 release that introduced VACUUM INTO. Using the platform connection would therefore lose the required minimum-API compatibility.
- Verified against the official Android Room migration guide and Room 2.8.5 release documentation: Room 2.8 supports configuring a SQLiteDriver via setDriver; BundledSQLiteDriver provides a bundled SQLite engine. Once setDriver is enabled, SupportSQLite compatibility is disabled and calls such as RoomDatabase.openHelper throw. Existing SupportSQLiteDatabase migration callbacks and Android-specific transaction APIs must be migrated before enabling the driver. Room's documented driver APIs include SQLiteConnection migrations and useWriterConnection / immediateTransaction.
- Decision: the correct long-term architecture is one Room database using BundledSQLiteDriver for all application database access. Snapshot creation must use Room's own writer connection (useWriterConnection) and the same bundled engine, never a second driver opening the live file. The maintenance gate remains necessary to serialize snapshot creation with app-level mutations, but it is not a substitute for single-driver ownership.
- Migration must be incremental and evidence-driven: inventory every SupportSQLiteDatabase/openHelper/runInTransaction/withTransaction usage in app and tests; convert Room migrations to SQLiteConnection; migrate repository writes to useWriterConnection/immediateTransaction (or the supported Room 2.8 driver transaction API); migrate tests and add a driver-backed Room open/migration baseline; then configure BundledSQLiteDriver in the single application builder. Use the Room SQLite wrapper only as a temporary bridge if a specific legacy dependency cannot be converted, not for concurrent live-file snapshotting.
- Before snapshot implementation resumes, prove fresh DB creation, all v1→v7 migrations, atomic repository operations, reactive Flow invalidation, close/reopen, snapshot consistency and API 26/API 35 compatibility with the same configured driver.
- Official references: https://developer.android.com/training/data-storage/room/migration-2-to-3 and https://developer.android.com/jetpack/androidx/releases/room.
