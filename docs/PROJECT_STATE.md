## Latest continuation — rollback process-death checkpoints and exact CI discovery (2026-12-14)

- Added two real helper-process termination tests that drive the production `RestoreTransactionCoordinator` into rollback: death immediately after the durable `ROLLBACK_STARTED` journal transition, and death after the first rollback-to-live atomic rename while its ledger entry remains `MOVE_INTENT` in `FAILED_INSTALL_STAGED`.
- A fresh `AndroidRestoreStartupInspector` then resumes the authorized rollback. The tests assert journal/ledger phase, all five database-member inventories and byte contents, preservation of the failed candidate, restoration of the original members, completion of the rollback ledger, and terminal validation callback invocation.
- Android run [#49322828759](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49322828759), branch head `6cb2464a634b342c281c0fbecb280ae42142178f): API 26 and API 35 both passed. Each instrumentation report contains **141 tests, 0 failures, 0 errors, 0 skipped**. CI discovered exactly eight process-recovery tests.
- Scope qualification: these two new rollback process-death tests use byte-array database-member fixtures and a validation callback counter. They prove process termination, durable file/ledger recovery and inspector control flow; they do **not** prove SQLite/Room validation after process death. The separate production Room restore integration and session-controller tests remain distinct evidence.
- Strengthened `.github/workflows/android.yml` to assert the exact eight process-recovery test method names, not just their total count. CI guard commit: `306067c731542839b77da5a1380135c03a2c6e2d`. A fresh Android CI run is required to validate this guard change.
- Process-death coverage now comprises six production coordinator checkpoints (four forward, two rollback) and two generic helper/service checks. Remaining gates include candidate Room-validation crash boundaries, the session controller's pre-publication commit boundary, broader journal/ledger boundary coverage, startup idempotence across all supported states, and physical-device acceptance. Restore UI remains disabled.
- Changes remain on `feature/android-app-foundation`; `main` is untouched and PR #1 remains open/unmerged.

---

## Latest continuation — production restore process-death coverage through RESTORE_INSTALLED (2026-12-14)

- Added a fourth production-coordinator process-death probe. The isolated debug helper now terminates immediately after the durable `RESTORE_INSTALLED` journal write, before independent installed-candidate Room validation begins.
- The probe verifies the completed original-to-rollback ledger, the installed candidate's live bytes, the preserved original rollback bytes, absence of the staged source after installation, the completed install ledger, and startup classification as `VALIDATE_INSTALLED_DATABASE`. The startup inspector is asserted not to open Room in this unresolved forward state.
- Together with the earlier checkpoints, real helper-process death now covers four production coordinator boundaries: first original-member atomic rename, first directory fsync, durable `ORIGINAL_MOVED` journal transition, and durable `RESTORE_INSTALLED` journal transition. The test class contains six cases total (two generic process/service checks plus these four production transaction probes).
- Android quality run [#49309000514](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49309000514), commit `92647367bfd7da480ffafa68fb497896477850f6`: API 26 and API 35 both passed. Each runner reported **199 JVM + 139 instrumentation = 338 tests**, with **0 failures, 0 errors, 0 skipped**. Each executed exactly six process-recovery cases. The CI guard now requires all six and does not weaken any prior assertions.
- This does **not** yet prove a process death during/after independent candidate Room validation or during the session controller's validated-but-unpublished `beforePublish` commit. Those remain explicit gates, along with rollback-phase crash boundaries, complete startup idempotence, and physical-device acceptance.
- The Android CI run is successful; workbook checks for this head also passed. Changes remain on `feature/android-app-foundation`; `main` is untouched and PR #1 remains open/unmerged.

---

## Latest continuation — startup-state coverage and CI guard correction (2026-12-14)

- Corrected the Android CI assertion in `.github/workflows/android.yml`: `AndroidRestoreStartupInspectorTest` now expects 18 cases, matching the three added PREPARED / ORIGINAL_MOVED / RESTORE_INSTALLED startup-state tests. No test or quality assertion was removed or weakened.
- Commit: `06cf1e631bcc35bd869d0bd9ce28e0f11bd283f3` on `feature/android-app-foundation`.
- Android quality run [#49293675812](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49293675812): API 26 and API 35 both passed. Each runner reported **199 JVM + 135 instrumentation = 334 tests**, with **0 failures, 0 errors, 0 skipped**. Each reported 18 startup-inspector tests. Workbook PR run [#49293675920](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49293675920) and push run [#49293666425](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49293666425) also passed.
- Important test boundary: the three new startup-inspector tests construct persisted on-disk journal/file layouts and invoke a fresh inspector. They verify fail-closed decisions and preservation; they are **not** separate-process kill/restart tests.
- Startup behavior remains intentionally conservative: rollback phases `ROLLBACK_STARTED` and `FAILED_INSTALL_STAGED` have ledger-aware recovery; terminal states are independently validated; unresolved forward phases `PREPARED`, `ORIGINAL_MOVED`, and `RESTORE_INSTALLED` block startup and preserve candidates rather than auto-continuing.
- Next engineering gate: implement and prove the production restore transaction process-death matrix across journal writes, move-ledger writes, atomic rename/fsync boundaries, Room validation and the session controller's pre-publication commit. The existing helper-process test covers the generic five-member move executor only. Physical-device acceptance remains outstanding; restore UI remains disabled.
- PR #1 remains open/unmerged. All changes remain on `feature/android-app-foundation`; `main` is untouched.

---

## Latest continuation — production restore integration and second-restore fix (2026-12-14)

- Implemented and exercised the application-scoped production restore workflow: SAF import, archive/preflight validation, durable operation-scoped staging, app-level mutex and Room quiescence, journaled file replacement, independent Room validation, session publication hook and terminal journal commit. No user-facing restore UI has been added.
- Added production integration coverage for two consecutive restores through the actual Room/session pipeline. It checks generation increments, workspace count, SQLite integrity, SAF stream closure, immutable input bytes, temporary import cleanup and the committed terminal journal.
- Diagnosed the previous six instrumentation failures: the terminal artifact retirer rejected the next restore's already-staged candidate while retiring the previous terminal transaction. The five session-controller failures were cascading effects of that failed restore transition, not independent controller defects.
- Fixed the boundary by passing the next canonical operation UUID into terminal retirement. Only that exact staged candidate may coexist; unsafe sidecars, missing/non-regular candidates, UUID mismatch, collision with the prior candidate, and all unrelated staged artifacts remain fail-closed. Added focused retirer and coordinator regression tests.
- Latest branch head: `13af6bf3ca98eb245994214308bd626650325f1c` on `feature/android-app-foundation`.
- Android quality run [#49278175903](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49278175903) passed on API 26 and API 35. Both downloaded XML reports were manually inspected: each has **199 JVM + 132 instrumentation = 331 tests**, with zero failures, errors or skips. The workbook workflow [#49278176024](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49278176024) also passed.
- Remaining gates: full production restore process-death/restart matrix across journal, ledger, file-move, Room-validation and before-publication boundaries; idempotent startup recovery for all states; physical-device acceptance. Restore UI remains disabled. PR #1 remains Draft/open/unmerged; `main` untouched.

---

[object Object]

## Latest continuation — journal-commit publication guard and CI verification (2026-12-14)

- Added instrumentation test `journalCommitFailurePreventsSessionPublicationAndPreservesStagedCandidate` in `RestoreWorkflowTest`. It asserts the ordering close/install → Room validation → journal commit, proves that a failed COMMITTED callback prevents session publication, and verifies the operation-scoped staged candidate remains intact for startup reconciliation.
- Scope is intentionally precise: this is a workflow-ordering/failure-injection test. It injects an exception from the workflow's commit callback; it does **not** simulate abrupt process death, does not inject a real `RestoreJournalStore` fsync fault, and does not replace the outstanding end-to-end process-death gate.
- Commit: `6dafdbfd3ba48bc9318b7d86ec5d589ffdc6db18` on `feature/android-app-foundation`.
- Android quality run [#49343765762](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49343765762): API 26 and API 35 both passed. Each runner reported **143 instrumentation tests**, **0 failures, 0 errors, 0 skipped**; the CI guard reported exactly one Room session process-death case. Workbook builder quality run [#49343749289](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49343749289) passed.
- Review reconfirmed the remaining critical gap: the helper-process Room test exercises the real `DatabaseSessionController` handoff using an isolated disposable database, while the restore coordinator process-death probes exercise durable move/journal phases using file fixtures. No existing test yet combines the production `RestoreWorkflow`, actual Room restore candidate validation, `RestoreJournalStore` COMMITTED persistence, process death, and fresh-process startup inspection in one isolated scenario.
- Next gate: create a narrowly scoped isolated test seam for the actual production restore workflow and session controller. It must redirect every database/journal/staging path to disposable test storage, run the real SAF/archive/preflight/staging and coordinator path, kill a helper process at the validated-but-unpublished COMMITTED boundary, then instantiate fresh startup recovery and assert journal phase, database identity, candidate preservation, and fail-closed behavior. Do not reuse the user's live database or weaken startup rules to make the test pass.
- PR #1 remains open/unmerged, head `6dafdbfd3ba48bc9318b7d86ec5d589ffdc6db18`; `main` is untouched.


## Next restore crash-test design decision — 2026-12-14

- Source inspection confirmed the default `RestoreWorkflow.from(context, application, documentStore)` is unsafe to reuse directly from a helper process for this test: it delegates to the app-scoped database session controller and resolves the canonical live database from the supplied context. The next test must compose the existing production collaborators through the internal workflow constructor and a test-owned session controller bound to an independently verified isolated storage context.
- The detailed harness contract is recorded in `docs/RESTORE_TRANSACTION_DESIGN.md`: create a valid production archive with a sentinel, run the real importer/preflight/stager/coordinator and Room handoff in a debug helper process, durably commit through the real `RestoreJournalStore`, kill the helper before session publication, then run a fresh production startup inspector and Room validation. The credential-protected app database hash must be checked unchanged.
- No new production behavior or restore UI was added in this step. This is deliberate: the test seam must prove storage-path isolation before it is allowed to touch any database file. Docs-only changes are excluded from the Android CI path filters; the last code-changing head `6dafdbf` already passed Android API 26/35 and Workbook quality.
- Latest docs commit: `166c74e943219f015ac6824b473a670d4483a619` on `feature/android-app-foundation`. PR #1 remains open/unmerged; `main` remains untouched.
