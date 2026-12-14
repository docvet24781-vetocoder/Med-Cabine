## 2026-12-14 rollback process-death coverage update

- Added two production-coordinator rollback interruption tests: after durable `ROLLBACK_STARTED`, and after the first rollback-to-live atomic rename with the ledger still at `MOVE_INTENT` in `FAILED_INSTALL_STAGED`.
- Each test kills the isolated helper process, inspects the persisted journal/ledger and five database-member file inventories, then invokes a fresh startup inspector to complete rollback. The assertions cover byte-identical original members restored live, failed candidate bytes preserved in staging, completed rollback ledger, and terminal validation callback invocation.
- Android run [#49322828759](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49322828759): API 26 and API 35 each passed **141 instrumentation tests, 0 failures, 0 errors, 0 skipped**. Exactly eight process-recovery test cases were discovered.
- Important boundary: the two rollback process-death probes use byte fixtures and a validation callback counter. They do not exercise actual SQLite/Room open or integrity validation after process death. Production Room integration/session tests are separate.
- The eight cases comprise six production coordinator crash checkpoints (four forward and two rollback) plus two generic helper/service checks. CI guard commit `306067c731542839b77da5a1380135c03a2c6e2d` now asserts the exact eight test names, not merely a count; this guard commit still requires its own CI run.
- Remaining gaps: process death around actual candidate Room validation and the controller's validated-but-unpublished `beforePublish` commit, additional journal/ledger boundaries, complete startup idempotence, and physical-device acceptance. Restore UI remains disabled.

---

## 2026-12-14 production process-death coverage update

- Added a fourth isolated helper-process crash probe at the durable `RESTORE_INSTALLED` journal transition. The helper dies after the journal write and before the coordinator proceeds to independent Room validation.
- Four production coordinator boundaries are now exercised by actual helper-process termination: first original-member atomic rename, first directory fsync, durable `ORIGINAL_MOVED`, and durable `RESTORE_INSTALLED`.
- The RESTORE_INSTALLED test checks the completed original-to-rollback and staged-to-live ledgers, exact installed live candidate bytes, preserved original rollback bytes, consumed staged source, and fresh-inspector decision `VALIDATE_INSTALLED_DATABASE`; it also asserts no Room validation callback is invoked by startup inspection for this blocked state.
- Android run [#49309000514](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49309000514), commit `92647367bfd7da480ffafa68fb497896477850f6`: API 26 and API 35 passed, each with **199 JVM + 139 instrumentation = 338 tests**, zero failures/errors/skips. The process-recovery test class executed exactly six cases, four of which exercise the production restore coordinator.
- Still not covered by these process-death probes: interruption during/after actual isolated candidate Room validation; the interval after production Room session validation but before the `beforePublish` journal commit; rollback transition crash boundaries; complete startup recovery/idempotence matrix; physical-device acceptance. No restore UI is enabled.

---

## 2026-12-14 startup coverage and CI correction

- The CI exact-count guard for `AndroidRestoreStartupInspectorTest` was updated from 15 to 18 after adding persisted-state startup tests for `PREPARED`, `ORIGINAL_MOVED`, and `RESTORE_INSTALLED`. This changes only the expected count; all failure/skip assertions remain active.
- Android quality run [#49293675812](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49293675812), commit `06cf1e631bcc35bd869d0bd9ce28e0f11bd283f3`: API 26 and API 35 passed, each with **199 JVM + 135 instrumentation = 334 tests**, zero failures/errors/skips. Each executed 18 startup-inspector cases. Workbook PR and push runs [#49293675920](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49293675920) and [#49293666425](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49293666425) passed.
- The three added startup tests validate persisted filesystem/journal layouts against a newly constructed inspector. They do not kill and relaunch the app process; do not count them as production process-death coverage.
- Actual startup policy: the inspector performs ledger-aware rollback for `ROLLBACK_STARTED` and `FAILED_INSTALL_STAGED`; terminal `COMMITTED`/`ROLLED_BACK` states are independently validated. `PREPARED`, `ORIGINAL_MOVED`, and `RESTORE_INSTALLED` remain blocked/fail-closed in `MainActivity`, with candidate files preserved. This is safe preservation, not automatic forward recovery.

### Remaining release gates

1. Production restore transaction process-death matrix across journal persistence, every move-ledger persistence/rename/fsync boundary, candidate Room validation, rollback, and controller pre-publication commit. Existing separate-process coverage proves only the generic database-file move executor.
2. Idempotent startup behavior for all supported recovery states, including the currently blocked forward/intermediate phases.
3. Physical-device acceptance on real Android hardware.
4. User-facing restore UI remains disabled until these gates are completed and reviewed.

---

## 2026-12-14 implementation and validation update

This addendum supersedes the earlier statements in sections 2–3 that described the production orchestration as missing. The production path is now connected internally through the application-scoped `RestoreWorkflow` and is covered by `RestoreWorkflowProductionIntegrationTest`; it is still not exposed through a user-facing restore screen.

- Production flow now performs SAF document import, archive validation, Room migration/integrity preflight, operation-scoped durable staging, application-level restore serialization, presentation pause and database-lease quiescence, Room close, journaled file replacement, independent candidate validation, production Room reopen, and durable journal commit in the controller's `beforePublish` hook.
- The integration test exercises the production factory with a controlled read-only document boundary and performs two consecutive restores through Room. It verifies session-generation increments, workspace preservation, SQLite integrity, input-stream closure, unchanged source bytes, import-temp cleanup, and a retained `COMMITTED` journal.
- The second-restore candidate/terminal-cleanup interaction was corrected: the retirer receives the next canonical operation UUID and preserves only that operation's exact staged database while rejecting unrelated staged candidates and sidecars.
- Latest Android quality run [#49278175903](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49278175903), commit `13af6bf3ca98eb245994214308bd626650325f1c`: API 26 and API 35 both passed. Both downloaded XML artifact sets were inspected: each contains **199 JVM tests + 132 instrumentation tests = 331 tests**, with **zero failures, zero errors and zero skipped tests**.
- Workbook quality workflow [#49278176024](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49278176024) also passed.

### Remaining release gates (not yet proven)

1. Full restore-transaction process-death matrix across journal transitions, every move-ledger persistence/rename/fsync boundary, candidate Room validation, rollback, and controller pre-publication commit. The existing separate-process test proves the generic five-member move executor's recovery, not the complete production restore state machine.
2. Restart inspection/recovery idempotence for all supported states, including safe preservation of orphan staged candidates created before a journal exists.
3. Real-device acceptance on physical Android hardware; emulator API 26/API 35 results do not replace it.
4. User-facing restore UI remains disabled until the above gates pass and are reviewed.

PR #1 remains Draft/open/unmerged. All changes remain on `feature/android-app-foundation`; `main` is untouched.

---

# Restore transaction design and release gates

Status (2026-12-14): production restore orchestration and two-consecutive-restore integration are implemented. Startup-state tests and Android CI pass on API 26/API 35 at `06cf1e631bcc35bd869d0bd9ce28e0f11bd283f3`. No user-facing restore UI is exposed. Full transaction-level process-death matrix and real-device acceptance remain release gates.
Reviewed against branch commit `06cf1e631bcc35bd869d0bd9ce28e0f11bd283f3` (2026-12-14).

## 1. Verified components

- `RoomOwnedSqliteSnapshotter` creates a consistent snapshot through the production Room writer connection and validates the snapshot with the production BundledSQLiteDriver.
- `BackupArchiveService` and `BackupArchiveCodec` create a bounded archive with manifest metadata and SHA-256 validation.
- `SafBackupExporter` and `SafBackupImporter` isolate SAF stream ownership and private staging.
- `BackupRestoreValidator` copies an extracted database to a private preflight database, runs the production Room migrations, then checks SQLite integrity, foreign keys, and schema version 8. It does not touch the live database.
- `RestoreJournalStore` persists checksummed journal state using temp-file fsync, atomic rename, and directory fsync.
- `DatabaseFileMoveLedgerStore`, `DatabaseFileMoveExecutor`, `ScopedDatabaseFileOperations`, and `RestoreMoveLedgerRecoveryCoordinator` provide operation-scoped, per-member write-ahead move tracking and reconciliation.
- `RestoreLedgerRecoveryExecutor` can complete rollback legs before Room startup. It never opens Room or deletes candidates.
- `RestoreTransactionCoordinator` now journals the forward file swap, validates the installed candidate, rolls back on failure, and exposes a commit hook intended for the session controller's `beforePublish` callback.
- `RestoreDatabaseIntegrityValidator` independently opens a selected database through Room and checks SQLite integrity, foreign keys, and the current schema version. Terminal COMMITTED/ROLLED_BACK startup states are independently validated before startup is allowed.
- `DatabaseSessionController.replaceAfterQuiescence` closes the current Room session after leases drain, executes a non-cancellable file callback, then opens and validates a new Room session before publishing it.

## 2. Production integration and current startup policy

The application-scoped production path is connected internally through `RestoreWorkflow.from`: SAF import, archive and migration/integrity preflight, operation-scoped staging, workflow serialization, presentation pause and Room-operation quiescence, Room close, journaled file replacement, independent candidate validation, production Room reopen, and journal commit from the session controller's `beforePublish` hook. The production instrumentation test executes two consecutive restores and checks generation changes, workspace preservation, SQLite integrity, SAF stream closure, immutable input bytes, import-temp cleanup, and the terminal `COMMITTED` record. There is no user-facing restore UI.

Startup recovery is intentionally partial and fail-closed:
- `ROLLBACK_STARTED` and `FAILED_INSTALL_STAGED`: reconcile durable move ledgers and complete authorized rollback before Room startup.
- `COMMITTED` and `ROLLED_BACK`: independently validate the live database before allowing startup.
- `PREPARED`, `ORIGINAL_MOVED`, and `RESTORE_INSTALLED`: preserve all candidates and block startup. The current inspector can classify these states, but `MainActivity` does not automatically abort, continue installation, or perform forward recovery for them.
- Orphan staged candidates or ledgers without a journal block startup and are preserved.

The three added tests for the forward/intermediate phases create persisted disk states and call a fresh inspector. They are startup-inspection tests, not true separate-process crash/relaunch tests. Do not weaken `MainActivity`'s startup gate.

## 3. Forward transaction contract and implementation status

The normal production restore orchestration and journaled forward/rollback core are implemented and exercised by the two-consecutive-restore integration test. The outstanding gate is not basic wiring; it is proof of crash consistency for the complete production transaction.

The integrated ordering is:
1. Import the selected SAF document into unique app-private staging without modifying the source.
2. Validate archive structure, manifest, schema compatibility, and SHA-256.
3. Run migration preflight and SQLite integrity/foreign-key checks using the production Room factory.
4. Create and independently validate an operation-scoped staged database with canonical UUID-derived names.
5. Pause presentation, stop database admission, drain Room operation/observation leases, and close Room before changing live database members.
6. Persist and verify `PREPARED`.
7. Execute `ORIGINAL_TO_ROLLBACK` with durable per-member intent/move ledger; fsync and verify, then persist `ORIGINAL_MOVED`.
8. Execute `STAGED_TO_LIVE` with the same durable protocol; fsync and verify, then persist `RESTORE_INSTALLED`.
9. Independently validate the installed candidate through Room.
10. Open and validate the production Room session; commit `COMMITTED` in `beforePublish` before the new session becomes observable.
11. On ordinary failure, execute journaled rollback, validate the original database/session, and persist `ROLLED_BACK` before publishing the restored session. Cancellation after the file transaction begins is handled non-cancellably for rollback.
12. Preserve rollback and failed-candidate artifacts until a separately reviewed retention/cleanup phase.

What remains unproven: process termination at each durable transition and file-operation checkpoint; actual new-process recovery of the entire restore coordinator; crash behavior around candidate Room validation and the controller's pre-publication commit; and idempotence across the complete forward/intermediate-state matrix.

## 4. Crash/restart rules

| Durable journal phase | Required startup behavior |
|---|---|
| No journal, no restore artifacts | Normal startup |
| No journal with staged/rollback/ledger artifacts | Preserve all files; block startup |
| PREPARED | Verify the original is still live and all move ledgers/artifacts are consistent; durably abort the unstarted transaction before normal startup. Any ambiguity blocks. |
| ORIGINAL_MOVED | Reconcile all relevant ledgers and inventories. Validate staged candidate before continuing install; if unavailable/invalid, restore original. Never open live candidate first. |
| RESTORE_INSTALLED | Validate installed candidate in an isolated Room instance. Commit only after validation; otherwise execute journaled rollback. |
| ROLLBACK_STARTED | Reconcile all four ledgers; continue only the next ledger-authorized rollback action. |
| FAILED_INSTALL_STAGED | Verify failed candidate is staged and original remains in rollback; restore original. |
| COMMITTED | Verify live database again before normal startup. Preserve rollback artifacts until retention cleanup is separately authorized. |
| ROLLED_BACK | Verify live original through Room before normal startup. Preserve failed candidate artifacts pending retention policy. |

At every restart boundary:
- Re-read the journal and every involved ledger from durable storage.
- Inspect all five database members (main, WAL, SHM, rollback journal, lock marker) for live, staged, and rollback names.
- Treat symlinks, non-regular files, sidecar-only ambiguity, unexpected artifacts, duplicate/mismatched ledgers, and conflicting endpoint inventories as fail-closed.
- Never infer a rename outcome from an exception. Reconcile source and destination inventories and persist the result before deciding.
- Never delete the only known-good database candidate.
- Cancellation after Room closes is not an ordinary abort. Complete the non-cancellable file callback or leave a durable state that startup recovery can prove safe.

## 5. Room session handoff requirement

`DatabaseSessionController.replaceAfterQuiescence` already exposes `beforePublish`, which runs after the candidate Room session has passed integrity, foreign-key, and schema validation but before the new session is made observable. `DatabaseSessionControllerTest` covers both ordering (`beforePublishHookRunsAfterCandidateValidationButBeforeSessionPublication`) and fail-closed behavior when the hook throws (`beforePublishFailureClosesValidatedCandidateAndLeavesControllerFailClosed`). The production restore workflow uses this existing hook to durably persist `COMMITTED` (or confirm durable `ROLLED_BACK`) before presentation resumes. Do not add a second handoff mechanism. Preserve the existing fail-closed behavior on callback cancellation, Room-open failure, validation failure, or journal-commit failure.

Do not invoke `currentSession()` from the restore callback: Room is deliberately closed there.

## 6. Required fault-injection matrix before enabling restore UI

For each durable boundary, inject process-death-equivalent interruption immediately before and after:
- PREPARED journal fsync/rename/directory fsync.
- Every member move's MOVE_INTENT persistence, atomic rename, directory fsync, MOVED persistence.
- ORIGINAL_MOVED and RESTORE_INSTALLED journal transitions.
- Candidate Room open, integrity check, foreign-key check, schema check, and close.
- ROLLBACK_STARTED and FAILED_INSTALL_STAGED journal transitions.
- Failed-candidate staging and original rollback move.
- ROLLED_BACK and COMMITTED journal transitions.
- Controller post-validation/pre-publication handoff.

For every injected interruption, recreate the inspector/controller as a new process would, run startup recovery repeatedly, and assert:
1. the selected live DB is byte-identical to either the fully validated restored candidate or the original known-good database;
2. no partial or ambiguous database is opened by Room;
3. every non-selected candidate is preserved;
4. no ledger/journal evidence is silently discarded;
5. repeated recovery is idempotent;
6. API 26 and API 35 produce identical safe outcomes.

## 7. Acceptance gates

- No user-facing restore UI until the complete transaction-level restart matrix passes and is reviewed. The internal production restore workflow is already integrated; do not expose it prematurely.
- API 26 and API 35: all existing tests plus new end-to-end restore instrumentation tests, zero failures/errors/skips.
- At least one device-level acceptance run on real Android hardware before declaring restore production-ready.
- PR #1 remains Draft/open/unmerged; `main` is untouched.


## Current evidence boundary — 2026-12-14

The added `RestoreWorkflowTest.journalCommitFailurePreventsSessionPublicationAndPreservesStagedCandidate` verifies callback ordering and that a failed journal-commit callback prevents publication while preserving the staged candidate. It is an exception-injection test, not a process-death test and not a direct `RestoreJournalStore` durability test. The existing Room helper-process test and restore-coordinator helper-process tests remain separate layers; neither alone proves the combined production workflow boundary.

The remaining end-to-end gate is therefore unchanged: use disposable isolated storage to execute the actual production restore workflow through archive validation, staging, coordinator file replacement, production Room validation, and the `beforePublish` journal commit; terminate the helper process at the COMMITTED persistence boundary; then run fresh-process startup inspection and verify the only acceptable database selection, preserved artifacts, and fail-closed behavior. The test seam must not point at the user's live database. Do not enable restore UI until this gate and the rest of the documented matrix pass.
