## 2026-12-11 — Add deterministic restore recovery planner

- Added a pure decision planner for restart recovery across PREPARED, ORIGINAL_MOVED, RESTORE_INSTALLED, COMMITTED and ROLLED_BACK journal phases.
- Planner output is an explicit action plus rationale. It performs no filesystem or Room operations and fails closed when journal/file state is missing, contradictory or ambiguous.
- Added 18 JVM tests and a mandatory CI report gate requiring exactly 18 passing planner cases.
- RestoreJournalStore stage was verified on Run #48837127504: API 26 and API 35 each passed 46 instrumentation and 45 JVM tests, with zero failures/errors/skips; all five store tests passed on both APIs.
- Initial planner CI Run #48841245415 passed on API 26 and API 35. Both XML artifacts were inspected: each had 46/46 instrumentation and 63/63 JVM tests, zero failures/errors/skips; all 18 planner tests passed on each API.
- Safety review found that file existence alone must not authorize installation after restart. Changed the ORIGINAL_MOVED action from INSTALL_STAGED_DATABASE to VALIDATE_STAGED_DATABASE and updated the regression test. The refinement is awaiting fresh CI; no live database replacement, rollback executor, Room lifecycle refactor, SAF or restore UI is enabled.
- Commits: planner d8c02f934b76bebde1cc81b8367a5cbaead21654; tests 7ec9a398744228827e87d2f499340f393aef85ed; CI gate cc8dc3218ad50a888875e6c2eab9ea0d23e0aeb5.

## 2026-12-11 — Implement durable restore journal storage

- Added RestoreJournalStore with same-directory temporary writes, file fsync, atomic POSIX rename and parent-directory fsync.
- Added SHA-256 integrity checksum and strict bounded UTF-8 decoding. Corrupt committed journals are rejected and preserved; incomplete temporary files are ignored.
- Added safe-child/symlink checks and process-wide in-process serialization across store instances.
- Added five Android instrumentation tests and a mandatory CI gate requiring all five.
- Run #48835231799 is pending; no pass is claimed until both API 26/API 35 XML reports are inspected.
- This stage still does not replace or move the live database, recover process death, coordinate Room consumers, or implement rollback/SAF.

## 2026-12-11 — Verify restore journal foundation and harden operation identity

