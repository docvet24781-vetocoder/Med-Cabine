## ADR-027 — Application-owned database session and restore quiescence boundary

- Status: **Architecture accepted; initial application-owned session implementation verified on API 26 and API 35. Quiescence and replacement remain unimplemented.** Run #48854652198 was manually inspected: each API reports 47 instrumentation tests and 63 JVM tests, with zero failures, errors or skipped tests. DatabaseSessionControllerTest passed on both APIs. This decision does not authorize restore, file swaps or SAF UI.
- Initial implementation on `feature/android-app-foundation`:
  - Added `DatabaseSessionController`, which lazily creates one production Room instance and one immutable repository graph, with synchronized single initialization and cleanup if graph construction fails.
  - Registered `MedCabineApplication` and moved session ownership out of `MainActivity`. Activity recreation now obtains the same application-owned session; the retained Activity ViewModels and the recreated Activity therefore refer to repositories from the same graph.
  - Added `DatabaseSessionControllerTest` to launch and recreate `MainActivity`, then assert identity of the session, Room instance and all repositories.
  - This first slice deliberately has no close, reset, replacement or generation rollover API. It cannot yet quiesce/cancel database operations or Room Flow collectors and must not be treated as restore readiness.
  - Source commits: `2558da6` (controller), `7fd0432` (Application), `b8fe1d7` (lifecycle test), `61ef948` (Activity wiring), `2e903eb` (manifest registration).
  - CI validation: [Android quality Run #48854652198](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48854652198); downloaded and manually inspected API 26 and API 35 XML artifacts. Each API: 47 instrumentation + 63 JVM tests, zero failures/errors/skips.

- Source audit findings:
  1. `MainActivity` owns a lazy `MedCabineDatabase` and constructs repositories and ViewModel factories in every `onCreate`.
  2. The Activity-scoped `ViewModelProvider` retains existing ViewModels across configuration changes. Those ViewModels retain repositories/DAOs from the previous Activity instance, while the recreated Activity has already evaluated its lazy database and built a second repository graph. This can leave a newly opened database unused while the retained ViewModels continue to reference the old graph.
  3. The Activity does not explicitly close the database. Database-owning repositories retain the Room instance and DAO references; several ViewModels launch finite operations in `viewModelScope`, and other ViewModels expose long-lived Room Flows to UI collectors.
  4. There is no application-level database-session owner or single quiescence gate. Calling `RoomDatabase.close()` alone would not prove that pending repository operations and Flow collectors have stopped.
- Decision:
  1. Introduce one application-owned `DatabaseSessionController` as the only authority that opens, publishes, quiesces and closes the production Room session. Activity recreation must attach to the existing session and must never independently create another database or repository graph.
  2. Represent each opened database and its repositories as one immutable, generation-tagged session. No repository, DAO or ViewModel from an older generation may be reused after the session is retired.
  3. Before restore replacement, atomically stop admitting new database work; cancel and await session-owned Flow collectors; drain or cancel all finite operations under a defined policy; then close the single Room instance. A close is permitted only after the controller proves quiescence.
  4. Keep all database access behind the session boundary. Do not expose raw DAOs or the database to UI code or to the filesystem swapper. The restore coordinator receives a narrow, testable quiescence/retirement capability rather than direct access to application repositories.
  5. After replacement/recovery, open a fresh production-factory Room instance, validate it, publish a new session generation, and construct a fresh repository/ViewModel graph. Reject stale-generation work rather than silently redirecting it to the new database.
  6. On process startup, journal recovery and candidate validation must run before publishing/opening the normal application database session. An interrupted or ambiguous state must preserve all candidates and fail closed.
- Required proof before implementing the filesystem swap:
  - Activity configuration recreation reuses exactly one Room instance and one repository graph; no duplicate open database is created.
  - Quiescence prevents new reads/writes, cancels Flow collectors, and waits for active writes to finish before close.
  - A retired generation rejects stale repository/operation access; a fresh generation works after reopen.
  - Close and reopen are idempotent and safe under repeated lifecycle events.
  - Process-death tests prove recovery runs before normal Room publication.
  - Run the complete API 26/API 35 regression and inspect the XML reports, including zero failures/errors/skips.
- Consequences: the next implementation stage is the session ownership/quiescence layer and its lifecycle tests, not the filesystem swapper. Fault-injected swap/recovery tests remain mandatory afterwards. SAF backup/restore UI remains blocked.
- Audit scope: `MainActivity.kt`, `MedCabineDatabaseFactory.kt`, `MedCabineDatabase.kt`, and the current Workspace, Catalogue, Purchase, Payment, Operation Entry, Operation History and Dashboard ViewModels/repositories. No production code was changed during this audit.

## ADR-021 — Single-driver SQLite architecture for consistent snapshots

- Status: **Production single-driver migration completed and verified.** The earlier mixed-driver snapshot candidate remains rejected and removed; it is not a production backup mechanism.
- Snapshot failure evidence: runs #48734045826 and #48736439535 failed the concurrent-writer snapshot candidate with `SQLiteDiskIOException / SQLITE_IOERR_SHORT_READ`. Artifact 16496852524 contained 38 tests: 37 passed and 1 failed; all 36 non-snapshot Room tests passed. The candidate used a separate BundledSQLiteDriver connection against the same live Room database while a Room write was active. The exact low-level cause was not proven, so this candidate remains rejected.
- A direct platform `VACUUM INTO` shortcut is not acceptable for minSdk 26: the platform SQLite version predates SQLite 3.27, where `VACUUM INTO` was introduced.
- Production migration completed:
  1. All six migrations expose equivalent Room 2.8 `SQLiteConnection` and legacy `SupportSQLiteDatabase` callbacks, delegating to the same SQL statements.
  2. All multi-write repository operations use the shared `useWriterConnection` + `immediateTransaction` helper. Single-row DAO operations remain ordinary Room DAO writes.
  3. Repository instrumentation fixtures use `BundledSQLiteDriver`; direct Room `openHelper` test queries were replaced with `useReaderConnection` + `usePrepared`.
  4. Added `MedCabineDatabaseFactory` as the single production Room configuration. It selects `BundledSQLiteDriver` and registers the full v1→v7 migration chain. `MainActivity` now uses this factory.
  5. Lifecycle and all three migration tests use the same factory as production.
  6. API 26/35 proof passed on Android quality Run #48747668928 (test-only configuration): each API had 37/37 instrumentation and 33/33 JVM tests.
  7. Production-factory regression passed on Run #48749071609: API 26 artifact 16502992530 and API 35 artifact 16503007202 each contain 37/37 instrumentation and 33/33 JVM tests, zero failures/errors/skips. Both reports include the lifecycle case and all three migration cases; BackupArchiveCodec passed 8/8 on both.
- No production code uses `openHelper` or raw `SupportSQLiteDatabase` access outside the dual migration overloads. Room DAO reads/writes and writer-connection transactions are the only production database access paths reviewed for this activation.
- Next: design a Room-owned consistent snapshot operation that uses the single configured driver and serializes against Room writers. Do not implement SAF, export or restore until concurrent-writer snapshot tests pass on API 26 and API 35, including process/data-integrity checks.
- Room 2.8 supports dual migration callback overloads; with `setDriver`, Room uses the SQLiteConnection callback. Both overloads delegate to identical SQL.
- References: https://developer.android.com/training/data-storage/room/migration-2-to-3 ; https://developer.android.com/reference/androidx/room/migration/Migration ; https://developer.android.com/jetpack/androidx/releases/room ; https://www.sqlite.org/releaselog/3_27_0.html .

## ADR-020 — Local backup, restore and recovery (planned)

- Status: In progress; archive codec and production single-driver Room configuration verified, but full backup/restore is not release-ready. Run #48731882956 passed all workflow steps; downloaded and inspected XML: 8/8 `BackupArchiveCodecTest` JVM tests and 36/36 Room instrumentation tests, zero failures/errors/skips. Strict manifest parsing, stream ownership and CI report gates are in place. The mixed-driver snapshot implementation and its failing proof test were removed after SQLITE_IOERR_SHORT_READ. The single-driver Room migration is now complete, but no snapshot implementation is currently accepted. A new Room-owned snapshot proof remains the prerequisite. SAF UI, snapshot Room schema/migration validation, atomic live-database replacement, rollback and interrupted-restore recovery remain unimplemented.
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

## ADR-022 — Driver-specific SQLite constraint error assertions
**Status:** Accepted; production BundledSQLiteDriver migration verified on API 26 and API 35  
**Decision:** Tests that verify SQLite constraint enforcement must assert the semantic SQLite result (for foreign keys, result code 787 and `FOREIGN KEY constraint failed`) rather than require one Android platform exception class. Room's bundled driver may surface a different Android exception wrapper while preserving the SQLite error code/message.  
**Consequences:** The cross-workspace product-code test accepts `SQLiteConstraintException` or the bundled-driver wrapper only when the exact foreign-key failure signature is present. It continues to verify that the rejected row was not persisted. This does not weaken database constraints or the test gate. The corrected suite and production factory were verified on API 26 and API 35; the assertion remains semantic and still requires proof that the invalid row was not persisted.



## ADR-023 — Non-destructive restore preflight before database replacement
**Status:** Accepted; implementation and test verified on API 26 and API 35

**Context:** A backup archive can pass ZIP/manifest/SHA-256 checks while its SQLite database is structurally invalid, violates foreign keys, or cannot be migrated to the schema used by the installed app. Replacing the live database before these checks would risk irreversible data loss.

**Decision:** Restore validation must happen against an isolated copy in the app's database directory using the same production MedCabineDatabaseFactory and BundledSQLiteDriver as the live app. Room must successfully open/validate the schema and apply supported migrations. The validator must then pass SQLite integrity_check, foreign_key_check and a current-schema-version check. The result is an owned temporary database file that is deleted on close; validation must not open, close, or modify the live database.

**Consequences:** This preflight is not permission to replace the live database. SAF integration, live database quiescence/close, atomic swap, rollback, interrupted-swap recovery and restart recovery remain separate blocked stages with their own fault-injection tests. No restore UI or claim of safe restore until the complete replacement protocol is proven on API 26 and API 35.


## ADR-024 — Restore replacement must be journaled and recoverable
**Status:** Design constraint accepted; implementation not started

**Context:** Restore preflight now proves that an extracted archive can be opened, migrated and checked without touching the live database. It does not prove that replacing the database is safe if the process is killed, storage runs out, or a rename/delete fails during replacement. The application currently owns a long-lived Room database instance and repositories/ViewModels that depend on it, so file operations cannot be bolted onto the backup service alone.

**Decision:** Do not implement direct overwrite or delete-then-copy. A future replacement protocol must:
1. Run only after an explicit user confirmation and a fresh validated staging copy.
2. Quiesce application writes and coordinate all database consumers; close the single production Room instance before filesystem replacement.
3. Persist a versioned restore journal with durable state transitions and enough identity metadata to distinguish the original DB, staged restored DB and rollback DB after process death.
4. Preserve the original database and all relevant SQLite sidecars as a rollback set before installing the staged database. Never delete the only known-good copy.
5. Validate the installed database through the production Room factory, schema/migration checks, SQLite integrity and foreign-key checks before committing the restore.
6. On every failure or restart, recover deterministically from the journal. If state is ambiguous, fail closed and preserve all candidate files for diagnosis; never guess and delete.
7. Remove rollback/journal/staging files only after the installed DB has been reopened and validated and the application has resumed safely.

**Required fault-injection matrix before enabling SAF restore:** process death before/after every durable journal write; failure moving each DB/sidecar; no space/permission failure; corrupted staged DB; invalid installed DB; rollback failure; repeated recovery invocation; missing/partial journal; stale sidecars; app restart with active repositories. Verify original data remains recoverable in every non-committed state on API 26 and API 35.

**Consequences:** ADR-023 preflight is necessary but insufficient. No SAF restore UI, direct database replacement, or claim of restore safety until this protocol is implemented and the complete fault-injection matrix passes. The existing MainActivity's lazy Room ownership and ViewModel/repository graph must be refactored into a coordinated database lifecycle owner before replacement is attempted.


## ADR-025 — Pure deterministic restore recovery planning

- **Status:** Implemented; current API 26/API 35 CI validation pending.
- **Decision:** Recovery interpretation must be a pure function of the committed `RestoreJournalRecord` and a point-in-time inventory of the live, staged and rollback database files. It returns one explicit action and a human-readable rationale; it performs no I/O, Room access, validation, rename or deletion.
- **Actions:** no pending restore; abort before swap; install staged candidate; validate installed candidate; restore original; finalize committed restore; finalize rolled-back restore; or preserve all files and require review.
- **Safety rule:** Any layout not uniquely covered by a tested state transition fails closed. The future coordinator must re-check the inventory and validate the selected database immediately before mutation. Planner output alone is never authorization to delete or replace files.
- **Consequences:** Added 18 JVM tests and a CI gate requiring all 18 with zero failures/errors/skips. This does not implement the coordinator, sidecar handling, process-death recovery, Room lifecycle ownership, SAF or restore UI. Those remain blocked until fault-injection proof passes on API 26 and API 35.


## ADR-026 — Revalidate staged database after interrupted restore

- **Status:** Safety refinement implemented; fresh API 26/API 35 CI validation pending.
- **Context:** A staged database file may exist after process death, but file existence does not establish that its contents remain intact or that it is the same validated candidate previously inspected. The file may have been truncated, replaced, or corrupted before recovery.
- **Decision:** When the journal is in `ORIGINAL_MOVED` and a staged candidate exists, the pure recovery planner must return `VALIDATE_STAGED_DATABASE`, never an install action. The recovery coordinator must reopen the candidate through the production Room factory and repeat schema, integrity and foreign-key validation immediately before installation. Validation failure must preserve the original rollback database and fail closed.
- **Consequence:** Updated the planner enum and regression test. No filesystem mutation is implemented by this change. Installation remains blocked until a future coordinator enforces the validation result and crash-injection tests prove the full protocol.


## ADR-028 — Database operation leases and coordinated quiescence

- **Status:** Design constraint accepted; the first standalone lease-gate primitive and seven JVM tests are submitted for CI validation. Repository integration and UI collector shutdown remain unimplemented. No database close or replacement API is authorized by this ADR alone.
- **Context:** The application-owned session removes duplicate Room ownership during Activity recreation, but repositories still expose Room-backed Flows and execute finite suspend operations. WorkspaceViewModel also retains a stateIn(WhileSubscribed(5_000)) collector. A counter that tracks only writes, or a gate that waits without coordinating UI collectors, would not prove that Room is unused before close.
- **Decision:**
  1. Every finite repository operation that can touch Room must hold a session-generation-bound operation lease for its complete database lifetime, including all suspensions and transaction completion. Cancellation and exceptions must release the lease in finally.
  2. Every Room-backed Flow must acquire an observation lease when collected, not when the Flow object is created. The lease remains held until collection completes or is cancelled and must be released in finally. Merely returning a Flow must not count as an active database consumer.
  3. The session gate must reject new operation and observation leases once quiescence begins. It must distinguish active finite operations from active Flow collections so diagnostics and timeout handling can identify what is preventing drain.
  4. Quiescence is a coordinated protocol, not a blind database close: first stop new admissions; then transition the application presentation/session host into a state that disposes every UI-owned Room Flow collector (including the workspace root collector and WhileSubscribed stateIn source); then await all observation and operation leases to drain; only then may the controller close Room.
  5. The gate must not cancel arbitrary parent/lifecycle Jobs from inside a repository Flow. UI collection shutdown must be explicit and owned by the application session host, with tests proving collectors have actually completed. A timeout or cancellation before drain leaves Room open and preserves all files; it must never fall through to close or swap.
  6. Every lease carries the immutable session generation. Once a session is retired, stale repositories must reject new access; they must never silently redirect an old operation to a newly opened database.
  7. Reopening creates a new Room instance and repository graph and publishes a new generation only after production-factory open and validation succeed. A failed open must leave no partially published session and must preserve the original failure if cleanup also fails.
- **Required proof before exposing close/quiesce APIs:** deterministic JVM tests for admission, concurrent leases, operation completion, cancellation, Flow collection/release, quiescence with active collectors, timeout/failure without close, resume after an aborted quiescence, stale-generation rejection, and idempotent state transitions; Android instrumentation on API 26 and API 35 must prove the actual Compose/ViewModel collectors are disposed before Room closes and a fresh graph works after reopen.
- **Consequences:** Implement the lease primitive and exhaustive concurrency tests first; then integrate all repository suspend methods and Room-backed Flow factories; then introduce an application-owned presentation/session host to dispose collectors; only after the complete drain proof may DatabaseSessionController gain a close/reopen API. Filesystem replacement, SAF restore and restore UI remain blocked.
- **Explicit non-goal:** Do not solve collector shutdown by cancelling an arbitrary Activity, ViewModel or parent coroutine Job from a repository. That can terminate unrelated UI work and is not an acceptable quiescence mechanism.


## ADR-029 — Shared session leases for operation and dashboard repositories

- **Status:** Accepted; implementation submitted for API 26/API 35 validation.
- **Context:** The shared session gate already protects workspace and catalogue repositories, but purchases, payment allocations, expenses, income, transfers, operation history, balances and dashboard queries still accessed the same Room instance without leases. Closing Room while any of these consumers remained active would violate ADR-028.
- **Decision:**
  1. Inject the exact session-owned `DatabaseOperationGate` into `OperationRepository` and `DashboardRepository`; production repositories must not create independent gates.
  2. Each operation/history/total/open-balance Flow acquires one observation lease per collection and holds it until cancellation or completion.
  3. Dashboard's combined monthly-totals and outstanding-balance Flow acquires one lease around the combined collection, not separate nested leases for each DAO source.
  4. Purchase, payment allocation, transfer, expense and income writes each acquire one operation lease spanning the complete database operation and Room transaction. Expense/income share the private `recordSimple` entry point so they do not acquire nested leases.
  5. Existing standalone repository constructors retain a default gate for test/source compatibility; the production `DatabaseSessionController` always injects its one shared generation gate.
- **Required proof:** Android instrumentation must prove each operation Flow holds/releases a lease on collector lifecycle; the dashboard combined Flow holds/releases one lease; every write category is rejected after quiescence with no partial DB writes. Run the complete API 26/API 35 matrix and inspect XML reports before accepting the implementation.
- **Consequences:** This closes the repository layer for purchase/finance/history/dashboard access only after validation. It does not prove UI collector disposal or authorize Room close/reopen, restore replacement, SAF or backup/restore UI; those remain blocked by ADR-028.


## ADR-030 — Session-owned presentation lifecycle for database quiescence

**Status: Accepted for the presentation lifecycle foundation; full Compose collector-drain proof pending.**

- A single Application-owned `SessionPresentationLifecycleHost` is supplied as the Compose `LocalLifecycleOwner`. It mirrors the currently attached Activity lifecycle while retaining a CREATED state across Activity recreation.
- Quiescence pauses this host to CREATED so all lifecycle-aware Compose collectors using the session owner stop collecting. The Activity lifecycle remains untouched.
- The Application orchestration pauses presentation on the main dispatcher before awaiting the shared `DatabaseOperationGate`. Aborted quiescence drains all remaining leases before reopening the gate and resuming presentation.
- Workspace's `WhileSubscribed` stop timeout is zero; no delayed upstream subscription may retain an observation lease after the UI unsubscribes.
- The host does not cancel arbitrary coroutine Jobs and does not close or replace Room. No restore/swap/SAF capability is enabled.
- Remaining proof required: Compose instrumentation must demonstrate root and nested screen collectors stop, lease counters drain, timeout/cancellation leaves Room open, abort resumes collectors, and Activity recreation does not leak the old owner. Until then, live database replacement remains blocked.


## ADR-031 — Fault-injected restore recovery executor boundary

- **Status:** Design accepted; journal durability fault-injection seam and tests implemented, cross-API validation pending.
- **Context:** The restore journal record, durable journal store, deterministic recovery planner, non-destructive staging validator and application-level quiescence foundation exist. There is still no filesystem replacement executor. The planner is pure decision logic and must not be mistaken for proof that a real interrupted swap can recover safely.
- **Implementation progress (inventory only):** `DatabaseFileSet` now describes the primary database plus `-wal`, `-shm`, `-journal` and `.lck` members. Its read-only inspection classifies absent, regular and invalid entries; symlinks, directories and unsafe paths fail closed. Eight JVM tests and an exact-count CI gate are added. Cross-API validation of this slice is pending. This is not yet a filesystem mover or restore executor.
- **Decision:**
  1. Implement the recovery executor behind a narrow injectable filesystem interface. Production implementation may operate only on app-private, operation-ID-bound database paths; tests use a deterministic in-memory or temporary-directory implementation with explicit fault points.
  2. Keep planning separate from effects: every executor pass reads the committed journal and actual file inventory, asks RestoreJournalRecoveryPlanner for one action, rechecks preconditions immediately before each mutation, then persists the next durable phase.
  3. Treat journal-write exceptions as uncertain outcomes. Re-read and checksum-validate the journal before selecting another action; never assume a failed write means the previous phase remains committed.
  4. Model the database and SQLite sidecars (-wal, -shm, -journal, .lck) as one owned file set. A move/restore is successful only if the complete expected set has a verified destination; partial moves preserve all surviving candidates and trigger recovery, never cleanup.
  5. Validate staged and installed candidates with the production Room factory, current schema/migrations, integrity_check and foreign_key_check before advancing to an irreversible terminal phase.
  6. Rollback data remains protected until the restored candidate has been reopened and validated and the application session has safely resumed. Cleanup is a separately journaled terminal action and must be idempotent.
  7. Ambiguous, corrupt, unowned, symlinked or unexpected files fail closed: preserve all candidates and journal evidence for diagnosis. No best-effort deletion.
- **Required fault-injection matrix:** failure before/after every journal write; failure before/after each database and sidecar move; partial move; journal checksum corruption/truncation; process restart at every persisted phase; missing/extra candidate; no-space and permission failures; staged/installed validation failure; rollback failure; repeated recovery; cleanup failure after commit. Assert both resulting file inventory and recoverability of the original database, not merely the selected planner action.
- **Validation gates:** deterministic JVM tests for each fault point and idempotent reruns; Android instrumentation on API 26 and API 35 using actual app-private files and the production Room factory; inspect XML reports and verify original sentinel data remains readable after every non-committed scenario.
- **Explicit non-goals:** This ADR does not authorize production database close/reopen, live database rename/swap, SAF, backup/restore UI, or user-facing restore. Those remain blocked until the full executor and application-session handoff are independently reviewed and proven.

## ADR-032 — Durable per-member database file-set move ledger

- Status: **Design implemented as a pure immutable progress model; API 26/API 35 CI validation pending. No filesystem mover is authorized by this ADR.**
- A SQLite database and its known sidecars (-wal, -shm, -journal, .lck) are one ownership set. A partial move is not a successful move and must never be hidden by treating missing sidecars as harmless.
- Every member has one durable status: ABSENT, PENDING, MOVE_INTENT, or MOVED. The ledger always contains all five members in a fixed order, including members absent in the initial inventory.
- The executor protocol, when separately implemented, must persist MOVE_INTENT before each atomic rename and persist MOVED after it. The model itself performs no I/O and cannot move, delete, create or validate files.
- Restart reconciliation is inventory-driven:
  - MOVE_INTENT + source present/destination absent → safely return to PENDING.
  - MOVE_INTENT + source absent/destination present → recognize the rename and advance to MOVED.
  - Both present or both absent for an expected member → ambiguous; fail closed and preserve candidates.
  - An initially ABSENT member must remain absent on both sides; any unexpected appearance is ambiguous.
  - MOVED must continue to match source absent/destination present.
- Sidecar-only inventory is rejected because it does not establish a valid source database. Unsafe or invalid file-set inventory is rejected before a ledger is created.
- Added DatabaseFileMoveLedger and 11 JVM tests covering stable member enumeration, write-ahead intent, completion ordering, both crash-window outcomes, ambiguous inventories, absent members, sidecar-only inventory and ledger integrity.
- CI now requires exactly 11 DatabaseFileMoveLedgerTest cases and rejects failures/errors/skips.
- No filesystem operation, Room close/reopen, database swap, SAF access or cleanup is implemented here. The next slice is an injectable filesystem adapter and a fault-injected executor operating only in isolated temporary directories. Production wiring remains prohibited until every member-level crash boundary, journal durability boundary, restart recovery and API 26/API 35 regression is proven.
### ADR-032 validation failure analysis and corrective actions (2026-12-12)

- The first API 26/API 35 matrix failed at Kotlin compilation in DatabaseFileMoveLedger.kt: the backslash path-separator guard contained an invalid Kotlin character escape. This was a source compilation defect, not a failing ledger assertion.
- Corrected the guard to compare against `92.toChar()`, avoiding ambiguous escaping, and added a regression test rejecting Windows-style separators in both source and destination names.
- Expanded the strict CI expectation from 10 to 11 move-ledger tests.
- The API 35 run also encountered repeated transient Gradle plugin-marker resolution failures for the already-used Kotlin Compose plugin. The retry helper now permits up to five attempts with increasing waits, but still exits non-zero after exhaustion and never retries deterministic compile/test failures.
- Corrective commits: 491ad189b7181e3b5b785866267988e18978b5f5 (source), 4054d019d1d0b0f0d10597ce3ec07bebd09c6916 (regression test), 1ea94bbefeadd06362396d7fb50e864dcb1adad9 (CI gate), 6533be2647755c145f69dbd714bbb183b7c5bcb9 (transient repository retry).
- The failed runs #48894783185 and #48894788540 are not accepted as validation. A fresh full push/PR matrix is required, followed by XML inspection on both API levels.

## ADR-033 — Operation-scoped database filesystem boundary

- **Status:** Initial boundary and temporary-directory tests implemented; API 26/API 35 CI validation pending. No production wiring or live database operation is authorized.
- **Context:** The per-member move ledger now describes write-ahead intent and restart reconciliation, but it must not call arbitrary filesystem APIs or accept arbitrary paths. A narrow adapter is required before an executor can be tested.
- **Decision:**
  1. Expose only three operations to the future executor: inspect a known database file set, atomically move one member, and fsync the containing directory.
  2. Scope the concrete adapter to one UUID operation and exactly three basenames: `med-cabine.db`, `med-cabine-restore-<operationId>.db`, and `med-cabine-rollback-<operationId>.db`. No caller-provided directory traversal or arbitrary file names.
  3. Require an existing app-private directory; reject a symlink directory and any symlink/non-regular member. Destination must be absent and source must be a regular file immediately before a move.
  4. Require `ATOMIC_MOVE`; never fall back to copy/delete or non-atomic rename. Serialize preflight+move within the single application process. This is not a multiprocess lock; production use remains prohibited until the app's single-process assumption is confirmed for the final manifest and session design.
  5. Keep directory fsync explicit so the executor can order it between atomic rename and durable MOVED-ledger persistence. Any exception after rename is an uncertain outcome; caller must re-inspect and reconcile, never repeat blindly.
  6. Add fault checkpoints before/after rename and before/after directory fsync. Tests operate only in isolated temporary directories and inject fsync; no app database path is passed by production code.
- **Required next step:** Implement durable per-member ledger serialization/storage and the executor protocol: persist MOVE_INTENT → recheck inventory → atomic member move → directory fsync → re-inspect → persist MOVED. On any uncertain write/move/fsync result, reread the durable ledger and actual inventory before choosing the next action. Add restart, partial-set, collision, no-space/permission, and every-boundary fault tests.
- **Explicit non-goals:** No Room close/reopen, live DB move, SAF, restore UI, cleanup, rollback deletion or application wiring. The adapter is currently internal and unused by production flows.

### ADR-033 implementation review — constructor failure and correction (2026-12-12)

- The first PR matrix exposed a Kotlin initialization-order error in the new adapter: the default constructor lambda referenced an instance method before the instance had completed initialization (`Cannot access '<this>' before the instance has been initialized`). This was a deterministic source defect; the subsequent missing instrumentation report was only a downstream consequence.
- Changed the constructor to accept an optional sync override and initialize the default action in the class body after the directory property. Tests continue to inject a no-op or failing fsync action, so JVM tests never call Android's `Os.fsync`.
- Also made every new JUnit test method explicitly return `Unit`, and added a pre-rename failure test proving the source bytes remain intact and the destination remains absent. The strict CI expectation is 9 tests.
- Corrective commits: 45861f4913141614ad0aff4da6eed161b699a78e (explicit test return types), d6ced260dcfc2c542433e0c25251e0d8fc77f5c3 (pre-rename fault test), 05716b7d3530f63a3e23c75fd89530bfbddfdc19 (9-case gate), 2cd46d9d7ca363f0cd628de8a006fed030c01d98 (constructor fix).
- The earlier runs are not accepted as validation. Fresh push run #48898278595 and PR run #48898283835 are queued; API 26/API 35 and all XML reports must pass before this boundary is accepted.


## ADR-034 — Durable per-member move ledger and executor

- **Status:** Initial implementation and expanded fault-injection matrix implemented. API 26/API 35 validation is running for the expanded matrix; the earlier baseline suite has passed on both APIs. Not wired to the application or live restore path.
- **Context:** The operation-scoped filesystem boundary and immutable per-member ledger are now available. A safe executor must enforce the durable ordering and recover from uncertain writes or rename outcomes without guessing.
- **Decision:**
  1. Persist a strict versioned ledger bound to one UUID operation. The codec validates exact properties, all five ordered members, known states, UTF-8, an 8 KiB maximum and SHA-256 checksum. The checksum detects accidental corruption; it is not authentication.
  2. Store the ledger in an operation-specific app-private file. Write same-directory temporary bytes, flush and fsync, atomically rename, then fsync the directory. Never delete the committed ledger or silently treat malformed state as absent.
  3. On any ledger write exception, reread the committed ledger and continue only if it exactly equals the intended state. Otherwise fail closed.
  4. The executor ordering is durable MOVE_INTENT → re-inspect source/destination → atomic member move → directory fsync → re-inspect → durable MOVED. If a move call throws, actual inventory is authoritative: source-only returns to PENDING; destination-only is fsynced and recorded MOVED; both/neither/unsafe fails closed.
  5. On restart, reconcile all five members against inventory before further movement. A crash after rename but before directory fsync/MOVED causes the executor to fsync and then persist MOVED.
  6. Serialize the entire executor process-wide to prevent two in-process restore operations from interleaving. This is not a multiprocess lock; the app's single-process assumption must be verified before production wiring.
  7. Tests use temporary directories and injected filesystem/persistence faults. The executor does not delete files, change Room state, close/reopen the DB, perform rollback cleanup, use SAF or expose UI.
- **Expanded fault matrix:** Added three JVM tests. The first injects a directory-sync interruption at each of the five file-set members, then constructs a fresh executor to recover and verifies every source/destination file. The second injects a pre-rename I/O failure at each member (representing permission/storage failure at the filesystem boundary), verifies the current source remains intact and prior moves remain recoverable, then retries. The third introduces a previously absent SQLite shared-memory sidecar after inventory capture and verifies fail-closed behavior without deleting either candidate. These are deterministic injected failures, not tests of actual device storage exhaustion or OS permission policy.
- **Required next step:** Complete API 26/API 35 CI and inspect every JVM and instrumentation XML. Then test real process-death/restart behavior and verify the app's single-process assumption before production wiring. Do not wire the executor into live restore, close/reopen Room, perform rollback cleanup, use SAF or expose UI until those gates pass.


## ADR-035 — Process-death recovery proof and single-process production boundary

- **Status:** Verified on API 26 and API 35 (2026-12-12); no production restore wiring is authorized.
- **Context:** Constructing a fresh executor/store in one process does not prove behavior after Android actually terminates the process. The production manifest currently has no explicit secondary process, but the merged runtime component topology must be checked.
- **Decision:**
  1. Add an instrumentation-only scenario that runs a helper Service in a separate **debug-only** app process. The release manifest does not contain this helper.
  2. The helper creates an isolated five-member database-file set and persists its move ledger, then calls `Process.killProcess` immediately after the atomic rename of each member in turn (five independent crash/restart iterations), before directory fsync or durable MOVED persistence for that member. The test process waits for that PID to disappear and checks the exact partial inventory and ledger states: earlier members MOVED, the interrupted member MOVE_INTENT, and later members PENDING.
  3. A fresh helper process reopens the real ledger store, reconstructs the executor, reconciles the actual inventory, fsyncs the directory, and completes the remaining member moves. The test verifies all five destination bytes and all MOVED states.
  4. A separate instrumentation assertion enumerates the installed production application's merged activities/services/receivers/providers and requires all production components to remain in the default app process. The debug-only probe service is explicitly excluded and separately asserted to be the only secondary process in the debug test variant.
  5. This is a process-death test, not a power-loss or storage-controller durability test. It does not authorize Room closure, live DB replacement, rollback cleanup, SAF, or restore UI.
- **Required next step:** Run on API 26 and API 35, inspect the process-recovery XML and logs, and fix any platform-specific issue before accepting the proof. Then add real Room session close/reopen/recovery coordination only under a separately reviewed ADR and fault matrix.


## ADR-036 — Controlled Room session close/reopen without file replacement

- **Status:** Initial implementation candidate added on 2026-12-12; API 26/API 35 validation and failure-injection coverage are pending.
- **Context:** ADR-035 now proves that the isolated per-member file-move executor recovers after actual Android process death at all five rename boundaries, and confirms that production app components run in the default process. This still does not prove that the live Room object graph can be quiesced, closed, reconstructed and safely republished. The current `DatabaseSessionController` opens one generation (currently hard-coded to generation 1) and intentionally has no close/reopen API.
- **Scope:** Implement and test a session handoff against the **same unchanged database path**. Do not invoke `DatabaseFileMoveExecutor`, rename/copy/delete database files, perform rollback cleanup, add SAF, or expose restore UI.
- **Required lifecycle:**
  1. Serialize session transitions with a coroutine-safe controller mutex; never hold a JVM monitor across suspension.
  2. Pause the Application-owned presentation lifecycle on the main dispatcher before stopping database admission.
  3. Stop new leases on the current generation and await all finite operation and Flow observation leases. A timeout/cancellation before confirmed drain leaves the existing Room instance and every database file untouched and the gate closed to new admission until an explicit safe abort drains and resumes.
  4. Close Room only after the gate reports zero operations and zero observations. If close throws or its outcome is uncertain, fail closed: do not publish a new session and do not resume the old gate or presentation automatically.
  5. Reopen through the single production `MedCabineDatabaseFactory`, validate the same existing database (Room schema validation plus `PRAGMA integrity_check` and `foreign_key_check` using the production driver), construct a complete repository graph, and publish it atomically only after every validation succeeds.
  6. Increment the session generation monotonically. A repository/lease from an older generation must be rejected after the new session is published; generation values must never reset to 1 on a replacement.
  7. If reopen or validation fails, retain the last known database files, publish no partially initialized graph, and keep the application unavailable/fail-closed until an explicit recovery path is invoked. Do not delete, overwrite or “repair” the existing database automatically.
  8. Resume presentation only after the new generation is fully published. On an aborted pre-close attempt, reopen admission only after all old leases drain; on an uncertain close outcome, do not use the abort path.
- **Required tests:** successful same-file close/reopen and data persistence; all repository types rebound to the new generation; old-generation operation and observation acquisition rejected; concurrent transition serialization; repeated/idempotent requests; active operation and active Flow drain; timeout and cancellation before close; close exception; Room factory/open exception; schema/integrity/FK validation failure; no partial publication; presentation remains paused on uncertain close/reopen; no database-file inventory or byte changes during every scenario.
- **Validation:** run the full Android quality matrix on API 26 and API 35, inspect all instrumentation and JVM XML reports manually, and verify exact case counts with zero failures/errors/skips. Add focused fault-injection tests for each transition boundary. A green Gradle result or empty XML is not acceptance.
- **Explicit non-goals:** No live restore swap, file-move executor wiring, rollback deletion, backup/restore UI, SAF, cloud sync, or power-loss guarantee. Those require a later ADR and a separate end-to-end fault matrix.


### ADR-036 implementation candidate — 2026-12-12

- The first implementation candidate adds a coroutine-Mutex-serialized controller transition, same-name Room reopen, production-factory validation (`integrity_check`, `foreign_key_check`, `user_version=7`), monotonic generations, and fail-closed controller state.
- Application orchestration pauses/drains the presentation lifecycle, clears old Activity ViewModels, recreates the Activity, and uses generation-qualified ViewModel keys so the new Activity cannot reuse repositories from the previous session.
- An instrumentation test verifies same-file persistence and old-generation rejection.
- This is a candidate, not an accepted proof. API 26/API 35 tests and XML reports must pass; close/open/validation fault injection remains mandatory before any restore integration.


## ADR-037 — Fault-injected Room session handoff boundaries (2026-12-12)

- Status: **Implemented and verified on API 26/API 35 (2026-12-12).** PR Android quality run [#48963771974](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48963771974), commit `e3d4eb735822c02268fa7646f7876142a4e42c3f`: both API reports contain 73 instrumentation tests, zero failures/errors/skips; `DatabaseSessionControllerTest` is 7/7 on each API. JVM XML suites in both artifacts also report zero failures/errors/skips. This extends ADR-036; it does not authorize live database replacement or restore.
- Added an internal dependency boundary to `DatabaseSessionController` for the Room database opener, closer and validator. Production defaults remain the existing `MedCabineDatabaseFactory`, `RoomDatabase.close()` and the production integrity / foreign-key / schema-version checks. The seam is package-internal and exists to inject deterministic failures in instrumentation tests.
- Added three real-Android instrumentation failure cases:
  1. Close throws after the underlying Room instance closes: the old gate remains QUIESCING (not falsely marked CLOSED) and the controller becomes permanently FAILED for this process.
  2. Opening the next Room instance fails after the old instance was closed: the old generation remains CLOSED and no new generation is published.
  3. Validation fails on the unpublished candidate: the candidate is closed, the previous generation remains CLOSED, and the controller stays FAILED.
- The CI report gate requires exactly seven `DatabaseSessionControllerTest` cases, including the existing same-file handoff and all three named failure-injection cases; instrumentation minimum raised accordingly.
- The tests deliberately use unique database filenames and isolated controller instances so they cannot interfere with the Application-owned session used by the UI tests.
- No live file move, copy, deletion, rollback cleanup, SAF or restore integration is introduced. Passing this phase would establish only same-file Room lifecycle failure behavior; a separate recovery protocol is still required before any restore integration.


## ADR-038 — Concurrent Room handoff waiter cancellation (2026-12-12)

- Status: **Implementation added; API 26/API 35 validation pending.** This is a focused extension of ADR-036/037 and does not authorize live database replacement or restore.
- Added an instrumentation scenario that deliberately pauses the first Room handoff during candidate validation while a second caller waits on the controller transition mutex. The waiting caller is then cancelled; the active transition must still finish and publish exactly one next generation.
- The test verifies the old gate reaches CLOSED, the replacement gate is OPEN, and the controller exposes the one successfully published replacement. This protects against cancellation of a queued transition corrupting the active handoff or causing duplicate generation publication.
- CI now requires exactly eight DatabaseSessionControllerTest cases and at least 57 Android instrumentation tests, including the new named concurrency/cancellation case.
- **Validation pending:** full API 26/API 35 matrix and manual inspection of Android/JVM XML reports. No live file movement, rollback cleanup, SAF or restore UI is included.


## ADR-038 — Concurrent Room handoff waiter cancellation (2026-12-12)

- Status: **Implemented and verified on API 26/API 35.** PR Android quality run [#48979196912](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48979196912), commit `731c877de6374cdf845d4934acc2df9dd6aab14c`.
- Both API jobs completed successfully. Downloaded and manually inspected both XML artifacts: API 26 and API 35 each report **194 tests, 0 failures, 0 errors, 0 skipped**. `DatabaseSessionControllerTest` is exactly **8/8** on each API, and `cancelledConcurrentReopenWaiterDoesNotInterruptActiveHandoff` passed on both.
- The test holds the first reopen during candidate validation, queues a second caller on the transition mutex, cancels the waiting caller, then proves the active handoff publishes exactly one replacement generation; the previous gate is CLOSED and the replacement gate is OPEN.
- This validates cancellation isolation for a queued same-file Room handoff only. It does **not** authorize live database file replacement, rollback cleanup, SAF, restore UI, or claim power-loss durability.
- PR #1 remains Draft/open/unmerged; `main` is untouched.


## ADR-039 — Cancellation during application-level Room quiescence (2026-12-12)

- Status: **Implemented and verified on API 26/API 35 (2026-12-12).** PR Android quality run [#48983320010](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48983320010); push run [#48983317346](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48983317346). Both APIs: 75 instrumentation + 120 JVM = 195 tests, zero failures/errors/skips; `DatabaseSessionControllerTest` 9/9, including the new cancellation case. See validation addendum below.
- Added `cancelledApplicationReopenBeforeRoomCloseCanBeExplicitlyAborted`: hold an operation lease, start the Application-owned reopen, wait until presentation is paused and admission is QUIESCING, cancel the caller, and verify the old session remains published and the active lease is still held. After releasing the lease, explicit abort must reopen the same gate and resume presentation.
- CI now requires exactly nine `DatabaseSessionControllerTest` cases, exactly one named application-quiescence cancellation case, and at least 58 Android instrumentation tests, with zero failures/errors/skips.
- The intended contract is explicit: cancellation before Room close leaves the application paused/quiescing and requires an explicit safe abort after leases drain. It must never silently resume while a database consumer is still active.
- **Validation pending:** full API 26/API 35 PR matrix and manual inspection of Android/JVM XML reports. Live file movement, rollback cleanup, SAF and restore UI remain blocked.


### ADR-039 validation — verified (2026-12-12)

- Verified on commit `c3dea22f8a2149af32af49735bbaf0b34494e564`, PR Android quality run [#48983320010](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48983320010); push run [#48983317346](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48983317346) also passed.
- Both API 26 and API 35 PR jobs completed successfully. All four push/PR API-specific artifacts were downloaded and inspected. Each artifact contains **75 Android instrumentation tests + 120 JVM tests = 195 tests**, with **0 failures, 0 errors and 0 skipped**.
- `DatabaseSessionControllerTest` is exactly **9/9** on API 26 and API 35. The new `cancelledApplicationReopenBeforeRoomCloseCanBeExplicitlyAborted` test is present exactly once and passes on both APIs.
- This verifies cancellation while application quiescence is waiting for a live operation lease, before Room close. The session remains published, gate stays QUIESCING and presentation stays paused until the lease drains and explicit abort resumes the old session.
- It does not authorize cancellation after Room close, live database file replacement, rollback cleanup, SAF, restore UI or a power-loss durability claim. PR #1 remains Draft/open/unmerged; `main` is untouched.


## ADR-040 — Cancellation after Room close during candidate validation (2026-12-13)

- **Status:** Implemented; API 26/API 35 validation pending.
- **Context:** ADR-039 proves cancellation while quiescence is still waiting for active leases, before Room closes. It does not cover cancellation after the old Room instance has closed and the replacement candidate has been opened but not yet validated.
- **Decision:** Add a real-Android instrumentation test using a unique database file and injected validation barrier. The test waits until the candidate has been opened and validation is suspended, confirms the old Room instance and old gate are closed, then cancels the transition.
- **Required outcome:** The unpublished candidate must be closed, the old session must not be republished, and subsequent `currentSession()` calls must fail closed. No database file is deleted, renamed, copied or repaired by this test.
- **Cancellation boundary:** The file replacement callback remains protected by `NonCancellable`; cancellation during post-close Room candidate validation is different and must leave the controller unavailable rather than guessing which database is safe.
- **CI:** Raise the exact `DatabaseSessionControllerTest` gate from 11 to 12. Both API 26 and API 35 must execute the case with zero failures/errors/skips before this phase is accepted.
- **Non-goals:** This does not authorize live file replacement, rollback cleanup, SAF, restore UI, or power-loss durability claims. PR #1 remains Draft/open/unmerged; `main` is untouched.


### ADR-040 validation addendum — verified (2026-12-13)

- Verified on commit `d47d9d153ddce356b7cca4e1169b7af748f360a3`, Android quality run [#49140126421](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49140126421).
- API 26 and API 35 both passed. Manually inspected each API-specific artifact: **102 Android instrumentation + 181 JVM tests**, zero failures, errors or skipped tests. `DatabaseSessionControllerTest` is 13/13 on each API.
- The new durable-file-replacement cancellation test confirms the callback completes under `NonCancellable`; cancellation then propagates before opening or publishing a candidate Room session. The controller remains fail-closed.
- This validates the cancellation boundary only. It does not authorize live restore wiring or rollback cleanup.
- Next: review the complete restore state machine across SAF import, preflight validation, durable move ledgers, journal recovery, startup inspection and Room session handoff. No live database path may be replaced until every transition and failure boundary has an end-to-end fault matrix and API 26/API 35 proof.
