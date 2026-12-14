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

Status (2026-12-14): production restore orchestration and two-consecutive-restore integration are implemented and CI-verified on API 26/API 35. No user-facing restore UI is exposed. Full transaction-level process-death matrix and real-device acceptance remain release gates.
Reviewed against branch commit `13af6bf3ca98eb245994214308bd626650325f1c` (2026-12-14).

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

## 2. Confirmed missing integration

The forward `RestoreTransactionCoordinator` now exists, but end-to-end production integration is still incomplete: `MainActivity` currently wires backup export only; SAF import, preflight-to-operation staging handoff, restore mutex/quiescence orchestration, and the coordinator's `beforePublish` hook are not yet connected to a user-facing restore flow. Do not expose restore UI until that orchestration and its process-restart matrix are complete.

The startup inspector deliberately auto-recovers only the journal-authorized rollback phases `ROLLBACK_STARTED` and `FAILED_INSTALL_STAGED`. It independently validates the live database for terminal `COMMITTED` and `ROLLED_BACK` states. Other forward/intermediate phases remain fail-closed and are not auto-continued yet:
- `PREPARED` → abort only after fresh file/ledger evidence proves no move began
- `ORIGINAL_MOVED` → validate staged candidate or restore original
- `RESTORE_INSTALLED` → validate installed candidate or roll back

`MainActivity` blocks startup for unresolved decisions. Do not weaken that gate to make startup appear successful.

## 3. Forward transaction contract and implementation status

The coordinator implements the durable journaled file-swap and rollback core. The following orchestration requirements remain release gates before any UI or live replacement is enabled:

All steps run under one application-level restore mutex. No UI, repository, or other consumer may access the database while the transition is active.

1. Import the selected SAF document into a unique app-private directory. Never modify the source document.
2. Validate archive structure, manifest, schema compatibility, and SHA-256.
3. Run preflight migration and SQLite integrity/foreign-key checks using the production Room factory. Keep the validated preflight file alive until the operation-scoped staged database has been prepared and revalidated.
4. Allocate a UUID operation ID. The journal requires exact names:
   - live: `med-cabine.db`
   - staged: `med-cabine-restore-<operationId>.db`
   - rollback: `med-cabine-rollback-<operationId>.db`
   The current preflight validator emits a different `med-cabine-restore-preflight-<uuid>.db` name. A dedicated, checked handoff to the journal-scoped staged name is required; do not silently rename an open Room database or copy sidecars inconsistently.
5. Pause presentation, stop database admission, and drain all operation/observation leases. Confirm Room is closed before touching any live database member.
6. Persist `PREPARED` and reread the exact record.
7. Execute `ORIGINAL_TO_ROLLBACK` using its durable ledger. Fsync the database directory and reread/verify the ledger; then persist `ORIGINAL_MOVED`.
8. Execute `STAGED_TO_LIVE` using its durable ledger. Fsync and verify all members; then persist `RESTORE_INSTALLED`.
9. Before publishing a new session, independently open the installed candidate through the production Room factory and validate integrity, foreign keys, and schema version. Close that validation Room instance.
10. If candidate validation succeeds, perform the controller's validated Room handoff. Persist `COMMITTED` only after the controller has validated the newly opened production session and before presentation/repositories are resumed.
11. If candidate validation fails, persist `ROLLBACK_STARTED`, stage the failed installed candidate using `FAILED_INSTALL_TO_STAGING`, persist `FAILED_INSTALL_STAGED`, restore the original with `ROLLBACK_TO_LIVE`, verify the original through the production Room factory, then persist `ROLLED_BACK`. Return the application to service only after the original Room session has been validated.
12. Keep rollback and failed-candidate artifacts until a separately specified, verified retention/cleanup phase. No cleanup is part of the initial restore transaction.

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

`DatabaseSessionController.replaceAfterQuiescence` already exposes `beforePublish`, which runs after the candidate Room session has passed integrity, foreign-key, and schema validation but before the new session is made observable. `DatabaseSessionControllerTest` covers both ordering (`beforePublishHookRunsAfterCandidateValidationButBeforeSessionPublication`) and fail-closed behavior when the hook throws (`beforePublishFailureClosesValidatedCandidateAndLeavesControllerFailClosed`). The restore coordinator must use this existing hook to durably persist `COMMITTED` (or `ROLLED_BACK`) before presentation resumes. Do not add a second handoff mechanism. Preserve the existing fail-closed behavior on callback cancellation, Room-open failure, validation failure, or journal-commit failure.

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

- No restore UI or live replacement wiring until SAF import/staging, application mutex and quiescence, session-controller handoff, and the complete transaction-level restart matrix are integrated and pass.
- API 26 and API 35: all existing tests plus new end-to-end restore instrumentation tests, zero failures/errors/skips.
- At least one device-level acceptance run on real Android hardware before declaring restore production-ready.
- PR #1 remains Draft/open/unmerged; `main` is untouched.