- Run #48827452276 passed on API 26 and API 35. Downloaded and manually parsed both artifacts: each has 41/41 instrumentation tests and 33/33 JVM tests, with zero failures/errors/skips. RestoreJournalRecordTest passed 10/10 on both APIs.
- Source review found that staged and rollback filenames could each be syntactically safe while referring to UUIDs unrelated to operationId. Hardened the record so both filenames must be derived exactly from the operation UUID.
- Added two regression tests (rollback path traversal and cross-operation filename mismatch), bringing the journal suite to 12 cases; CI now requires all 12.
- Identity-hardening CI is pending on API 26/API 35: [Run #48833243548](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48833243548). Do not mark this follow-up verified until its two XML artifacts are inspected.
- Commits: source 58dc7bb3a7aa5e0d128238a369f9ed8aac3a87ed; tests ce711137b50f894ef76524aec169bce24a90166b; CI gate fb285795f97234bdc21ff189ee0177d25edb6bcb; project state 20bbb949d4f1dffd903455c0b412ec8a18e70c4a.

## 2026-12-11 — Start restore journal foundation (CI pending)

- Added RestoreJournalRecord and RestoreJournalPhase as a strict, versioned, path-safe journal representation and constrained phase transition model. No live DB or filesystem mutation is performed.
- Added 10 JVM tests and strengthened the CI gate to require all 10 tests.
- CI #48827452276 is running on API 26 and API 35. The stage remains unverified pending actual XML report review.
- Commits: bf8493921e4222d2b28e203134412cd891c8a6cc; 32439d8d794d72875dc04de514c2576df240e3de; d25719c037b5108bd0da453e7bc3d697744e9816.

## 2026-12-11 — Verify isolated restore preflight on API 26 and API 35

- Run #48821412214 completed successfully on API 26 and API 35. Both XML artifacts were downloaded and parsed: 41/41 Android instrumentation tests and 33/33 JVM tests on each API, zero failures/errors/skips.
- BackupRestoreValidatorTest executed and passed on both APIs, covering archive creation/extraction, production Room open/migration, integrity and foreign-key checks, current schema verification, live DB preservation, and staged DB cleanup.
- Updated ADR-023 to verified. Added ADR-024 to define the required journaled replacement/recovery protocol and fault-injection matrix. This is a design constraint only; live DB replacement and SAF restore remain unimplemented and blocked.
- Evidence: [Run #48821412214](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48821412214); API 26 artifact 16543812127; API 35 artifact 16544351585.

## 2026-12-11 — Add isolated Room restore preflight (CI pending)

- Added BackupRestoreValidator: copies the archive-extracted SQLite file to a unique app-database staging name, opens it through the production MedCabineDatabaseFactory, lets Room validate/apply supported migrations, then checks integrity_check, foreign_key_check and schema version 7.
- The validator never opens, closes or replaces the live database. It returns an owned temporary validated file; close deletes the database and sidecars. Failure paths also attempt cleanup and preserve cleanup errors as suppressed exceptions.
- Added BackupRestoreValidatorTest to exercise archive → extraction → production Room preflight → reopen/read/integrity → cleanup while confirming the live database remains readable.
- Raised the strict Android instrumentation minimum to 41 and require the restore validator test class in the XML report.
- Commits: validator 523a08ead87393c2818a651952e5aa51e671a1af; test f89d7c6f1dced60cc988df7931ae7c637ca571a6; CI gate 439498bde680e77528c353db79f17a38f3accc5f.
- CI is pending on API 26/API 35: [Run #48821412214](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48821412214), [Run #48821394482](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48821394482). Do not call this stage verified until both reports are inspected.

## 2026-12-11 — Verify Room-owned snapshot and archive service on API 26/35

- Android quality Run #48756366623 completed successfully on API 26 and API 35.
- Downloaded and manually parsed both XML artifacts: each API reported **40/40 Android instrumentation tests** and **33/33 JVM tests**, with zero failures/errors/skips.
- Both Android reports include passing RoomOwnedSnapshotProbeTest, RoomOwnedSqliteSnapshotterTest and BackupArchiveServiceTest; the archive service round-trip, Room-owned snapshot integrity/foreign-key checks and temporary-file cleanup were exercised on both APIs.
- The prior snapshot-service failure was a leftover SQLite .lck sidecar after close. Explicit sidecar cleanup is included in the passing implementation.
- Evidence: [Run #48756366623](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48756366623); API 26 artifact 16508011784, API 35 artifact 16506187828.

## 2026-12-11 — Move Room instrumentation tests onto BundledSQLiteDriver

- All seven in-memory repository instrumentation fixtures now explicitly use `BundledSQLiteDriver`.
- Added `RoomDriverTestQueries` helpers that execute test SQL through Room `useReaderConnection` and `usePrepared`; no test accesses `database.openHelper` or a `SupportSQLiteDatabase` cursor.
- Converted financial, purchase and payment repository assertions to prepared statements with bound parameters.
- Converted the v1→v7, v2→v7 and v4→v7 migration verification suites to open their legacy fixture databases through Room configured with `BundledSQLiteDriver`. Fixture creation uses Android SQLiteDatabase only before Room opens the file, and closes that handle first.
- Added `BundledDriverLifecycleTest` for fresh database creation, reactive Flow invalidation, close/reopen and persisted workspace data.
- Hardened the CI XML gate to require at least 37 instrumentation tests, the lifecycle test, all three migration cases and zero failures/errors/skips.
- Latest CI runs #48740509798 (Android) and #48740509713 (companion check) are queued; no test pass is claimed yet. Production `MainActivity` remains in Room compatibility mode until driver-backed tests and API 26/API 35 runtime validation pass.

## 2026-12-11 — Verify clean non-snapshot Android baseline

- Android quality Run #48737860725 completed successfully after removal of the rejected snapshot candidate and API 26 snapshot-only job.
- Downloaded and inspected artifact 16498151681: **36 instrumentation tests, 0 failures, 0 errors, 0 skipped**. All eight `BackupArchiveCodecTest` JVM cases passed. APK assembly, instrumentation compilation, emulator readiness, XML report validation and artifact upload all succeeded.
- This validates the compatibility-mode migration path and the 36-test application baseline. It does not yet execute the new `SQLiteConnection` migration callbacks with a configured BundledSQLiteDriver.

## 2026-12-11 — Move repository writes to Room writer connections

- Added a shared `withWriterTransaction` helper using Room 2.8 `useWriterConnection` and `immediateTransaction`.
- Converted all five transactional write paths in `CatalogueRepository` and all three transactional write paths in `OperationRepository` to the driver-backed writer API. This preserves the existing atomic write boundaries while preparing the codebase for a single BundledSQLiteDriver.
- The production Room builder still does not call `setDriver`; repository and instrumentation validation is pending. Current test builders still use Room compatibility mode.
- Next: replace test-only `openHelper` / SupportSQLite access with `useReaderConnection` and `usePrepared`, then run the complete suite using BundledSQLiteDriver before enabling it in production.

## 2026-12-11 — Reject mixed-driver snapshot and prepare Room migration callbacks

- Inspected current-head Android quality Run #48736439535 and downloaded artifact 16496852524. The XML contains 38 instrumentation tests: 37 passed, 1 failed, 0 errors, 0 skipped. The sole failure is the concurrent-writer snapshot test with `SQLiteDiskIOException / SQLITE_IOERR_SHORT_READ`; all 36 non-snapshot Room tests passed. The eight backup archive codec JVM tests also passed. API 26 proof was skipped because the API 35 job failed.
- Removed the rejected `SqliteSnapshotter` implementation and its failing test, and removed the premature API 26 snapshot-only CI job. The CI baseline now requires all 36 non-snapshot Room tests; no failing test was marked ignored or silently skipped.
- Converted all six Room migrations (1→2 through 6→7) to dual Room 2.8 callbacks: legacy `SupportSQLiteDatabase` and new `SQLiteConnection`. Both delegate to the same migration SQL so compatibility mode continues to work while the future driver path is prepared. The production builder still does not call `setDriver`.
- Next: convert repository writes to `useWriterConnection` + `immediateTransaction`, migrate instrumentation test database access, add driver-backed migration/fresh-create tests, and prove API 26/API 35 before enabling BundledSQLiteDriver in production.
- No SAF, snapshot, restore or rollback implementation is accepted yet.

## 2026-12-11 — Add a bundled SQLite snapshot candidate and concurrency proof

- Added AndroidX `androidx.sqlite:sqlite-bundled:2.6.2` without changing Room's existing platform driver.
- Added `SqliteSnapshotter`: uses a dedicated `BundledSQLiteDriver` connection and `VACUUM INTO` to create a standalone snapshot; validates SQLite file header, `PRAGMA integrity_check` and `PRAGMA foreign_key_check`; rejects missing/empty sources, same source/destination, missing staging directory and existing destination; deletes incomplete output on failure. SQL path quoting handles apostrophes.
- Added instrumentation tests for a deliberately open, uncommitted Room write transaction. The expected snapshot contains only the previous committed parent/child pair while Room later commits the second pair; also tests existing-destination preservation. Test destination includes an apostrophe. The test copies the output into a separate app database slot and opens it through the current Room database builder with the full migration chain to verify schema compatibility.
- CI now requires at least 38 Android instrumentation tests on API 35 and adds a separate API 26 emulator job that runs the snapshot tests alone. The proof is not accepted until both reports are downloaded and inspected.
- Initial CI validation Run #48733832682: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48733832682. Follow-up Run #48734045826 includes the additional Room reopen/schema validation: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48734045826. Both were pending/queued at documentation update; no snapshot-test pass is claimed.
- This is a candidate, not yet a production backup workflow. The helper must be called on a dedicated IO thread with an exclusively reserved app-private destination. SAF, Room schema/migration validation of snapshots, restore, rollback and crash recovery remain future work.

## 2026-12-11 — Identify minSdk 26 SQLite snapshot compatibility constraint

- Reviewed official Android SQLite version matrix: API 26 uses SQLite 3.18, API 28 uses 3.22 and API 30 uses 3.28. SQLite introduced VACUUM INTO in 3.27, so the platform engine cannot safely provide this snapshot operation across the app's minSdk 26 support range.
- Evaluated AndroidX SQLite's BundledSQLiteDriver as a candidate isolated snapshot connection, avoiding a global migration of Room's current platform driver. The API provides an independently bundled SQLite engine and explicit connection/statement lifecycle; the driver documents that each connection is not thread-safe, so it must be confined to one IO worker.
- Recorded ADR-021 as proposed only. Before acceptance, implementation must prove concurrent access alongside the existing Room connection, transaction-consistent output, PRAGMA integrity_check, successful Room open/migration and API 26 runtime behavior. No live DB copy or native platform VACUUM INTO has been implemented.
- References: Android SQLite version matrix https://developer.android.com/reference/android/database/sqlite/package-summary ; SQLite 3.27.0 release notes https://www.sqlite.org/releaselog/3_27_0.html ; AndroidX SQLite docs https://developer.android.com/jetpack/androidx/releases/sqlite ; BundledSQLiteDriver API https://developer.android.com/reference/kotlin/androidx/sqlite/driver/bundled/BundledSQLiteDriver ; SQLite VACUUM INTO semantics https://www.sqlite.org/lang_vacuum.html .

## 2026-12-11 — Harden backup archive parsing and make JVM test evidence mandatory

- Reviewed the first backup validation run #48730514682: all workflow jobs/steps passed; the JVM unit-test task, debug APK assembly and instrumentation compilation succeeded; emulator instrumentation completed. Downloaded and inspected artifact 16493584988: **36 tests, 0 failures, 0 errors, 0 skipped** (DashboardRepositoryTest 3/3 and all existing repository/migration suites passed). The original five BackupArchiveCodecTest tests were present during that run and the JVM task passed.
- Hardened the archive manifest parser to require exactly the five known keys and reject unknown/duplicate keys, malformed/blank properties and invalid app-version characters.
- Corrected stream ownership: archive create/restore no longer closes caller-provided streams; export flushes its ZIP output. Added three regression tests for unknown keys, duplicate keys and stream ownership (eight codec tests total).
- Updated Android CI to require all eight BackupArchiveCodecTest cases to appear and pass in JVM XML, fail on any JVM test failure/error/skip, and upload JVM XML/HTML reports with Android instrumentation reports.
- Commits: codec hardening 7788f50282a2e955b52bbb9846a2f4eb593a027e; tests 6ffa32432a1ed7ca8b1712dcf37b6777e739248a; CI report gate 963e2d5b03b9cd859024754db3ccd3230e338731.
- Follow-up CI is pending. The previous run proves the initial codec tests and existing Room suite, not the three new regression tests or the updated report gate. Full backup/restore remains incomplete: no consistent Room snapshot, SAF flow, SQLite integrity/Room migration validation, atomic restore/rollback or interrupted-restore recovery yet.
- Run #48730514682: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48730514682.

## 2026-12-11 — Start backup archive codec foundation

- Added `BackupArchiveCodec` on the feature branch. The versioned ZIP contains `manifest.properties` and `database.sqlite`; manifest records format/schema/app versions, creation timestamp and SHA-256 digest.
- Added strict archive validation: only the two expected unique entries are accepted; rejects missing/empty database, unexpected/duplicate entries, oversized manifest/database, truncated ZIP, unsupported format/schema and digest mismatch. Database bytes are extracted only into a staging directory; codec does not touch the live Room database.
- Added five JVM tests: valid round trip, tamper detection, future schema rejection, truncated archive and unexpected path entry.
- Implementation commit: `38fc0f95b7d1f855089fbfa22ac14d4cba871172`; tests commit: `cd7342f1b03545d357d6341bcf9d2673b4245ec5`.
- Android quality validation is running on Run #48730506751. Do not consider the codec verified until JVM tests pass; the full backup/restore phase remains incomplete pending Room-consistent snapshot, SAF, SQLite integrity checks, atomic restore/rollback and interrupted-swap recovery.

## 2026-12-11 — Verify workspace dashboard and monthly financial analytics

- Android quality Run #48728562395 completed successfully after the emulator runner recovery. Downloaded artifact `16493108350` and inspected `TEST-test(AVD) - 15.xml` directly.
- Instrumentation result: **36 tests, 0 failures, 0 errors, 0 skipped**. `DashboardRepositoryTest` passed 3/3; transaction history 3/3; financial operations 3/3; catalogue 10/10; product codes 8/8; operation/migration/payment tests all passed.
- Unit tests, debug APK assembly, instrumentation compilation, emulator execution, XML threshold validator and artifact upload all succeeded.
- Dashboard validation is now complete; backup/restore/recovery is the next phase. ADR-020 records required archive integrity, staged restore and rollback/recovery safety requirements before implementation.
- Run: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48728562395. Artifact ID: `16493108350`.

## 2026-12-11 — Diagnose dashboard CI emulator boot timeout and harden runner

- Inspected the complete job log for Android quality Run #48635327059. Unit tests, debug APK assembly and instrumentation-test compilation passed. The emulator action then timed out before the custom readiness script or connectedDebugAndroidTest ran; sys.boot_completed remained empty for the 600-second boot window. No instrumentation XML or artifact was produced, so this is an infrastructure startup failure, not evidence of a dashboard test failure.
- The API 35 google_apis image was running without accessible KVM and fell back to software CPU emulation. Updated the workflow to configure /dev/kvm permissions when available, use the lighter API 35 google_atd image, set a 2048 MB AVD RAM size, extend emulator boot timeout to 900 seconds, and remove redundant -wipe-data from a freshly created AVD.
- Kept the strict XML gate: at least 36 tests and zero failures/errors/skips. No test threshold was reduced.
- CI workflow correction commit: 83ce5915b5c4b79b2f952bfcd1f6e9e24ff72ae5. Validation run #48728562395: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48728562395.
- Dashboard remains implemented but not emulator-verified until the new run completes and its XML is inspected. Transaction history remains verified at 33/33 on Run #48629135597.
- PR #1 remains Draft, open and unmerged; main remains untouched.

## 2026-12-10 — Implement workspace dashboard and monthly financial analytics

- Added workspace-scoped Room monthly aggregates for PURCHASE, EXPENSE, INCOME and PAYMENT, grouped by the device-local calendar month. Dashboard defaults to six months and zero-fills months without operations.
- Added a derived outstanding purchase balance using valid same-workspace payment allocations; voided payments and voided purchases do not reduce/inflate the balance.
- Kept transfers out of financial totals and payments separate from purchase value to prevent double-counting.
- Added dashboard metric cards and monthly four-series bar chart, reachable from the active workspace overview.
- Added three Room instrumentation tests for workspace isolation, excluded transfer/voided rows, payment allocation correctness, month boundaries and empty months.
- Updated the mandatory instrumentation XML gate from 33 to 36 tests.
- Implementation commit: 3060a5d85974ea2d9d54eea2e32bcd49673ee059.
- Android quality run #48635327059 is pending; do not mark dashboard verified until its XML artifact is downloaded and inspected.
- Transaction history is verified on Run #48629135597: 33 tests, 0 failures, 0 errors, 0 skipped.
- PR #1 remains Draft, open and unmerged; main remains untouched.

## 2026-12-10 — Harden emulator validation and correct transaction-history test fixture

- Inspected Android quality run #48625426244 and downloaded artifact ID `16447140247`. Unit tests, debug APK assembly and instrumentation compilation passed, but connected tests did not execute: APK installation failed inside the API 35 emulator with a PackageManager/StorageManager internal null dereference. The XML report contained 0 tests; the CI report gate correctly failed. This run is not accepted as history validation.
- Artifact inspection and source review found a duplicated unrelated-workspace expense in `OperationHistoryRepositoryTest`, conflicting with the test's single-row assertion. Removed the duplicate fixture.
- Hardened emulator startup: wipe AVD user data, require five consecutive successful checks of package, activity and storage services before instrumentation, and raise the XML minimum from 30 to 33 tests to require the three new history tests.
- Fix commit: `92d5635dcf0f0dc28ba27e21c36bede37614f788`.
- Android quality run #48629135597 is running on this commit. Its report must be downloaded and manually inspected before the transaction-history phase is marked verified: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48629135597.
- Expense/income/transfer functionality remains separately verified on Run #48617805352 (30 tests, 0 failures/errors/skips).
- PR #1 remains Draft, open and unmerged; `main` remains untouched.

## 2026-12-10 — Verify financial operations and implement transaction history

- Android quality run #48617805352 completed successfully on workflow commit `5c18f52d09e554b5969b59f69fa5dcd87ff47891`: unit tests, debug APK assembly, instrumentation compilation, emulator-backed Room tests, XML validation and artifact upload all passed.
- Downloaded and inspected artifact `android-instrumentation-reports` (artifact ID `16442622335`). XML contains 30 tests, 0 failures, 0 errors and 0 skipped. This is the first accepted full validation of expense/income/transfers and the corrected emulator readiness gate.
- Financial test groups: CatalogueRepositoryTest 10/10; FinancialOperationRepositoryTest 3/3; OperationRepositoryTest 4/4; PaymentAllocationRepositoryTest 2/2; ProductCodeRepositoryTest 8/8; MedCabineMigrationTest 2/2; ProductCodeMigrationTest 1/1.
- Implemented workspace-scoped transaction history with transfer-side metadata, operation-type/search/date filters, deterministic sort modes and bounded LIMIT/OFFSET paging. Added screen entry from the workspace overview.
- Added instrumentation tests for workspace isolation, literal substring search (including percent signs), date/type filtering, paired transfer presentation and amount-sorted page boundaries.
- Feature commits: `c83e2503483d1d6752c0930785f9ca2ced5fa2e8`, UI/test hardening `f4f748fc914e5339a2ecb1ca702fd98a4434dae7`.
- Android validation for transaction history is running: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48625426244. Its XML artifact must be inspected before the phase is marked verified.
- PR #1 remains Draft, open and unmerged; `main` remains untouched.

## 2026-12-10 — Correct v4→v7 migration path in ProductCodeMigrationTest

- Downloaded and inspected the XML artifact from Android PR Run #280 instead of relying on the generic Gradle failure line.
- Confirmed the emulator booted and executed the Room instrumentation suite: 30 tests total, 29 passed, 1 failed, 0 errors, 0 skipped.
- All three `FinancialOperationRepositoryTest` cases passed, including expense/income separation and paired transfer persistence.
- The sole failure was `ProductCodeMigrationTest.version4To5PreservesExistingCodesAndEnforcesCompositeWorkspaceForeignKey`: the test builder registered migrations 4→5 and 5→6 but the Room database is now schema v7, so the required 6→7 migration was missing from the test builder. Production `MainActivity` already registers 6→7; no production migration logic was changed.
- Updated the fixture builder to register 4→5, 5→6 and 6→7, and renamed the test to reflect its complete v4→v7 path.
- Test fix commit: `f3e5f4fb35625c65b8a72569b86784343dc3c4f5`.
- Evidence: PR Run #280 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48598418029; artifact `android-instrumentation-reports`, XML report.
- PR #1 remains Draft, open and unmerged. Current-head validation is pending; do not mark the operations phase verified until all CI steps and the new XML report pass.

## 2026-12-10 — Diagnose intermittent Kotlin Compose plugin resolution in CI retry

- PR Run #281 attempt 2 stopped before Gradle project configuration because Gradle could not resolve the existing plugin marker `org.jetbrains.kotlin.plugin.compose:2.4.10`.
- This is separate from the actual instrumentation failure found in Run #280 and did not execute unit or instrumentation tests.
- No Kotlin/Compose version was changed: the same version had already passed earlier build steps, so changing versions without evidence would add compatibility risk.
- A retry was queued; the migration-test fix is separately committed and must be validated on the latest branch head.

## 2026-12-10 — Correct operations-phase test-double contract and retry CI
- Android PR Run #277 compiled application sources successfully but failed at `compileDebugUnitTestKotlin`: the new `WorkspaceDao.getById` method was missing from the test-only `FakeWorkspaceDao` implementation.
- Added the fake lookup implementation without changing production behavior. Fix commit: `fd7a7c170f124cd265c2301aeea59dccf9607c85`.
- Push Run #279 subsequently failed before project configuration because Gradle could not resolve the Kotlin Compose plugin marker `2.4.10`; this is a dependency repository resolution failure, not a Kotlin source or test assertion failure.
- Current PR validation Run #280 is running on the fixed head: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48598418029. Full validation and emulator XML evidence remain pending.

## 2026-12-10 — Add expense, income and atomic workspace transfers
- Added a unified Compose entry screen for EXPENSE, INCOME and TRANSFER operations, with exact amount parsing, date and optional note.
- Added Room schema v7 and migration 6→7 for workspace_transfers and its indexes/foreign keys.
- Added atomic transfer persistence: one outgoing TRANSFER operation, one incoming TRANSFER operation and one relation row, all in a single Room transaction.
- Enforced different active workspaces and identical currency codes; transfers remain separate from expenses and income.
- Added Android instrumentation tests for financial-operation semantics, paired transfer records, invalid amounts and currency/workspace guards; extended migration coverage through v7.
- Commit: `f4a133abf7a4a64e0b81f916c053a6baab2e88ce`.
- Android PR Run #277 and Push #276 are in progress; final emulator XML evidence is pending.

## 2026-12-10 — Verify purchase entry and payment allocation
- Android PR Run #275 passed unit tests, debug APK assembly, instrumentation compilation and emulator-backed Room tests on head `08298d75ae0e53a8b0afaa1a7639352fd980c8b7`.
- Downloaded and inspected `android-instrumentation-reports`: 27 tests, 0 failures, 0 errors, 0 skipped. Includes multi-line purchase, migration v1→v6, product-code repository, partial/final payment, overpayment rejection and workspace isolation.
- Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48590136751.
- Purchase and payment-allocation phases are verified; PR #1 remains Draft/open/unmerged.

## 2026-12-10 — Implement purchase versements and live outstanding balances
- Added a workspace-scoped Room query and projection for purchases with an unpaid balance.
- Added PaymentViewModel and a Versements screen with partial/full payment entry, total/paid/outstanding amounts and note.
- Wired the screen into the active workspace overview.
- Hardened repository payment validation and kept PAYMENT + PaymentAllocation persistence atomic. A payment remains distinct from purchase and expense totals.
- Added Room instrumentation tests for partial and final settlement, balance updates, separate operation totals, overpayment rejection and cross-workspace protection.
- Implementation commit: `1c7caa7049027ea0e2cc11fe797d275f1d0d6931`; test commit: `cfcc7d6a0a2746a9090dd3a31281aa90b72ecc57`.
- Current-head CI: PR Run #271 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48589421174 and Push Run #270 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48589400569. Validation pending; do not mark verified until emulator instrumentation and XML report pass.

# Changelog

## 2026-12-10 — Implement multi-line purchase entry and supplier migration (CI pending)
- Added a purchase screen from the active workspace with bounded workspace-scoped product search, Barcode/QR scan lookup, multi-line editing, quantity/unit price entry, editable latest-price suggestions, purchase date, supplier and note.
- Added QuantityAmount for exact thousandth-unit parsing/formatting; unit tests cover decimals, comma decimal separator, invalid precision and zero/negative quantities.
- Wired PurchaseViewModel and OperationRepository into app navigation. Purchase totals are computed with exact arithmetic and overflow checks.
- Extended OperationEntity with nullable supplierName and Room schema v6; migration 5→6 adds the field without rewriting old rows. Registered the migration in the production database builder and migration tests.
- Added four Room instrumentation tests for atomic multi-line purchase persistence, per-product price history/latest-price updates, workspace and archive guards, duplicate rejection, overflow rollback and workspace-scoped totals.
- Purchase repository now persists supplier separately from note. Operation + purchase lines + immutable price history remain a single transaction.
- Implementation commits include f7958fe97ce67d551933e5d481313ee1b61366fa, 4065c3ee76846889c85ab42bfaaf216700ccee6f, 072ba6bb4643c3a4f5ae1c4f9c55c37f8c9b3353, 909b4008ec9ee89a4d5780e9fd377babef02a441, 05eae61c4bd10dfaaeebfbd16aa4c934157dabe9, c1ed2e189f8424ac336c20135fe228428d0836b5, fa57f92447c7d738f69e9d507395468be64e1c76, 42e10fd8d7dafd10abd847b5b13a526079445754, e253745734f50bfb1d4fcbb653b71af9d8bef133, 792101c2d1bc05c243ac343692a98b91d3feb15c, and follow-up test/UX commits.
- Added an explicit guard so scanning a code linked to an archived product is rejected with a restore instruction instead of adding it to a draft purchase.
- Follow-up fix commit: f32970570985f6aa16170ea100a0e4899bf7d05d.
- Android PR Run #259 failed before Gradle project configuration because the runner could not resolve the Kotlin Compose 2.4.10 plugin marker. The official Gradle Plugin Portal lists version 2.4.10, so this single resolution failure is treated as repository/network resolution until retry evidence says otherwise; no dependency version was changed.
- Retries are in progress: Push #260 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48552551760, PR #261 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48552566995, latest PR #262 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48552636049. After the final formatter call-site hardening, current PR validation #266 is queued on the updated branch head: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48553007027. No success is claimed until a current-head run completes all Android steps and the instrumentation XML is inspected.

## 2026-12-10 — Verify product details and multi-identifier management
- Android PR Run #235 completed successfully: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48544375305.
- Downloaded and inspected android-instrumentation-reports XML: 21 tests, 0 failures, 0 errors, 0 skipped. CatalogueRepositoryTest 10/10, ProductCodeRepositoryTest 8/8, MedCabineMigrationTest 2/2, ProductCodeMigrationTest 1/1.
- Unit tests, debug APK assembly, instrumentation compilation, emulator-backed Room tests and artifact upload all passed.
- The preceding Run #229 failure was a compile-time DAO/repository signature mismatch; it was fixed with workspace-scoped transactional identifier deletion and then verified in Run #235.
- PR #1 remains Draft, open and unmerged.

## 2026-12-10 — Fix workspace-scoped identifier removal and record CI diagnosis
- Inspected Android PR Run #229 job logs. The failure was a Kotlin compile error in `ProductCodeRepository.removeCode`: it called `ProductCodeDao.delete(workspaceId, codeId)` after the DAO had been changed to require `workspaceId, productId, codeId`.
- This was an API synchronization defect, not a failing test assertion or Room migration problem. Unit tests stopped at compilation; APK assembly, instrumentation compilation and emulator tests were skipped, and no instrumentation report was generated.
- Added a workspace-scoped lookup by `(workspaceId, codeId)` and a DAO `@Transaction` delete that resolves the product ID and then deletes with the full workspace/product/code predicate. Kept the repository's established two-argument method for existing callers and tests.
- Fix commits: DAO `f030f2c5e585ca73608134d352382ec0e4cd9889`; repository `c54845d6603ddd9fb245e305d0e7c11bc213e0a2`.
- PR Run #229 failed: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48543033721. The fix requires a fresh CI run; do not mark the phase verified until unit tests, APK build, instrumentation compilation, emulator tests and XML report are checked.
- PR #1 remains Draft, open and unmerged.

## 2026-12-10 — Product detail and identifier management implementation
- Added product detail screen with latest purchase price/date and bounded historical price presentation.
- Added manual and camera-scanned multi-identifier management, including confirmed per-code removal.
- Added workspace-scoped repository operations and instrumentation tests for multi-code, archive, duplicate, and price-history behavior.
- Validation pending on the updated PR head; do not treat the phase as verified until Android CI and its XML report are inspected.

## 2026-12-10 — Catalogue search, product editing and reversible archive
- Added a bounded reactive catalogue query, default maximum 200 rows, searching product name, internal code and assigned Barcode/QR values using literal substring matching.
- Added transactional product name/unit editing. The update deliberately leaves latest purchase price/time, identifiers and historical price/operation records untouched.
- Added reversible archive/restore. Archived products are hidden by default but can be revealed; archive retains product rows, identifiers and history rather than deleting data.
- Added UI search, archived-item visibility, edit dialog, archive confirmation and restore action.
- Added three Room instrumentation tests: workspace-scoped name/code search, edit preserving latest purchase price, and archive/restore preserving product/barcode.
- Implementation commits: `4ed9758f27b3377712a2fa999155b07dbcd2d8cb`, `a0af90325ce1f4dca98ee8a860d3458bcb2b909b`, `f6522ce77c8af1a26604a9d669a14b2a32c1e1ca`, `3a76a5929d262412c45e3a0436df686f771b7129`, `0219e4bab4742bdb266786f2c98db354f73682b3`.
- Android CI is pending: Push #213 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48534895165 and PR #214 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48534907006. Inspect full emulator report before marking this phase verified.
- Initial Catalogue baseline on commit `84e440fc45b02563fbf3d91950778fe6989286cb` is verified: PR Run #204 completed and its XML report showed 15 tests, 0 failures/errors/skips.
- PR #1 remains Draft, open and unmerged.

## 2026-12-10 — Integrate Barcode/QR scanning with the active Catalogue workspace
- Added a workspace-scoped `CatalogueRepository` for product listing, offline code lookup and product creation.
- Added `ProductCodeInput` in the data layer so persistence code does not depend on UI scanner classes.
- Product creation plus optional scanned/manual code assignment now executes in one Room transaction. Duplicate/invalid code assignment rolls back the new product, avoiding orphan catalogue rows.
- Added `CatalogueViewModel` and a Catalogue screen reachable from the active workspace. It lists products, supports manual product creation, opens the offline scanner, supports manual code input, resolves known codes within the active workspace and offers creation for unknown codes.
- Added instrumentation tests covering transactional product+code creation, duplicate-code rollback, workspace isolation and invalid-name rejection.
- Commits: `dbcd78f3aa795ade5a396e3671ec2e0594551340`, `0ff079543577278fe10083bc9ee274e09e400295`, `e5a69b949d17ecd20a07f170894f0d80b6360b69`, `567c103322f9f0f3cefab206cdd55099c30e127e`, `4a8cfd03045025c0dfa9def5adf221f0b2d7f523`, `4f49fe4e2e5d7cfbde5be111bfb10e1306a62712`, `83167c81164a8574c6003d4735f88228eb4b3f61`, `922a451c6f869c0ff46eebc389f77789bf90cee8`, `ba36a0f84acabb86be24fbc75fdcfbf65c477007`, `476b7d4b118e90dacd65650627da11895db84bfa`.
- Current-HEAD Android validation is pending: Push #48522863367 and PR #48522869409. No success is claimed until APK build and instrumentation reports complete.
- Scanner-only CI had previously passed on commit `f69669c0655caad3bb3b2a6d6187d41c25f8fad1`, Run #48515746245.
- PR #1 remains Draft, open and unmerged.

## 2026-12-10 — Implement initial offline Barcode/QR scanner component
- Added CameraX 1.6.2 (core, camera2, lifecycle, view) and bundled ML Kit Barcode Scanning 17.3.0 to the version catalog and app dependencies.
- Added optional camera hardware feature declaration and CAMERA permission in the manifest. Runtime permission is requested only when the scanner composable is opened.
- Added reusable Compose `OfflineBarcodeScanner` with lifecycle-bound Preview + ImageAnalysis, KEEP_ONLY_LATEST backpressure, one-shot scan delivery, supported-format mapping, manual-entry fallback and no direct database writes.
- Added `BarcodeFormatMapper` for EAN-8/13, UPC-A/E, Code 128/39, ITF, Codabar, QR, Data Matrix, PDF417 and Aztec; unsupported formats map to UNKNOWN.
- Added JVM tests for all persisted format mappings, unknown formats and leading-zero preservation.
- Hardened analyzer cleanup so ImageProxy closes when media image is missing, ML Kit task completes or synchronous analysis throws.
- Commits: `631021049138e30bf95b18efbc3f043cd23ff04f`, `58994c8c4fef874858857d4c5d69c1aaa9173102`, `e7793526b415fe0774402618e6c8ff55a29a8679`, `9011f5d5dde61aefbf92c154b406f53e18683354`.
- Added a one-shot analyzer guard and a single-in-flight ML Kit processing gate to avoid continuing frame work after detection or accumulating concurrent ML Kit tasks.
- Latest CI runs #48515490752 (push) and #48515500794 (PR) are pending; no final scanner CI success is claimed yet. An earlier run (#48514877769) passed unit tests, APK assembly and instrumentation compilation, and entered emulator instrumentation; the final current-HEAD runs must still complete. Real-device camera validation and Catalogue/Purchase integration are still required.
- PR #1 remains open, Draft and unmerged.

## 2026-12-10 — Select offline-first barcode scanner architecture
- Reviewed the current app dependency catalog, manifest, workspace UI, and ProductCodeRepository API after the database instrumentation suite turned green.
- Selected CameraX 1.6.2 stable (avoid the 1.7 RC line) plus bundled ML Kit Barcode Scanning 17.3.0. Bundled model chosen to avoid first-use network/model-download dependency and to support immediate offline scanning after installation.
- Scanner will request CAMERA permission only when explicitly opened, bind to the visible lifecycle, throttle duplicate frame results, always close ImageProxy, and return a scan result without writing to the database. Workspace-scoped ProductCodeRepository will resolve known codes; unknown codes will lead to an explicit add-to-catalogue path; manual entry remains available.
- Decision recorded in `docs/DECISIONS.md`. This is an architecture decision only; scanner dependencies and runtime implementation have not yet been committed.
- Official references: https://developers.google.com/ml-kit/vision/barcode-scanning/android and https://developer.android.com/jetpack/androidx/releases/camera.
- PR #1 remains open and unmerged.

## 2026-12-10 — All Android instrumentation tests green; migration fixture correction verified
- Verified both Android CI runs #170 (push) and #171 (PR) completed successfully, including unit tests, debug APK assembly, instrumentation compilation, emulator boot, `:app:connectedDebugAndroidTest` and report upload.
- Downloaded and inspected Run #170's XML and HTML reports: 11 tests, 0 failures, 0 errors, 0 skipped; ProductCodeRepositoryTest 8/8, MedCabineMigrationTest 2/2, ProductCodeMigrationTest 1/1. HTML report shows 100% success.
- This confirms the earlier migration-test failure was caused by an incomplete hand-built v4 fixture, not a demonstrated production MIGRATION_4_5 defect. The corrected fixture includes the complete v4 tables/indexes and verifies preservation of an existing price-history row.
- Corrected test commit: `11b53f2e03529c6d6631c27d8dc22527e67ff792`.
- Run #170: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48488771486; Run #171: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48488776972.
- Next: inspect CameraX/ML Kit dependency compatibility and current app navigation/repository APIs, then implement camera scanning, offline lookup and manual fallback as a separate tested stage. No scanner feature is claimed complete yet.
- PR #1 remains open and unmerged.

## 2026-12-10 — Correct incomplete schema-v4 migration fixture
- Downloaded and inspected the HTML/XML artifacts from Android Runs #166 and #167 rather than relying on the generic Gradle failure line.
- Confirmed 10/11 instrumentation tests passed: ProductCodeRepositoryTest 8/8 and MedCabineMigrationTest 2/2. The only failure was ProductCodeMigrationTest.version4To5PreservesExistingCodesAndEnforcesCompositeWorkspaceForeignKey.
- Exact Room error: migration validation expected the existing v4 `price_history` table (including columns, foreign keys and indexes), but the hand-built fixture had no such table. The fixture also omitted the other v4 tables created by MIGRATION_2_3, so it was not a faithful schema-v4 database.
- Corrected the fixture to include the complete v4 operations, payment_allocations, purchase_lines and price_history schema and indexes; seeded a purchase plus price-history row; added a post-migration assertion that the history row remains intact. The production MIGRATION_4_5 was not changed because the evidence isolated the defect to the test fixture.
- Code/test commit: `11b53f2e03529c6d6631c27d8dc22527e67ff792`.
- The corrected fixture is awaiting a fresh CI run. Do not call migration instrumentation green until the new run completes and its reports are inspected.
- Run #166: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48479202154; Run #167: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48479206880.
- PR #1 remains open and unmerged.

## 2026-12-10 — Capture Room instrumentation failure diagnostics
- Rechecked Android Run #163 after the TCG change. Unit tests, debug APK assembly, and instrumentation Kotlin compilation passed; the emulator booted successfully and Gradle executed `:app:connectedDebugAndroidTest`.
- The instrumentation task failed after running on the emulator. The job log only reported that there were failing tests and pointed to the HTML report path; the run had no uploaded artifacts, so individual failing test names/assertions were not recoverable from the available evidence.
- Added an `if: always()` GitHub Actions artifact upload for connected Android instrumentation HTML/XML reports (14-day retention), so future failures provide actionable test-level evidence.
- Workflow change commit: `aa854015d3cd64ed7f82c51a02d5d07422ee158d`.
- Validation runs #166 (push) and #167 (PR) are in progress. Do not classify Room migration or ProductCodeRepository instrumentation as passing until reports are inspected and all tests pass.
- PR #1 remains open and unmerged.

## 2026-12-10 — Diagnose and correct emulator software-acceleration startup
- Inspected Android Run #151 job logs rather than treating the failure as a database-test failure.
- Confirmed unit tests, debug APK assembly and `compileDebugAndroidTestKotlin` all passed. `connectedDebugAndroidTest` never began.
- Root cause: the emulator runner detected no hardware acceleration and launched with `-accel off`; Android Emulator exited with: `Software CPU emulation (-accel off) is not supported` and explicitly required `ANDROID_I_WANT_MY_TCG=yes` to force TCG.
- Updated `.github/workflows/android.yml` to pin the hosted runner to `ubuntu-24.04`, set `ANDROID_I_WANT_MY_TCG=yes` for the emulator action, and disable snapshots/metrics while retaining SwiftShader.
- Workflow fix commit: `30bd1957a246b8f5d233701eee76001554c5209b`.
- Failed run evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48440454639. The failure was emulator startup, not an instrumentation assertion.
- New CI validation is pending. Migration and ProductCodeRepository instrumentation must remain marked unverified until a full emulator-backed run passes.
- PR #1 remains open and unmerged: https://github.com/docvet24781-vetocoder/Med-Cabine/pull/1.

# Med-Cabine — Development Changelog

## 2026-12-10 — Correct emulator readiness probe shell execution

- PR Run #48613197603: unit tests, debug APK assembly and instrumentation compilation passed; the emulator booted, but the readiness loop failed because the emulator runner executes each script line separately with `sh -c`, splitting a multiline `for` loop before its `done`. No Room tests ran and no XML report was produced; the mandatory report guard correctly failed.
- Replaced the multiline shell loop with a single-command Python readiness probe that polls boot completion and Android package/activity services before invoking Gradle.
- Workflow correction: `5c18f52d09e554b5969b59f69fa5dcd87ff47891`; project-state documentation: `99c9ef7f3e6892ddd443d212e6b1fe029e30aa93`.
- Fresh PR CI and downloaded XML report inspection are required before accepting the financial operations phase.
- Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48613197603.


## 2026-12-10 — Harden Android instrumentation CI against emulator false-green
- Follow-up workflow commit `0c6fd7e766c6f5d6c905c26f928c70b3ff7beaf1` normalizes the emulator boot-property output before readiness evaluation. The CI runs initiated by the first workflow hardening commit are not accepted as final validation for this follow-up; a run on the latest workflow head is still required.

- Downloaded and inspected PR Run #283 artifact `android-instrumentation-reports`: XML and HTML both reported **0 tests**. The job log shows AndroidTestRunner failed to install the app because the emulator's `activity` and `package` services were unavailable; Gradle nevertheless exited with `BUILD SUCCESSFUL`. This is not a test pass.
- Inspected Push Run #282 logs: emulator startup timed out. Unit tests, APK assembly and instrumentation compilation passed, but emulator-backed tests did not run.
- Updated `.github/workflows/android.yml` with an explicit emulator framework readiness check before Gradle connected tests and a mandatory report validator. CI now fails if no XML report exists, fewer than 30 tests are reported, or any failures/errors/skips are present.
- Workflow hardening commit: `f6a75657d7b82a6c608a0698c6649780ec1e96fd`. Project-state update: `01d3c38ba929cfb3c33e1dc466ea2bc452388d48`.
- New CI runs must validate this guard. The expense/income/transfer phase remains implemented but unverified until a non-empty complete XML report is downloaded and inspected.
- Evidence: PR Run #283 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48604680397; Push Run #282 https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48604661173.
- PR #1 remains Draft, open and unmerged; `main` remains untouched.


## 2026-12-10 — Fix migration test coroutine compilation failure
- Inspected Android Run #149 logs. Unit tests and debug APK assembly passed; instrumentation-test compilation failed because the new v4→v5 migration test called suspend DAO methods from a non-coroutine JUnit test.
- Confirmed this was a test-source compilation issue, not a Room migration/runtime failure. The emulator test step was correctly skipped.
- Wrapped the three suspend DAO calls in `runBlocking` in `ProductCodeMigrationTest`.
- Fix commit: `a2e03635bfeeea4c84cae802b737a862133c203d`.
- Validation is pending for the fix commit; do not report migration instrumentation as passed.
- Failed run evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48438212440
- PR #1 remains open and unmerged: https://github.com/docvet24781-vetocoder/Med-Cabine/pull/1.


## 2026-12-10 — Direct v4→v5 product-code migration regression test
- Added a dedicated Room instrumentation fixture starting from a real schema-v4 layout with an existing workspace, product and EAN-13 product code.
- The test opens the database with only MIGRATION_4_5, verifies the existing code's identifier/value/format/timestamp are preserved, checks foreign-key integrity, then verifies SQLite rejects a cross-workspace product-code association.
- Commit: `ac8f70e98def5e43146a0f313cd380b52bdf93bd`.
- CI: Android Run #143 is in progress: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48437947861. Instrumentation result is pending; do not report this test as passed yet.
- PR: https://github.com/docvet24781-vetocoder/Med-Cabine/pull/1.


## 2026-12-10 — Register schema v5 migration in production app
- Found during code review that the production `MainActivity` database builder still registered migrations only through v4. Without correction, existing v4 installations would fail when opening the new v5 database.
- Registered `MIGRATION_4_5` in the production Room builder.
- Commit: `e0b33312eb5a76e6de385512f2c772fbdc6562cf`.
- Android CI queued: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48435308246.


## 2026-12-10 — Product-code isolation hardening and instrumentation coverage
- Upgraded Room schema v4→v5 with a unique parent key on `(workspaceId, id)` and a composite foreign key from `product_codes(workspaceId, productId)` to `products(workspaceId, id)`. Cross-workspace links are now rejected by SQLite even if a caller bypasses repository/DAO validation.
- Added ProductCodeRepository Android instrumentation tests for multiple codes per product, duplicate code rejection in a workspace, reuse of a code in a different workspace, wrong-workspace rejection, workspace-scoped lookup/removal, normalization, and direct database FK enforcement.
- Updated migration instrumentation registration and assertions through schema v5.
- Investigated Run #113: failure occurred before tests because the hosted emulator did not boot (`emulator-5554 not found` / timeout); it was not a migration assertion failure.
- Changed emulator CI to API 35 + SwiftShader/no-window and added `compileDebugAndroidTestKotlin` before emulator startup.
- Latest implementation/CI commit: `bf8a72390ac29f30c25ab861fbdcab1763f41775`.
- Validation pending: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48435088706. Do not report instrumentation tests as passed until this run completes.


## 2026-12-10 — Room migration instrumentation coverage
- Added Android instrumentation tests that upgrade a version-1 database through v5 and verify workspace preservation, schema creation, indexes and foreign-key integrity.
- Added a version-2 fixture with existing product and price-history records; verifies the price-history data survives v2→v3→v4→v5 and that migration creates an explicit legacy PURCHASE operation with amount zero because the original purchase total cannot be reconstructed.
- Added emulator-backed `connectedDebugAndroidTest` to `.github/workflows/android.yml` using Android API 36 initially; later changed to API 35 + SwiftShader after hosted emulator boot failure.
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


## 2026-12-11 — Reject first mixed-driver SQLite snapshot candidate after artifact inspection

- Inspected Android quality Run #48734045826 job logs and downloaded artifact 16496244471. The XML report confirms 38 tests, 1 failure, 0 errors, 0 skipped; all 36 pre-existing Room tests and the snapshot overwrite-protection test passed.
- The concurrent-writer snapshot test failed with SQLiteDiskIOException: disk I/O error (code 522 SQLITE_IOERR_SHORT_READ) when it queried the still-open Room database after the bundled-driver VACUUM INTO snapshot. The snapshot path and archive codec JVM tests were not enough to establish safe operation; API 26 job did not start because the API 35 job failed.
- Recorded the observed failure and rejected the current mixed-driver concurrent snapshot candidate in ADR-021. The next design must coordinate Room quiescence/maintenance, WAL checkpoint, closure of all Room handles, staged snapshot validation and Room reopen. No SAF integration or production use until API 26/API 35 proof is green.
- Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48734045826 (artifact 16496244471).


## 2026-12-11 — Refined snapshot architecture after API compatibility review

- Investigated the proposed maintenance-gate approach against the actual minSdk and SQLite engine requirements. A direct VACUUM INTO call on Android's platform SupportSQLiteDatabase cannot satisfy minSdk 26 because VACUUM INTO requires SQLite 3.27+, which API 26 platform SQLite does not provide.
- Verified the supported Room 2.8.5 path in official Android documentation: configure Room with BundledSQLiteDriver, migrate SupportSQLiteDatabase callbacks to SQLiteConnection, and use Room's writer-connection APIs. setDriver disables legacy SupportSQLite access, so this must be a planned database-layer migration rather than a one-line builder change.
- Updated ADR-021 and PROJECT_STATE to make the single-driver Room migration the prerequisite. The previous mixed-driver candidate remains rejected; no SAF/restore integration is started.
- References: https://developer.android.com/training/data-storage/room/migration-2-to-3 ; https://developer.android.com/jetpack/androidx/releases/room.

## 2026-12-11 — Correct bundled-driver foreign-key assertion

- Inspected Android quality run #48740686783 and downloaded artifact `16498658109`. Instrumentation XML contained 37 tests: 36 passed, 1 failed, 0 errors, 0 skipped. All unit tests, archive-codec tests, APK assembly and instrumentation compilation passed.
- Diagnosed the only failure in `ProductCodeRepositoryTest.databaseRejectsCrossWorkspaceProductCodeEvenWhenDaoGuardIsBypassed`: the composite FK rejected the invalid cross-workspace row with SQLite result code 787, but the bundled driver surfaced `android.database.SQLException` instead of the platform-specific `SQLiteConstraintException` expected by the test. The database integrity guard was active; the assertion was too implementation-specific.
- Updated the assertion to accept the platform exception or the bundled-driver wrapper only when both result code 787 and `FOREIGN KEY constraint failed` are present. The test still checks that the invalid row was not persisted.
- Fix commit: `5905a9783c3a8fd2762114702c1ed000c08be91e`.
- Fresh validation is running on Android quality Run #48742448347; companion workflow #48742448326. No pass is claimed until XML is inspected.
- Production Room remains in compatibility mode. API 26/API 35 runtime proof and subsequent production-driver validation remain mandatory; backup snapshot/SAF/restore stay blocked.

## 2026-12-11 — API 26/35 driver-backed validation matrix

- Manually inspected Android run #48742539823 artifact `16500166326`: API 35 emulator instrumentation 37/37 passed (0 failures/errors/skips), including bundled-driver lifecycle and all 3 migration tests. JVM tests 33/33 passed; BackupArchiveCodec 8/8.
- Added API matrix to `.github/workflows/android.yml`: API 26 Google APIs x86 and API 35 Google ATD x86_64. Both execute the same complete Android test suite and strict report gate; uploaded artifacts are named per API level.
- Commit: `ac224be4bbdc5521721f052925500020643b470d`.
- Pending: API 26 and API 35 jobs on the new matrix revision, followed by manual inspection of each XML artifact. Production Room remains in compatibility mode; snapshot/SAF/restore remain blocked.


## 2026-12-11 — Diagnose API 26 emulator readiness gate

- Inspected matrix Run #48744241697 and both artifacts. API 35 passed 37/37 instrumentation tests and 33/33 JVM tests. API 26 produced no instrumentation XML: the emulator reached `sys.boot_completed=1` but the framework readiness probe failed before Gradle instrumentation began. Its 33 JVM tests, including all 8 backup archive codec cases, passed.
- This is classified as an emulator/framework readiness failure, not a Room test assertion failure. The API 26 job is not accepted as passed and the driver compatibility gate remains open.
- Replaced the opaque readiness one-liner with individually named, captured diagnostics for package manager, activity manager, storage manager and framework package path; changed the package-path probe to `pm path android`, added a 240-second deadline and retained five consecutive successful probes as the readiness condition.
- CI diagnostic commit: `6fc6bcdd4dd826d6c4e20582ca46dd0897770cb5`. Fresh matrix validation is required before further production database-driver changes.

## 2026-12-11 — Fix emulator-runner script execution semantics

- Run #48746046917 failed on both API 26 and API 35 before instrumentation. Logs show `android-emulator-runner` invoked each configured script line separately with `sh -c`; the multi-line Python heredoc was split and the shell returned `import: not found` (exit 127). No Android tests executed; this is a workflow scripting defect, not an app test failure.
- Replaced the heredoc with a single `python3 -c 'exec(...)'` shell command. It keeps the named service checks and detailed diagnostics without relying on multi-line script support. Commit: `89f10631edfb316c8a6c00af79e13cea6a8723d0`.
- Fresh matrix run is pending. API 26/35 driver compatibility remains unproven; production driver enablement and snapshot/SAF/restore remain blocked.

## 2026-12-11 — Correct Python exec quoting in Android readiness command

- Run #48746817006 failed before instrumentation on both API 26 and API 35. The one-line `python3 -c 'exec(...)'` command still contained double-escaped newline sequences; Python raised `SyntaxError: unexpected character after line continuation character`. No Android tests executed.
- Corrected the command to pass one level of newline escaping into Python while preserving a single shell command, since the emulator runner splits multiline scripts. Commit: `44b9695313e6fb49bbd3a503a99f139a5d5e5d41`.
- Fresh matrix validation remains mandatory. Production Room stays in compatibility mode; snapshot/SAF/restore remain blocked.

## 2026-12-11 — Complete BundledSQLiteDriver API 26/35 matrix

- Android quality Run #48747668928 passed both matrix jobs. Manually downloaded and parsed both artifacts:
  - API 26 artifact `16501442719`: 37/37 instrumentation and 33/33 JVM tests passed, zero failures/errors/skips.
  - API 35 artifact `16502147339`: 37/37 instrumentation and 33/33 JVM tests passed, zero failures/errors/skips.
- Each Android report contains the bundled-driver lifecycle case and all 3 migration cases; each JVM report confirms BackupArchiveCodec 8/8.
- The first diagnostic attempt failed because android-emulator-runner splits multiline scripts into separate shell commands; the subsequent single-command attempt had over-escaped newlines. Both were corrected in workflow commit `44b9695313e6fb49bbd3a503a99f139a5d5e5d41`. The successful run proves the corrected readiness gate works on API 26 and 35.
- Test-only API matrix gate is now closed. Production Room still uses compatibility mode; before changing MainActivity, audit all production migrations, callbacks, raw queries and write transactions. Then switch the production builder and rerun full API 26/35 regression. Snapshot/SAF/restore remain blocked.

## 2026-12-11 — Activate production BundledSQLiteDriver through shared factory

- Audited the production Room path: all six migrations expose equivalent SQLiteConnection and SupportSQLiteDatabase callbacks; no production openHelper/raw SupportSQLite access remains outside the compatibility migration overloads. Multi-write repository operations use the shared writer-connection immediate transaction helper.
- Added `MedCabineDatabaseFactory` as the single source of Room configuration, selecting `BundledSQLiteDriver` and registering the complete v1→v7 migration chain. `MainActivity` now opens its database through this factory.
- Updated lifecycle and all three migration instrumentation cases to use the same factory, so CI validates the production configuration rather than a duplicated test builder.
- Android quality Run #48749071609 passed API 26 and API 35. Downloaded and inspected artifacts `16502992530` and `16503007202`: each has 37/37 instrumentation tests and 33/33 JVM tests, zero failures/errors/skips. Lifecycle test and all three migration cases passed on both APIs; BackupArchiveCodec passed 8/8.
- Production single-driver activation is verified. This does not revive or validate the rejected snapshot candidate. Snapshot/SAF/restore remain blocked pending a new Room-owned consistent-snapshot design and API 26/35 concurrent-writer proof.


### Restore journal store CI gate correction — 2026-12-11

- Investigated Run #48836261850: API 35 JVM tests were 45/45 green, but the CI gate searched for Android instrumentation tests in the JVM report. API 26 also encountered a Kotlin Compose plugin marker resolution failure before tests; this was not proven to be a code incompatibility.
- Fixed the workflow scope: five store tests are checked only in Android instrumentation XML, with a strict total minimum of 46 and explicit no-failure/no-error/no-skip checks. JVM report validation no longer references Android instrumentation tests.
- Commit: cf6ef7c57c40a2be5b828353874e38457a58f4bc.
- Fresh API 26/API 35 validation: [Run #48837127504](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48837127504), pending at documentation update time. Store persistence remains unverified until reports are inspected.


## 2026-12-11 — Gate CatalogueRepository Room access (verified)

- Integrated the application session's shared `DatabaseOperationGate` into `CatalogueRepository`.
- Wrapped catalogue and product-code Flow collection with observation leases; wrapped code lookup, price-history reads, and all product/barcode writes with finite-operation leases spanning their Room transactions.
- Added real Room instrumentation for Flow cancellation/drain and rejection of writes after quiescence.
- Verified push run [#48867374463](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48867374463) and PR run [#48867386954](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48867386954). Every API 26/API 35 leg passed 49 instrumentation and 72 JVM tests, zero failures/errors/skips; CatalogueRepositoryGateTest passed 2/2.

## 2026-12-11 — Gate operation and dashboard repository access (validation pending)

- Injected the shared session gate into OperationRepository and DashboardRepository through DatabaseSessionController.
- Added observation leases to operation page/history/total/open-balance Flows and one lease around the combined dashboard Flow.
- Added operation leases spanning purchase, payment, transfer, expense and income database operations; no nested leases are introduced for expense/income.
- Added three real Room instrumentation tests covering four operation Flows, dashboard Flow collection, and rejection of all five write categories after quiescence without partial writes.
- ADR-029 records the decision. Awaiting complete API 26/API 35 CI and XML inspection; no claim of success until verified.
