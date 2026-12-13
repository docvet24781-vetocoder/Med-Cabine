## Durable per-member move ledger and executor — implementation started (2026-12-12)

- Added strict versioned `DatabaseFileMoveLedgerCodec`: exact keys, ordered five-member list, known states, strict UTF-8, checksum, and 8 KiB bound.
- Added `DatabaseFileMoveLedgerStore`: operation-UUID-bound file name, same-directory temp write, file fsync, atomic rename, directory fsync, checksum validation, symlink/path checks, no automatic deletion. Failed writes require reread.
- Added `DatabaseFileMoveExecutor`: durable intent before each member move; rechecks inventory; performs atomic move; fsyncs directory; verifies source absent/destination present; persists MOVED. On exceptions it inspects actual inventory and reconciles without guessing. It never deletes a file.
- Added 10 JVM executor tests (including concurrent executor serialization), 4 JVM codec tests, and 7 Android instrumentation store tests covering before-write, after-temp-fsync, after-rename and after-directory-fsync failure outcomes. Workflow gates require exact test counts and zero failure/error/skipped cases.
- Validation is pending. Do not claim this phase passed until both push and PR matrices complete on API 26/API 35 and all four XML artifact sets are inspected.
- Previous phase was verified: push #48898358968 and PR #48898366427; all four reports had 163 tests, zero failures/errors/skips, including DatabaseFileOperationsTest 9/9.
- Safety boundary remains unchanged: these classes are not wired into the app; no live database movement, Room close/reopen, SAF, restore UI, rollback deletion or cleanup is enabled. Tests operate on temporary directories.
- ADR-034 records the accepted ordering and limitations. PR #1 remains Draft/open/unmerged; main untouched.

## Filesystem boundary CI correction — 2026-12-12

- The first API 26 PR job failed during Kotlin compilation in DatabaseFileOperations.kt: a default constructor lambda referenced an instance method before initialization. This was not a runtime filesystem failure; Android instrumentation was skipped as a consequence.
- Corrected by deferring default fsync action initialization to the class body after the directory property. All new JUnit methods explicitly declare Unit; added a before-rename injected-failure test and raised the exact CI gate to 9 cases.
- Fix commits: 45861f4913141614ad0aff4da6eed161b699a78e, d6ced260dcfc2c542433e0c25251e0d8fc77f5c3, 05716b7d3530f63a3e23c75fd89530bfbddfdc19, 2cd46d9d7ca363f0cd628de8a006fed030c01d98.
- Fresh push #48898278595 and PR #48898283835 are queued. No pass is claimed until both API levels finish and XML artifacts are inspected.

## Scoped database filesystem boundary — implementation started (2026-12-12)

- Closed the previous per-member ledger validation: push run [#48895362450](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48895362450) and PR run [#48895370570](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48895370570) both passed on API 26 and API 35.
- Downloaded and inspected all four XML artifacts: push API35 16581255056, push API26 16580475472, PR API35 16580292704, PR API26 16579639764. Every artifact contained **60 instrumentation + 94 JVM tests = 154**, with zero failures, errors or skipped tests. DatabaseFileMoveLedgerTest passed 11/11 and DatabaseFileSetTest 8/8 in all four artifacts.
- Added internal DatabaseFileOperations boundary and operation-scoped implementation. It permits only the live database name and this operation's UUID-bound staged/rollback names; rejects symlink/unsafe/non-regular members and occupied destinations; requires atomic move (no copy/delete or non-atomic fallback); exposes directory fsync separately; and injects faults before/after rename and directory fsync.
- Added 9 JVM tests using isolated temporary directories: scope enforcement, one-member move without touching sidecars, destination collision preservation, missing source, symlink source, post-rename exception/reconciliation inventory, pre-rename failure preservation, post-rename uncertainty, directory-fsync failure preservation, and fsync checkpoints. CI now requires exactly 9 DatabaseFileOperationsTest cases.
- This new boundary is not yet validated. Push/PR CI must complete on API 26 and API 35, and all XML reports must be inspected before proceeding.
- Important safety limits: the adapter is internal and not wired to Room or restore. Its move preflight is serialized only within this single process; no multiprocess lock is claimed. No live database, staging, rollback, SAF, Room close/reopen, restore UI or cleanup operation has been enabled.
- Next after validation: add a durable serialized per-member ledger store and an executor that enforces intent → atomic move → directory fsync → inventory verification → moved-state persistence, with fault injection and restart recovery. Keep all tests in temporary directories.
- PR #1 remains Draft/open/unmerged; main untouched.

## Move ledger compile failure — root cause and correction (2026-12-12)

- Investigated failed push run [#48894783185](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48894783185) and PR run [#48894788540](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48894788540), including all four job logs.
- Root cause on API 26 and API 35: Kotlin compiler rejected the backslash character escape in DatabaseFileMoveLedger.kt:148 (`Unsupported escape sequence`, followed by a parser error). The later missing instrumentation XML and test-verification step failures were downstream consequences because compilation stopped before tests and APK assembly.
- API 35 additionally exhausted three retries while resolving the Kotlin Compose plugin marker from configured repositories. This was a repository/network resolution failure, not a confirmed plugin-version incompatibility; the same plugin had resolved in earlier successful runs.
- Fixed the path separator validation using an unambiguous character-code comparison and added a regression test covering Windows-style separators for both source and destination names. The move-ledger CI gate now requires exactly 11 tests.
- Increased the Gradle transient dependency-resolution retry ceiling from 3 to 5 attempts with bounded increasing waits. Only repository/network signatures are retried; deterministic compilation and test failures still stop immediately. Exhaustion remains a hard failure.
- Fix commits: 491ad189b7181e3b5b785866267988e18978b5f5, 4054d019d1d0b0f0d10597ce3ec07bebd09c6916, 1ea94bbefeadd06362396d7fb50e864dcb1adad9, 6533be2647755c145f69dbd714bbb183b7c5bcb9.
- New full API 26/API 35 push and PR runs are required. The failed runs are not counted as passing; inspect all XML reports after the new runs complete.
- No filesystem mover or live database replacement has been enabled. PR #1 remains Draft/open/unmerged; main untouched.
## Database file-set inventory and per-member move ledger — 2026-12-12

- DatabaseFileSet inventory implementation passed push run [#48893163122](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48893163122) and PR run [#48893172402](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48893172402).
- Downloaded and inspected all four API 26/API 35 XML artifacts: each contained **143 total tests, zero failures, zero errors and zero skipped**. DatabaseFileSetTest passed 8/8 in every artifact. Artifacts: push API35 16579479864, push API26 16578324795, PR API35 16579657667, PR API26 16577868354.
- Added the pure immutable DatabaseFileMoveLedger: every database/sidecar member has explicit ABSENT, PENDING, MOVE_INTENT or MOVED progress. It requires write-ahead intent before rename and supports restart reconciliation from source/destination inventory. Ambiguous layouts fail closed.
- Added 10 JVM tests and a strict CI XML gate requiring exactly 10 DatabaseFileMoveLedgerTest cases. Source/test/workflow commits: 0ddb35bcd67473d49a726a49b6ffe2c1a09e5b2c, c09056330e58d350fd99d23b3cb2c31ab2a55c95, 118f17e0e2a04f36880392ca5f261f7ffeb57068.
- Current ledger stage is implemented but its fresh API 26/API 35 CI is pending. It is a pure model only; no file movement, Room lifecycle change, live DB swap, SAF, or cleanup is authorized.
- Next: implement an injectable filesystem boundary and a fault-injected per-member move executor in temporary directories only. Persist intent before each rename and completion after it; test crashes before/after rename and journal persistence, partial sets, restart reconciliation, destination collisions, symlinks, permissions and I/O failures. Keep production wiring blocked until those proofs pass.
- PR #1 remains Draft/open/unmerged; main untouched.
## SQLite database file-set inventory (2026-12-11)

- Closed the earlier API 26 empty-instrumentation-report incident by rerunning the failed job. The initial attempt produced an empty XML report (0 instrumentation tests); the retry produced a complete report.
- Push Run #48887219500 and PR Run #48887228915 both completed successfully on API 26 and API 35. The retry artifacts were manually inspected: each API has 60 instrumentation tests + 75 JVM tests, zero failures/errors/skips. RestoreJournalStoreTest is 8/8 on each API.
- Added read-only DatabaseFileSet inventory for the main SQLite DB and the known sidecars (-wal, -shm, -journal, .lck). It classifies each member as absent, regular file, or invalid; symlinks, directories and unsafe paths fail closed. Inspection is non-mutating and does not create, move, open or delete any candidate.
- Added 8 JVM tests covering stable member enumeration, main-only and full sidecar layouts, invalid directory and symlink members, path traversal rejection, read-only behavior and missing database directory.
- Added an explicit CI gate requiring exactly 8 DatabaseFileSetTest cases with no failures/errors/skips.
- Source commits: f0f35adfa5e3454b7fa7d268154ab39d06b59a9e; tests: 671361f073c0d4b7e2160470194369bd8ddd0e15; CI gate: c7c1c1d2861ced57934a0804e93e3c80dcbd571d and 62195da71650a6933a1c2bf0352de1be2be535bb.
- Validation of this new inventory slice is pending the next push/PR CI run and XML inspection. Do not treat it as verified until both APIs pass.
- Next: add a fault-injectable filesystem boundary for atomic per-member movement and durable per-member progress. Do not start moving the live DB or its sidecars until the journal can unambiguously recover every partial-move state. No production close/reopen, live DB swap, SAF, restore UI or destructive cleanup is authorized.

---

## CI resilience follow-up (2026-12-11)

- Added .github/scripts/gradle-retry.sh and routed the four Android Gradle tasks through it. It retries at most twice after the initial attempt and only when output matches transient plugin/dependency/network resolution failures (including the observed Compose plugin marker failure). Compilation, test, assertion and other deterministic failures are returned immediately; the final retry still fails the job if resolution remains unavailable.
- Validated the helper with bash -n and a controlled fake-Gradle test: a simulated missing Compose plugin was retried once and succeeded on attempt 2; a simulated Kotlin compilation failure exited immediately with its original status 7.
- Commit: 2a2512746a0ae45a8eb6b946fb933ffd212d745c. New Android CI push Run #48887219500 and PR Run #48887228915 are pending; do not claim this workflow change passed until both complete.
- Earlier Android Run #48886951207 (before the retry wrapper) remains in progress with both API legs in JVM tests at last poll. The older API 35 dependency retry Run #48885125801 has progressed through unit tests and APK assembly into instrumentation-test compilation; API 26 is already successful. XML report inspection remains required.

---

## Latest continuation — quiescence integration and restore recovery fault injection (2026-12-11)

- PR #1 remains Draft/open/unmerged on feature/android-app-foundation; main is untouched.
- Application-level quiescence tests are present. The resumed UI correctly reacquires observation leases; the test now checks zero active operations and permits lifecycle-owned observations after abort. Fix commit: 3ded8a3b4b90415f1f45a9e094db2f226b1c5f44.
- API 26 passed 57 instrumentation tests with zero failures/errors/skips in Run #48885125801. API 35's initial attempt failed before project configuration because Gradle could not resolve the published Kotlin Compose plugin marker 2.4.10; no tests ran. The failed API 35 job was rerun and was still executing JVM unit tests at the last poll. Cross-API sign-off is pending until that retry completes and XML artifacts are inspected.
- Started ADR-031 implementation without enabling any destructive restore behavior. Added internal fault checkpoints to RestoreJournalStore at before temporary write, after temporary-file fsync, after atomic rename and after directory fsync. Added three instrumentation tests proving: pre-rename failure preserves the previous committed journal; post-rename failure is treated as uncertain and the new phase is found by rereading; post-directory-fsync failure also leaves the committed journal readable.
- CI instrumentation gate now requires exactly 8 RestoreJournalStore cases (the original 5 plus 3 fault-injection cases). Constructor visibility is restricted to the module so internal fault injection does not leak through the public API.
- Implementation commits: 8f19db98ce034365217950dfaed7de525d218f11 (fault checkpoints), 18a88fff2a99ed0b87f567f4bd554fab1e373ee8 (fault tests), 8b87049b15ed838b51898357da9f24b22f8f6966 (CI test gate), 4c08039d21e0b86347e773b926e357d2ee72369d (constructor visibility hardening).
- Latest source validation was queued at push Run #48886951207 and PR Run #48886935394; these include the fault-injection source/test changes. Do not claim those tests pass until both matrix legs finish and their XML reports are inspected.
- Next fault-injection slice: executor-level file-set operations for DB plus SQLite sidecars, partial moves, restart recovery and validation/rollback failures. Keep the original database and every candidate file intact on ambiguous outcomes.
- Safety boundary unchanged: no production Room close/reopen API, live DB swap, SAF, restore UI or destructive cleanup. Restore remains blocked until executor and application-session handoff are proven.

---

## Current stage — database operation lease gate

- The application-owned Room session was verified on Android quality Run #48854652198. API 26 and API 35 each passed 47 instrumentation + 63 JVM tests; zero failures/errors/skips. Both XML artifacts were downloaded and manually inspected; DatabaseSessionControllerTest passed on each API.
- Added the first standalone DatabaseOperationGate implementation:
  - Session-generation-bound operation and observation leases with separate counters.
  - Operation leases wrap the full suspend block and release in finally on success, exception or cancellation.
  - Room-backed Flow leases are acquired when collected and released when collection completes or is cancelled; creating a Flow does not acquire a lease.
  - Quiescence blocks new admissions and waits for all active leases. It does not cancel coroutine Jobs or close Room.
  - Aborted quiescence can resume only after every lease drains; a gate can be marked closed only after quiescence.
  - A concurrency review caught and fixed a potential completion-signal race: the exact drain deferred is now captured while holding the gate lock before completion outside the lock.
- Added seven JVM tests covering lease accounting/idempotent lease close, admission and drain, exception cleanup, cancellation cleanup, Flow collection lifetime, stale-generation rejection, safe resume and idempotent quiescence/close transitions.
- Implementation commits: gate 26e9e95841730e00216dc86fa61a75de84950fbb; drain-signal race fix 9c0f0974ba4aeb8ee8c6fe8b5075aaf5f340deff; idempotent transitions 20be3eb22cfa020c93d29f999cb6355379d1f572; tests 5f81ca586387fa9390eeea421abbb2e9b270a5f1 and fc1a93ea2ad34c326dde8c99f95eb6c106b67029.
- CI diagnosis: Run #48857206747 failed on both APIs because JUnit requires test methods to return void; Kotlin inferred a non-Unit return type for quiescenceStopsAdmissionAndWaitsForExistingLeases() from its final assertThrows expression. The XML artifact was downloaded and inspected; all other JVM suites in that artifact passed, and instrumentation was skipped after the unit-test gate failed. Fixed the test signature to explicitly return Unit in commit b07655a9e22fc7b00d6633fa5bb9f5aae70c9270. The fix is awaiting a fresh API 26/API 35 run; no success is claimed.
- Repository integration is not yet done. All repository suspend operations and every Room-backed Flow must be wrapped before the gate can protect the live application. The application-owned presentation/session host must then explicitly dispose Compose/ViewModel collectors before quiescence can finish.
- No database close/reopen API, filesystem swap, SAF restore or restore UI is implemented or authorized.
- PR #1 remains Draft/open/unmerged. All work is on feature/android-app-foundation; main is untouched.

---

## Previous completed stage — deterministic restore recovery planner

- Added pure `RestoreJournalRecoveryPlanner`: it maps a committed journal phase plus the presence/absence of live, staged and rollback database files to one explicit recovery action.
- The planner performs no I/O, Room access, validation, deletion or rename. Any future coordinator must re-check the file inventory and validate the candidate immediately before mutation.
- It distinguishes clean startup, abort-before-swap, revalidate staged candidate before installation, validate installed candidate, restore original, finalize committed/rolled-back state, and fail-closed preservation for ambiguous layouts.
- Added 18 JVM tests covering normal crash windows and ambiguous/missing-file layouts. CI now requires exactly all 18 planner tests with no failures, errors or skips.
- Initial source commit: d8c02f934b76bebde1cc81b8367a5cbaead21654; tests: 7ec9a398744228827e87d2f499340f393aef85ed; CI gate: cc8dc3218ad50a888875e6c2eab9ea0d23e0aeb5. Safety refinement source: ab69114d7e359f59f197d905080c7566ad3eea58; regression test: 4ed8df39f619fe3ee6f0c76712be843207d2ff43.
- Previous RestoreJournalStore validation is complete on Run #48837127504: API 26 and API 35 each passed 46/46 instrumentation and 45/45 JVM tests; all five RestoreJournalStore tests passed on each API, with zero failures/errors/skips. Both downloaded XML artifacts were manually inspected.
- Initial planner implementation passed Run #48841245415: API 26 and API 35 each passed 46/46 instrumentation and 63/63 JVM tests; all 18 planner tests passed on each API with zero failures/errors/skips. Both XML artifacts were downloaded and manually inspected.
- Post-review safety refinement: when journal phase is ORIGINAL_MOVED and a staged DB exists, planner now returns VALIDATE_STAGED_DATABASE rather than INSTALL_STAGED_DATABASE. A staged file may have changed or become corrupt while the process was down; existence alone is not proof of validity. This refinement and its regression test passed Run #48847777865 on API 26 and API 35; both XML artifacts were downloaded and inspected.
- This is decision logic only. It does not implement filesystem replacement, rollback execution, sidecar handling, process-death coordination, Room lifecycle ownership, SAF or restore UI. Do not enable live restore.

## Previous completed stage — durable restore journal store

- Implemented `RestoreJournalStore` on the feature branch. It writes a versioned record plus SHA-256 integrity checksum to a same-directory temporary file, flushes and fsyncs file contents, atomically renames the temporary file over the journal, then fsyncs the containing directory.
- Reads fail closed: absent committed journal returns null; malformed UTF-8, missing/invalid checksum, checksum mismatch, oversized/non-regular files and unsafe/symlinked paths are rejected. A corrupt committed journal is preserved for diagnosis/recovery. An uncommitted temporary file is ignored.
- The store serializes access across instances in the process. It does not move, open, close, or delete the live database or journal. If an exception occurs after rename, the caller must reread journal state because the durable outcome may be uncertain.
- Added 5 Android instrumentation tests for persistence across store instances, legal phase replacement, corrupt journal rejection, checksum tamper detection and ignoring an uncommitted temporary file. CI gate requires all 5.
- Implementation commits: store 82a5d766eb5547ea2c94126f79a5fa1aeeb50bb7; path hardening 623eb317b12485f6e7d63389bae8b6625a6efed0; checksum d2f9f655cc298bd1ce7154081a977427a1fca4d3; newline correction 39135fe057e4addf51d58b2001a6cccecd80e73a; tests 635252fa18d3005e4f960f6c63e421799934f175; CI gate 3f19c80ef704f9c4a15a2771b50baea57252219f.
- Store verification completed on Run #48837127504. Both API 26 and API 35 XML artifacts were inspected: 46/46 instrumentation and 45/45 JVM tests, with zero failures/errors/skips; RestoreJournalStoreTest passed 5/5 on each API.
- Limitations intentionally remain: no multi-process locking, no journal cleanup/terminal compaction, no fault-injected crash between fsync/rename/directory-fsync, no database sidecar moves, no rollback executor, no process-death recovery coordinator, and no SAF/UI. Do not perform live database replacement.

# Med-Cabine — Canonical Project State

## Latest verified status — 2026-12-11

- Latest Android quality Run #48854652198 verified the application-owned database session on API 26 and API 35. Each inspected XML artifact reports 47 instrumentation + 63 JVM tests, zero failures/errors/skips; DatabaseSessionControllerTest passed on both APIs. RestoreJournalStore and the recovery planner remain verified by their earlier inspected runs.

- Restore journal serialization/state-transition foundation verified on Run #48827452276: API 26 and API 35 each passed 41/41 Android instrumentation and 33/33 JVM tests, zero failures/errors/skips; RestoreJournalRecordTest passed 10/10 on each API. Identity-binding hardening is a separate follow-up currently pending Run #48833243548.
- Restore preflight is verified on Run #48821412214 on API 26 and API 35. Both downloaded XML artifacts were inspected: each reports 41/41 Android instrumentation tests and 33/33 JVM tests, with 0 failures, 0 errors and 0 skipped tests. BackupRestoreValidatorTest executed and passed on both APIs.
- Earlier snapshot/archive service baseline Run #48756366623 was also inspected on both APIs: 40/40 instrumentation and 33/33 JVM, no failures/errors/skips. This includes the Room-owned VACUUM INTO snapshot and archive round-trip/cleanup.
- Previously observed defects and dispositions: separate-driver snapshot approach rejected after SQLITE_IOERR_SHORT_READ; snapshot creation moved to the live Room-owned writer connection. The .lck sidecar cleanup defect was fixed and passed both APIs. Earlier Gradle/version-catalog setup errors were corrected before the passing matrix. Strict XML report gates now require expected suites and named critical tests.
- No live restore/swap is implemented. SAF integration, closing/reopening the application database, atomic replacement, rollback and process-death recovery remain blocked pending a separately reviewed protocol and fault-injection proof.
- Feature branch only: feature/android-app-foundation. PR #1 remains Draft/open/unmerged. main untouched.
- Latest verified Android run: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48821412214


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

## Dashboard and monthly financial analytics — implemented and verified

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

1. Complete backup/restore and recovery. `BackupArchiveCodec` creates a versioned ZIP with SHA-256 integrity metadata and stages extraction without touching the live database. Verified on Android quality Run #48731882956: inspected XML confirms 8/8 `BackupArchiveCodecTest` JVM tests and 36/36 Room instrumentation tests, zero failures/errors/skips. The later mixed-driver snapshot candidate was rejected and removed after SQLITE_IOERR_SHORT_READ (Run #48736439535; artifact 16496852524: 37/38 instrumentation tests passed, with all 36 non-snapshot Room tests green). ADR-021 now requires a single Room `BundledSQLiteDriver` before snapshot design resumes. Still required: driver-backed Room proof on API 26/API 35, a proven consistent snapshot mechanism, SAF export/import, SQLite integrity and Room schema validation, staged atomic restore/rollback, and interrupted-swap recovery tests. Do not treat the archive codec as a complete backup feature.
2. Backup/restore, recovery tests and data export/import workflows.
3. Arabic/French localization, RTL, accessibility and usability.
4. Real-device acceptance: camera permission, barcode/QR focus, lifecycle, lighting, APK installation.
5. Extend workspace-level DB constraints to remaining related tables where appropriate.

## Continuity and quality protocol

At each resume: read this file, verify branch/PR/latest CI, then inspect source. Continue from the first incomplete item without asking the user to repeat settled decisions. Commit only on the feature branch. Inspect CI logs and test reports; never equate a commit or successful unit test with full release readiness.


## Room driver migration — current engineering gate (2026-12-11)

- PR #1 remains Draft/open/unmerged; `main` is untouched. The production Room builder in `MainActivity` still uses compatibility mode and does not call `setDriver`.
- Verified before the driver-backed test conversion: Android quality Run #48738388109 passed all steps. Its inspected artifact 16498520436 contains 36/36 instrumentation tests, 33/33 JVM tests (including 8/8 BackupArchiveCodecTest), zero failures/errors/skips. This validates the eight repository writer-transaction conversions while still in compatibility mode.
- Completed code conversion for the next gate:
  - All seven repository instrumentation test fixtures now configure `BundledSQLiteDriver`.
  - Added `RoomDriverTestQueries.kt`: test-only SQL assertions use Room `useReaderConnection` and `usePrepared`; no connection or statement escapes its callback.
  - Converted the financial, purchase and payment tests from `database.openHelper`/SupportSQLite cursor queries to prepared driver statements.
  - Converted both disk migration suites to use `BundledSQLiteDriver` when Room opens legacy v1/v2 and v4 fixtures. Legacy fixture files are created with Android's SQLiteDatabase, closed, and only then opened by Room; there is no simultaneous second driver.
  - Added `BundledDriverLifecycleTest` covering fresh creation, Flow invalidation after insert, close/reopen and persistence.
- CI gate was strengthened: require at least 37 Android instrumentation tests, at least one lifecycle test, all three v1→v7/v4→v7 migration cases, and zero failures/errors/skips. Latest head commit `22ee26ff4ae25a5c8a4bf9f71b4428cebd96375a`; Android run #48740509798 and companion checks #48740509713 are queued. No result is claimed yet.
- Earlier snapshot candidate remains rejected and removed. Run #48736439535 artifact 16496852524 showed 37/38 instrumentation tests passed and one SQLITE_IOERR_SHORT_READ failure in the unsafe mixed-driver snapshot test. No snapshot, SAF or restore code is accepted.
- The platform SQLite `VACUUM INTO` shortcut remains incompatible with minSdk 26. Do not copy a live database or WAL/SHM files.
- Next acceptance gates: inspect latest CI XML; fix every failure; prove all driver-backed repository/migration/lifecycle tests; then add API 26 and API 35 runtime coverage. Only after these pass may the production builder call `setDriver(BundledSQLiteDriver())`.
- Do not implement SAF, snapshotting, restore or rollback until the single-driver database architecture passes all required tests.

## Latest BundledSQLiteDriver test result — 2026-12-11

- Current branch head before this correction: `5989cab1c6648e86d60177239c4448be2a2c1f40`. Android run #48740686783 completed with 37 instrumentation tests: 36 passed, 1 failed, 0 errors, 0 skipped. Unit tests, BackupArchiveCodec tests, debug APK assembly and instrumentation compilation passed.
- Downloaded and inspected artifact `16498658109`. The sole failure was `ProductCodeRepositoryTest.databaseRejectsCrossWorkspaceProductCodeEvenWhenDaoGuardIsBypassed`: the bundled driver correctly rejected the composite foreign-key violation with SQLite result code 787 (`FOREIGN KEY constraint failed`), but the test asserted only the platform-specific `SQLiteConstraintException` type. The bundled-driver adapter surfaced `android.database.SQLException`; the underlying integrity protection did fire. All three migration cases and `BundledDriverLifecycleTest` passed in that run.
- Corrected only the test's exception recognition: it now accepts the platform constraint exception or the bundled-driver representation only when both SQLite result code `787` and the foreign-key failure message are present. The test still verifies that no invalid product code was persisted. Fix commit: `5905a9783c3a8fd2762114702c1ed000c08be91e`.
- Fresh validation on the corrected head is running: Android quality run #48742448347 and companion workflow #48742448326. Do not claim a pass until the Android XML artifact is downloaded and manually inspected.
- Production `MainActivity` remains in compatibility mode. API 26/API 35 driver-backed coverage is still required before enabling `BundledSQLiteDriver` in production. Snapshot, SAF and restore remain blocked.

## BundledSQLiteDriver — API 26/35 validation gate

- Corrected driver-backed run #48742539823 passed on the API 35 emulator. Downloaded artifact `16500166326` and manually parsed the XML: 37/37 instrumentation tests passed, 0 failures, 0 errors, 0 skipped. This includes `BundledDriverLifecycleTest` and all 3 migration cases. JVM XML: 33/33 tests passed, 0 failures/errors/skips; `BackupArchiveCodecTest` accounts for 8 passing cases.
- CI workflow now runs the same Android quality suite as a matrix on API 26 (`google_apis`, x86) and API 35 (`google_atd`, x86_64). Artifact names are API-specific. The strict 37-test, lifecycle, migration and zero-failure gates apply independently to both jobs.
- Matrix change commit: `ac224be4bbdc5521721f052925500020643b470d`. Await both new jobs and inspect both artifacts before declaring API 26/35 driver validation complete.
- Production `MainActivity` still uses Room compatibility mode. Do not enable BundledSQLiteDriver until both API matrix jobs pass and their XML reports are inspected. Backup snapshot/SAF/restore remain blocked.


## API 26/35 matrix attempt — Run #48744241697

- API 35 completed successfully. The downloaded artifact `16500382558` was manually inspected: **37/37 Android instrumentation tests passed** (0 failures/errors/skips); the JVM report contains **33/33 passed**, including 8/8 `BackupArchiveCodecTest`.
- API 26 did **not** execute instrumentation tests. Its emulator reported `sys.boot_completed=1`, but the framework-readiness probe never achieved five consecutive successful checks. The API 26 artifact `16500943280` contains the 33 passing JVM tests but no Android instrumentation XML. Therefore this is an emulator/framework readiness failure, not an observed application test assertion failure; API 26 driver compatibility remains unproven.
- The failed readiness probe previously suppressed individual command output, preventing diagnosis. CI commit `6fc6bcdd4dd826d6c4e20582ca46dd0897770cb5` replaces the opaque one-line probe with named checks (`pm list packages`, activity, storage and framework package path), captured diagnostics, a 240-second deadline and five consecutive stable probes. It also uses `pm path` rather than the newer `cmd package path` form.
- A fresh API 26/35 matrix run is required. Do not enable the production `BundledSQLiteDriver` or proceed with snapshot/SAF/restore until API 26 produces and passes the complete instrumentation report.
- PR #1 remains Draft/open/unmerged; `main` is untouched.

### Readiness diagnostic correction — Run #48746046917

- The diagnostic attempt itself exposed a workflow scripting issue: `android-emulator-runner` executes each configured `script` line as a separate `sh -c` command. The multi-line Python heredoc was therefore split; the shell tried to execute `import` as a command and exited 127 on both API 26 and API 35. No instrumentation tests ran on either API in Run #48746046917.
- This was a CI script-format failure, not a database or application test failure. Rewrote the readiness diagnostic as one `python3 -c 'exec(...)'` command, preserving named package/activity/storage/framework checks, failure output and five consecutive successful probes.
- Correction commit: `89f10631edfb316c8a6c00af79e13cea6a8723d0`. Fresh matrix run is pending/in progress. Production Room remains in compatibility mode; API 26 driver validation and backup snapshot/SAF/restore remain blocked.

### Readiness probe quoting fix — Run #48746817006

- The previous one-line `python3 -c 'exec(...)'` attempt still failed before instrumentation on both API levels: the workflow command contained double-escaped newline sequences, so Python received literal `\\n` characters and raised `SyntaxError: unexpected character after line continuation character`.
- Corrected the escaping so the `exec` string receives actual newline escapes while retaining a single shell command. Fix commit: `44b9695313e6fb49bbd3a503a99f139a5d5e5d41`.
- Run #48746817006 is not accepted: both API jobs stopped before tests. A fresh run on the corrected workflow is required. No application source or production database-driver configuration was changed.

### BundledSQLiteDriver API 26/35 matrix — verified

- Android quality Run #48747668928 completed successfully on both emulator APIs. Artifacts were downloaded and manually inspected:
  - API 26 artifact `16501442719`: **37/37 Android instrumentation tests passed**, 0 failures/errors/skips; **33/33 JVM tests passed**, 0 failures/errors/skips.
  - API 35 artifact `16502147339`: **37/37 Android instrumentation tests passed**, 0 failures/errors/skips; **33/33 JVM tests passed**, 0 failures/errors/skips.
- Both Android XML reports include `BundledDriverLifecycleTest` (1 case) and all 3 driver-backed migration cases. Both JVM reports include `BackupArchiveCodecTest` 8/8.
- The earlier failures were CI script execution/quoting defects, not application test failures. The corrected one-command readiness probe is in commit `44b9695313e6fb49bbd3a503a99f139a5d5e5d41`.
- This closes the test-only API 26/35 driver matrix gate. It does **not** yet validate the production app startup path: `MainActivity` still uses Room compatibility mode. Next is a source audit of production migrations, callbacks, raw queries and repository transaction entry points, then a controlled production-builder switch followed by another full API 26/35 regression. Snapshot/SAF/restore remain blocked until a safe snapshot mechanism is independently proven.

### Production BundledSQLiteDriver activation — verified

- Source audit confirmed all six schema migrations provide equivalent Room `SQLiteConnection` and legacy `SupportSQLiteDatabase` callbacks; production code contains no `openHelper` or raw `SupportSQLiteDatabase` access outside those migration overloads. Multi-row repository writes use `withWriterTransaction` (`useWriterConnection` + `immediateTransaction`); single-row writes remain DAO operations, and ProductCodeDao transaction methods are Room-managed.
- Added `MedCabineDatabaseFactory` as the single production Room configuration. It selects `BundledSQLiteDriver`, registers migrations 1→2 through 6→7 and is now used by `MainActivity`.
- Converted the bundled-driver lifecycle and all three migration cases to use the same factory as production. This removes duplicated test-only builder configuration and validates the actual app database factory.
- Android quality Run #48749071609 passed on both APIs. Manually inspected artifacts:
  - API 26 artifact `16502992530`: **37/37 Android instrumentation** and **33/33 JVM** passed; zero failures/errors/skips.
  - API 35 artifact `16503007202`: **37/37 Android instrumentation** and **33/33 JVM** passed; zero failures/errors/skips.
  - Both Android reports include `BundledDriverLifecycleTest` and all 3 migration cases; both JVM reports include `BackupArchiveCodecTest` 8/8.
- Production Room now uses the bundled driver. This closes the single-driver runtime activation gate, but does not validate any backup snapshot operation. The previous mixed-driver snapshot candidate remains rejected; snapshot/SAF/restore remain blocked pending a new Room-owned snapshot design and concurrent-writer tests on API 26/35.
- Implementation commits include factory `61250ba`, production wiring `29a139a`, lifecycle test `1d6ad1c`, migration tests `d7c8322` / `f3d64b1`, and writer-helper documentation `eccd676`. PR #1 remains Draft/open/unmerged; `main` is untouched.


## Restore journal store validation correction — pending (2026-12-11)

- Run #48836261850 failed before Android instrumentation. API 35 completed **45/45 JVM tests, zero failures/errors/skips**, but its report gate incorrectly looked for the five Android RestoreJournalStoreTest cases in JVM XML. API 26 failed earlier during Kotlin Compose plugin marker resolution; no tests ran on that leg. The plugin resolution failure is not yet classified as a source incompatibility because the same plugin resolved in the API 35 leg; the next matrix run must establish whether it recurs.
- Corrected the workflow: JVM reports now gate only JVM suites; Android instrumentation reports require all five RestoreJournalStoreTest cases and no failed/errored/skipped cases. The instrumentation minimum is raised from 41 to 46 so missing discovery cannot pass silently.
- Workflow correction commit: cf6ef7c57c40a2be5b828353874e38457a58f4bc.
- Fresh validation is running on both API 26 and API 35: [Android quality Run #48837127504](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48837127504). This is pending; no claim of successful store execution or backup readiness is made.
- No live database replacement, Room lifecycle refactor, SAF restore UI, or user-facing backup/restore capability has been started. PR #1 remains Draft/open/unmerged; main untouched.


## Repository gate integration — CatalogueRepository (2026-12-11; verified)

- Confirmed the preceding `WorkspaceRepository` integration from run #48863908963: API 26 and API 35 each passed 47 Android instrumentation tests and 72 JVM tests; zero failures, errors or skips.
- Integrated the shared session gate into `CatalogueRepository`. All catalogue and product-code Room Flows acquire observation leases at collection time. Code lookup and price-history reads acquire finite-operation leases. Product creation/edit/archive and barcode add/remove operations hold operation leases across their complete Room writer transactions.
- `DatabaseSessionController` injects the same session gate into Workspace and Catalogue repositories. Its cleanup preserves the original open failure if closing a partially created DB also fails.
- Added `CatalogueRepositoryGateTest` with real in-memory Room instrumentation: observation lease held until collector cancellation/drain, and product writes rejected after quiescence starts.
- Verified downloaded XML artifacts for both push run [#48867374463](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48867374463) and PR run [#48867386954](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48867386954). Each API 26/API 35 leg in both runs passed 49 Android instrumentation tests and 72 JVM tests, with zero failures, errors or skips. `CatalogueRepositoryGateTest` passed 2/2 on each API.
- The verified source commit was `d17ce78795d61dc1366980115f295cfe3584b49a`.

## Repository gate integration — OperationRepository and DashboardRepository (2026-12-11; validation pending)

- Injected the shared session-owned gate into `OperationRepository` and `DashboardRepository`; production `DatabaseSessionController` supplies the same gate instance already used by Workspace and Catalogue.
- Added collection-time observation leases to operation pages, operation history, date/type totals, open purchase balances, and the combined dashboard Flow. Dashboard uses one lease around the combined Flow.
- Added operation leases spanning complete Room transactions for purchase, payment allocation, transfer, expense and income writes. Expense/income share one guarded private path to avoid nested leases.
- Added `OperationRepositoryGateTest`: four operation read Flows retain/release their lease on cancellation; dashboard collection retains/releases one lease; five write paths are rejected after quiescence and leave operations, purchase lines, allocations and transfers unchanged.
- Added ADR-029. Full API 26/API 35 matrix and XML inspection are still required before this stage is accepted.
- Backup/restore UI, SAF replacement, and database close/reopen remain blocked until UI-owned Flow collectors are explicitly disposed and all remaining direct Room access is accounted for. PR #1 remains Draft/open/unmerged; `main` is untouched.


## Session presentation lifecycle host — implementation in progress (2026-12-11)

- Added an Application-owned lifecycle host that mirrors the currently attached Activity while allowing all Compose lifecycle-aware collectors to be paused independently at CREATED.
- MainActivity supplies this host through Compose LocalLifecycleOwner and attaches/detaches using owner identity, preventing a destroyed Activity from detaching a newer Activity after recreation.
- WorkspaceViewModel now uses WhileSubscribed with zero stop timeout to avoid a five-second lingering upstream Room Flow.
- Application orchestration pauses presentation on Dispatchers.Main.immediate before awaiting the shared database operation gate. Abort waits for all leases to drain, reopens admission, then resumes presentation.
- Added lifecycle host tests for pause/resume and Activity recreation ownership. These tests do not yet prove real Compose collector cancellation or lease drain; full Compose integration/fault tests and API 26/API 35 XML inspection remain mandatory.
- No database close/reopen, filesystem replacement, SAF or restore UI was added. PR #1 remains Draft/open/unmerged; main untouched.


## Durable database-file move executor — expanded recovery matrix (2026-12-12)

- Added `DatabaseFileMoveExecutorFaultMatrixTest` with three deterministic JVM tests:
  - Inject directory-fsync interruption after each of the five file-set members (main DB, WAL, SHM, rollback journal and lock marker), then instantiate a fresh executor and prove recovery completes without losing a file.
  - Inject a pre-rename filesystem I/O failure at each member, verify the source remains present and earlier moves remain recoverable, then retry successfully. This simulates the executor's permission/storage error boundary; it does not claim to reproduce actual ENOSPC or OS permission enforcement.
  - Add an unexpected SHM sidecar after initial inventory and verify the executor fails closed while preserving both the moved main database candidate and unexpected source sidecar.
- Strict JVM CI gate now requires exactly 3 fault-matrix cases, all passing with no failures/errors/skips.
- Test commit: `f257f5653ffc31865c702d0bc2b80cdfe6a2ea07`; workflow gate commit: `a7981b9b489f50e56edb9411443f0ad69b91b906`; ADR-034 documentation commit: `95a613e9cf0d9e19a30b4fad8d25efdbdd381d5b`.
- Baseline move-ledger/executor API matrix artifacts from Run #48900401205 (push) and Run #48900408114 (PR API 35) were manually inspected: each contained 184 tests, 0 failures, 0 errors and 0 skipped; the new executor 10/10, codec 4/4 and ledger-store instrumentation 7/7 all passed. PR API 26 required a retry because Gradle could not resolve the Kotlin Compose plugin marker after five attempts; that failure occurred before test execution and produced no XML. The failed API 26 job was rerun; acceptance of the baseline PR run remains pending until its retry completes.
- Expanded fault-matrix API 26/API 35 validation is running on Android quality Run #48902389522: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48902389522. Do not accept this phase until both API jobs pass and the artifacts are downloaded and manually inspected.
- No live database file movement, rollback cleanup, Room close/reopen, SAF or restore UI is enabled. The executor remains an isolated recovery primitive. PR #1 remains Draft/open/unmerged; `main` is untouched.


## Real Android process-death recovery proof — implementation pending CI (2026-12-12)

- Added debug-only helper Service in process `:move-recovery-probe`; the component is declared only in `src/debug/AndroidManifest.xml`, not the production main manifest or release variant.
- Instrumentation scenario persists a real checksummed move ledger and five-member file set in app-private no-backup storage, then runs five independent crash/restart iterations. In each iteration the helper process terminates itself immediately after the atomic rename of a different member, before directory fsync/MOVED commit.
- The instrumentation process waits for the helper PID to disappear, verifies the exact inventory and ledger state at each boundary (prior members MOVED, interrupted member MOVE_INTENT, later members PENDING), launches a fresh helper process, and verifies recovery completes all five members with original bytes intact.
- Added runtime PackageManager topology test: all production activities/services/receivers/providers must use the default app process. The debug-only crash probe is explicitly excluded and asserted to use its dedicated process.
- New instrumentation gate requires exactly 2 process-recovery tests, with no failures/errors/skips; minimum instrumentation count raised from 51 to 53.
- Implementation commits: test manifest/service and process test are recorded in the feature branch history; strict CI gate commit `063276e612328ed76f7a4f3e96d147a8926857b1`; ADR-035 added immediately after.
- **Validation pending:** API 26/API 35 must both execute the real process-death test successfully and produce XML. This test is intentionally isolated to debug/test builds and does not enable live database replacement or production restore.


## Real Android process-death recovery — verified (2026-12-12)

- Verified on commit `e993149f6041e40a87d3ce7724dfc9d2819dc7d0`.
- Push Android quality run [#48953782319](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48953782319) and PR Android quality run [#48953786237](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48953786237) both completed successfully on API 26 and API 35.
- Downloaded and manually inspected all four API-specific XML artifacts (push + PR):
  - Each Android instrumentation report: **69 tests, 0 failures, 0 errors, 0 skipped**.
  - Each JVM report: **120 tests, 0 failures, 0 errors, 0 skipped**.
  - Both `DatabaseFileMoveProcessRecoveryTest` cases passed on every API/run.
- The process-recovery test performed five independent helper-process deaths, one immediately after each member's atomic rename, then recovered from the durable ledger in a fresh process and verified all five destination file contents and MOVED states.
- The installed production component topology test passed: production components remain in the default app process; the secondary process exists only for the debug-only probe.
- This proves Android process-death recovery for the isolated file-move executor. It does **not** prove power-loss/device-reboot durability, actual ENOSPC/permission enforcement, or safe replacement of the live Room database.
- PR #1 remains Draft/open/unmerged; `main` is untouched.

### Next controlled phase — Room session handoff (not yet implemented)

- Add a separately reviewed Room session lifecycle protocol for quiesce → drain → close → reopen/validate → publish a strictly newer generation.
- First prove close/reopen against the same unchanged database file using the production Room factory, without invoking the file mover or changing any live database path.
- Exercise repository reads/writes, Flow collector disposal, stale-generation rejection, close failure, reopen failure, repeated calls and process/activity lifecycle boundaries on API 26/API 35.
- Only after this isolated handoff passes may a later ADR consider connecting it to the restore executor. No live file swap, rollback cleanup, SAF or restore UI is authorized in this phase.


### ADR-036 implementation candidate — validation pending (2026-12-12)

- Added a serialized Room session replacement path on the feature branch. It refuses to proceed unless the previous generation is QUIESCING with zero active operation/observation leases.
- It closes only the old Room instance, opens the same production database name through `MedCabineDatabaseFactory`, and validates `integrity_check`, `foreign_key_check`, and schema `user_version=7` before publishing a new immutable repository graph.
- Session generations increase monotonically; controller transitions fail closed if close/open/validation is uncertain. No database file move/copy/delete or restore wiring is used.
- Application orchestration pauses presentation, serializes replacement/abort, clears the old Activity ViewModelStore, recreates the Activity, and keys every new ViewModel by session generation.
- Added an API instrumentation test for same-file persistence, new repository graph/generation, old gate closure and stale-generation rejection.
- **Not yet verified.** Full API 26/API 35 CI and XML inspection are required. Failure injection for close/open/validation boundaries remains a follow-up gate; this candidate does not authorize live restore.


## Room session handoff failure-injection phase — verified (2026-12-12)

- Verified on feature-branch commit `e3d4eb735822c02268fa7646f7876142a4e42c3f` in PR Android quality run [#48963771974](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48963771974). Both API 26 and API 35 jobs completed successfully.
- Downloaded and manually inspected both artifacts: API 26 and API 35 each report **73 Android instrumentation tests, 0 failures, 0 errors, 0 skipped**. `DatabaseSessionControllerTest` is exactly **7/7** on each API, including same-file persistence/generation handoff and close/open/validation failure injection. All JVM XML suites in both artifacts also have zero failures/errors/skips.
- Failure behavior is fail-closed: uncertain close does not mark the old gate CLOSED; failed reopen publishes no new generation; failed validation closes the unpublished candidate and leaves the controller unavailable.
- The successful same-file handoff preserves the existing database path and data, publishes a new repository graph/generation only after validation, and rejects old-generation access.
- This proves the isolated Room session handoff and its injected failure boundaries only. It does **not** prove live database file replacement, rollback recovery, power-loss durability or restore safety.
- Live database file movement, rollback deletion, SAF and restore UI remain blocked. PR #1 remains Draft/open/unmerged; `main` is untouched.


## Concurrent Room handoff cancellation — implementation pending validation (2026-12-12)

- Added an instrumentation test that holds the first Room reopen at candidate validation, queues a second caller on the controller mutex, cancels that waiter, then verifies the active handoff still publishes exactly one newer generation.
- CI requires exactly eight DatabaseSessionControllerTest cases and at least 57 instrumentation tests; the new concurrency/cancellation case is checked by exact name.
- This extends the already verified same-file handoff/failure-injection milestone. The new case is **not yet accepted** until API 26 and API 35 both pass and their Android/JVM XML artifacts are manually inspected.
- No live database file movement, rollback cleanup, SAF or restore UI is authorized.


## Concurrent Room handoff waiter cancellation — verified (2026-12-12)

- Verified on commit `731c877de6374cdf845d4934acc2df9dd6aab14c`, PR Android quality run [#48979196912](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48979196912).
- API 26 and API 35 jobs both completed successfully. Downloaded and manually inspected both XML artifacts: each reports **194 tests, 0 failures, 0 errors, 0 skipped**; `DatabaseSessionControllerTest` is exactly **8/8** on each API.
- The new `cancelledConcurrentReopenWaiterDoesNotInterruptActiveHandoff` case passed on both APIs. It proves cancellation of a queued second caller does not interrupt the first active same-file Room handoff or cause duplicate generation publication.
- This is limited to the isolated Room session transition. It does not prove safe live database replacement, rollback cleanup, power-loss durability, SAF or restore readiness.
- PR #1 remains Draft/open/unmerged; `main` is untouched.


## Application-level Room quiescence cancellation — verified (2026-12-12)

- Verified on commit `c3dea22f8a2149af32af49735bbaf0b34494e564`: PR Android quality run [#48983320010](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48983320010) and push run [#48983317346](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48983317346) both passed on API 26 and API 35.
- All four push/PR API artifacts were downloaded and manually inspected. Each has **75 Android instrumentation + 120 JVM = 195 tests**, with **0 failures, 0 errors and 0 skipped**. `DatabaseSessionControllerTest` is exactly **9/9** on both APIs; `cancelledApplicationReopenBeforeRoomCloseCanBeExplicitlyAborted` passed exactly once in each report.
- Proven behavior: cancellation before Room close leaves the existing session published, presentation paused and gate QUIESCING while the outstanding operation lease remains active. After lease release, explicit `abortDatabaseQuiescence()` resumes the same gate and UI.
- This is not proof of cancellation after Room close, live DB replacement, rollback cleanup, SAF, restore UI or power-loss durability. PR #1 remains Draft/open/unmerged; `main` is untouched.


## Post-close cancellation safety — implementation pending validation (2026-12-13)

- Added `cancellationDuringCandidateValidationAfterRoomCloseFailsClosedWithoutPublishing` to the real Android `DatabaseSessionControllerTest` suite.
- The test cancels while a newly opened Room candidate is blocked in validation, after the previous Room instance has closed. It requires the candidate to close, the old generation to remain CLOSED, and `currentSession()` to remain unavailable.
- CI exact gate increased to 12 controller tests. Validation on API 26 and API 35 is pending; no claim of acceptance is made until both reports pass.
- This is a session-lifecycle safety test only. Live database file replacement, rollback cleanup, SAF and restore UI remain blocked. PR #1 remains Draft/open/unmerged; `main` is untouched.


## ADR-040 validation — verified (2026-12-13)

- Verified on commit `d47d9d153ddce356b7cca4e1169b7af748f360a3`, Android quality run [#49140126421](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49140126421).
- API 26 and API 35 both passed the full Android quality workflow. Downloaded and manually inspected both API-specific XML artifacts: each contains **102 Android instrumentation tests + 181 JVM unit tests**, with **0 failures, 0 errors and 0 skipped**.
- `DatabaseSessionControllerTest` is exactly **13/13** on each API, including cancellation during durable file replacement. `AndroidRestoreStartupInspectorTest` is **10/10** on each API. APK assembly, instrumentation compilation, emulator execution, strict XML validation and report upload all passed.
- The cancellation case proves the durable file callback finishes under `NonCancellable`, then cancellation propagates before any candidate Room instance is opened or a new session is published; the controller remains fail-closed.
- This closes the post-close/file-callback cancellation test gate only. It does not authorize connecting live database replacement to the restore workflow, deleting rollback files, or claiming power-loss durability.
- PR #1 remains Draft/open/unmerged; `main` is untouched.

### Next controlled phase — restore orchestration design review

- Audit the existing importer, preflight validator, four-leg durable move ledgers, restore journal, startup inspector and Room session controller as one end-to-end state machine.
- Define and document the exact forward/rollback transitions, cancellation boundaries, process-death recovery and candidate validation requirements before wiring any live database path.
- Add deterministic fault-injection coverage for every cross-component boundary, then API 26/API 35 runtime coverage. Do not expose a restore action or delete any rollback candidate until this proof is complete.


## Restore transaction design review — completed (2026-12-13)

- Verified the latest Android code commit `82a0f4f86f5f67b3c3481b6df476339b31448133` on Android quality run [#49141048261](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49141048261). Both API 26 and API 35 passed; downloaded and inspected each XML artifact: **102 Android instrumentation + 181 JVM tests**, zero failures, errors or skipped tests.
- The new Room-owned SQLite snapshot path, SAF archive export/import, preflight migration/validation, journal, per-member durable move ledgers and rollback recovery components compile and pass their current suites.
- End-to-end review found no production restore transaction coordinator yet. Startup intentionally auto-recovers only the two rollback phases; PREPARED, ORIGINAL_MOVED, RESTORE_INSTALLED and COMMITTED remain fail-closed pending candidate validation and transaction orchestration. MainActivity currently exposes backup export only, not restore.
- Added `docs/RESTORE_TRANSACTION_DESIGN.md` describing the required forward state machine, restart behavior, Room post-validation/pre-publication handoff, and deterministic fault-injection acceptance matrix.
- Documentation-only workflow [#49142619748](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49142619748) passed on design commit `a924f8f53827fcaec8376022e902139aec547f80`.
- No live database replacement or restore UI was wired. PR #1 remains Draft/open/unmerged; `main` is untouched.

### Next engineering gate

Implement the transaction coordinator and a narrow post-validation/pre-publication hook in the Room session handoff, then add process-restart fault-injection tests for every journal and file-move boundary. Keep restore UI disabled until API 26/API 35 and real-device acceptance gates pass.
