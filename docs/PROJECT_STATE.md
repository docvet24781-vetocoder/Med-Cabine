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


## Production restore workflow process-death boundary coverage — 2026-12-14

- Added a debug-only operation-scoped context, `IsolatedRestoreProbeContext`, that redirects Room databases, restore journals, move ledgers, preflight/staged DBs, import staging, archive input and checkpoint markers beneath one unique app-private test root. The instrumentation test asserts that the isolated Room path differs from the real application DB path and that both database and no-backup staging paths remain under the unique root. It hashes the real application DB plus SQLite sidecars before/after to prove they remain byte-for-byte unchanged.
- Added `ProductionRestoreWorkflowProcessDeathTest` with two real helper-process termination cases. Both create a valid backup through production `BackupArchiveService` + `RoomOwnedSqliteSnapshotter`, then execute production `SafBackupImporter`, `BackupRestoreValidator`, `ValidatedRestoreDatabaseStager`, `RestoreTransactionCoordinator`, `DatabaseSessionController`, `RestoreJournalStore`, and `AndroidRestoreStartupInspector` against isolated storage.
- Boundary A: terminate after production Room candidate validation but before the journal COMMITTED write. The durable journal remains `RESTORE_INSTALLED`; startup classifies it as `VALIDATE_INSTALLED_DATABASE`, performs no startup Room open, and retains both the installed candidate and original rollback database. This is a non-terminal action and the existing `MainActivity` gate blocks startup.
- Boundary B: terminate after the actual durable `COMMITTED` journal write but before the session controller publishes the new session. Fresh startup inspection independently validates the live database, classifies `FINALIZE_COMMITTED_RESTORE`, and the restored workspace data survives an independent Room reopen. The original rollback file remains preserved.
- The only substituted boundary is a read-only file-backed implementation of the archive input interface and the test-owned session-controller/context wiring required to avoid the real application database. The archive, import, migration/preflight, staging, file move protocol, Room validation, journal persistence, and startup inspector are production implementations. The helper process refuses to kill the instrumentation PID and is configured `START_NOT_STICKY` to avoid replay after process death.
- CI run [#49351761078](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49351761078) passed on API 26 and API 35. Each environment: **199 JVM tests** and **145 Android instrumentation tests**, all with 0 failures, 0 errors and 0 skipped. CI discovered exactly **2 production restore workflow process-death cases** plus the existing **1 Room session process-death case**; both new boundary tests were required by exact-name guard.
- This closes the previously outstanding process-death gap at the Room-validation/COMMITTED boundary. It does not certify every possible storage fault, device/OEM behavior, upgrade/migration scenario, or release acceptance. Keep restore UI/release enablement gated on the remaining documented matrix and device acceptance. Existing transaction move/rollback process-death probes still cover their separate ledger/file-move boundaries.
- Code head validated: `c3823fa7d367cbb4250443fdfa35d04e89a33448`. PR #1 remains open/Draft and unmerged; `main` is untouched.


## Latest restore workflow factory alignment and verification — 2026-12-14

- Refactored `RestoreWorkflow.from` so the production application entry point delegates to one shared factory. The factory constructs the production SAF importer, restore validator, staged-database builder, transaction coordinator, and the real `commitAfterSessionValidation` callback. The production-workflow helper-process test now uses this same factory rather than manually reassembling those collaborators.
- The helper still injects only the isolated test-owned session-replacement adapter and file-backed read-only archive input. It does not exercise the app's presentation lifecycle host/collector quiescence; that integration remains a separate acceptance gate. The isolated context and unchanged real-app database/sidecar hash safeguards remain in place.
- The three production restore workflow process-death cases now cover: crash after candidate Room validation but before COMMITTED; crash during Room-backed rollback move; and crash after durable COMMITTED but before session publication. CI's exact-name guard detected all three.
- Android quality run [#49379607700](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/49379607700), head `af8b6f0de3cfff6a194737dea0b12188521b93f4`, passed on API 26 and API 35. Both downloaded XML artifacts were manually opened and parsed: each contains **199 JVM + 146 Android instrumentation = 345 tests**, with **0 failures, 0 errors and 0 skipped**. Each instrumentation report includes 18 startup-inspector cases, 8 move-process-recovery cases, 1 Room session process-death case, 3 production restore workflow process-death cases, and 15 DatabaseSessionController cases.
- This validates the shared production workflow composition and these three process-death boundaries only. It does not close the complete restore fault matrix, presentation lifecycle integration, physical-device acceptance, or all OEM/filesystem behaviors. Keep restore UI disabled and PR #1 Draft/open/unmerged; `main` remains untouched.


## User acceptance continuation — current verified checkpoint (2026-12-19)

- Current branch head at this checkpoint: `04fe7f5b6e9bad8f36c0c5940df76cb23acfc72f` (`Add confirmed backup restore entry point to workspace UI`). PR #1 remains OPEN/DRAFT/unmerged; base is `main`; do not merge or modify `main` without explicit approval.
- Android Quality run [#50538345942](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/50538345942) completed successfully on API 26 and API 35. Both jobs passed unit tests, backup codec checks, Debug APK assembly, instrumentation compilation/execution, report validation and artifact upload.
- Downloaded and inspected both report ZIPs: API 26 artifact `17330089038` and API 35 artifact `17330047414`. Each Android instrumentation XML reports **178 tests, 0 failures, 0 errors, 0 skipped**; each JVM report set contains **199 tests, 0 failures, 0 errors, 0 skipped**. The reports include SaleRepositoryTest (10), SaleDraftPersistenceTest (1), restore workflow/process-death tests, snapshotter tests and the workspace/localization UI resource tests.
- This is CI evidence only. It does not replace real-device testing of camera permission/retry, barcode/QR under real lighting, app Back behavior, restore selection/confirmation and actual restore/restart on a phone.
- The restore workflow now has a workspace overview entry point, document selection and explicit confirmation dialog. The restore execution is application-scoped rather than Activity-scoped. The current UI still needs device acceptance, and restore must not be described as proven on the user's phone.
- Launcher icon audit: `AndroidManifest.xml` currently has no `android:icon` or `android:roundIcon` reference, so the approved visual identity is not yet installed. User-approved direction: centered bold green **V**, sparse veterinary silhouettes (cow/dog/chicken), stethoscope detail, green/cream interface palette, and a **RED ECG trace** above the V (not green); keep the composition clean and legible at launcher size. This requirement is approved for implementation, but no icon asset has been committed at this checkpoint.
- User explicitly does not want an APK download/test request until all agreed corrections and suggestions have been implemented and reviewed. Preserve the existing installation/data; never instruct uninstall or replacement until package/signature/version compatibility and a safe migration/backup path are verified.

### Remaining user-acceptance backlog — do not silently drop

1. **All-operation traceability:** verify details/properties, edit, safe delete/void and audit trail for purchases, sales, expenses, income, transfers and payments; ensure deleted/voided records remain traceable and workspace-scoped. Current CI coverage of repositories is not proof that every screen exposes these actions.
2. **Purchase and sales parity:** verify multi-line editing, durable drafts, barcode/QR lookup, exact totals, stock posting/compensation, replay protection and history/details. Sale repository/draft tests pass; complete screen-level acceptance and real scanner operation remain open.
3. **Inventory correctness:** verify purchase stock-in, sale stock-out, manual adjustment, no negative stock, idempotent posting and movement history across workspace boundaries. Distinguish purchase posting from merely recording a supplier payment.
4. **Payments:** keep fully paid purchases visible with Paid status; verify partial-payment confirmation, FIFO multi-payment allocation, filters, remaining-balance presentation and details.
5. **Financial operations and dashboard:** expenses must display as negative/red, payments/paid states green and outstanding balances red/bold; verify income, expenses and transfers are separately represented and transfer pairs are not double-counted.
6. **History and properties:** operation cards must expose usable details, supplier/customer/counterparty context and search; verify edit/delete/void flows and audit evidence, not just repository filtering.
7. **Navigation and layout:** fixed-position Back control; Android system Back must not unexpectedly exit the app; reduce oversized fields/text/cards and avoid unnecessary scrolling; confirm RTL/LTR alignment in Arabic/French/English.
8. **Language and charts:** add/verify an in-app language selector independent of the phone setting; verify live language/direction changes. Provide selectable chart types (at least bar and pie) and test empty/small datasets.
9. **Scanner on real hardware:** camera permission grant/deny/retry, lifecycle close/reopen, EAN/UPC/Code128 and QR, manual fallback, duplicate handling, and real lighting. CI mapper tests are not hardware acceptance.
10. **Backup/restore on a device:** verify export, invalid archive rejection, restore confirmation, successful replacement, rollback and restart recovery without risking the current user database. Keep the old installation and its data protected.
11. **Launcher identity:** implement the approved V veterinary icon with a RED ECG trace, adaptive/round/legacy resources as appropriate, manifest references and a small-size legibility check. Do not substitute an unapproved green ECG variant.
12. **Safe update path:** verify the installed APK and candidate APK package ID, signing certificate and monotonically increasing versionCode before any update instruction. Debug artifacts from separate CI runs must not be assumed update-compatible.

- Work sequence: inspect the actual current source and existing test evidence; fix the highest-risk functional gaps without weakening tests; add focused repository/UI tests; run API 26/35 CI and inspect XML artifacts; only after the complete implementation/review phase request one consolidated manual phone-acceptance pass. No APK is being requested now.



## Continuation checkpoint — 2026-12-19 (payments, history, branding)

- CI run [#50540855322](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/50540855322) for commit `52d3db042279c51472fed4a5a9ab5f322be4591e` completed successfully on API 26 and API 35. Both jobs passed unit tests, backup codec verification, Debug APK assembly, instrumentation compilation/execution, report validation and artifact upload. Artifacts were produced for both API levels.
- Payment screen now queries the full non-voided purchase balance history instead of only open balances. Fully paid purchases remain visible; filters are available for all / unpaid / paid; settled rows show a localized paid status and no payment action. A repository instrumentation assertion now checks a fully settled purchase remains in the full balance history with zero outstanding balance. These changes are in the current branch history before the next CI checkpoint.
- Operation history now provides a localized Details dialog for each row, showing reference ID, occurrence date, record date, amount, active/voided audit status, supplier, transfer counterparty and note where present. Cards show expenses and payments as negative/red, income and incoming transfers as positive/green, and outgoing transfers as negative/red. The dialog and signed amount presentation are implemented in English, French and Arabic resources.
- Approved launcher identity is now implemented as native Android adaptive icon resources: deep green background, cream V and paw mark, red ECG trace. Manifest now references both `android:icon` and `android:roundIcon`. This is a simplified vector adaptation of the user's approved concept to remain legible at launcher size; it is not the original generated raster preview.
- Latest changes after run #50540855322 include history Details dialog, audit status/signed amounts, and launcher icon resources. They still require a fresh CI run at the latest branch head; do not claim these latest changes have passed CI until that run completes.
- User's explicit release constraint remains: no APK download/request yet. Complete implementation and review first, then one consolidated manual phone-acceptance round. Protect the existing app installation and local data; verify package ID, signing certificate and versionCode before any update guidance.


## Sale ledger concurrency and cancellation replay — verified checkpoint (2026-12-20)

- Current branch head: `36f843620d3e29fd8e35c09a0d928aca0c019a5d`. PR #1 remains OPEN/DRAFT/unmerged, based on `main`; `main` was not modified.
- Android Quality run [#50646854464](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/50646854464) completed successfully on API 26 and API 35. Downloaded and manually parsed both report ZIPs: each contains **221 Android instrumentation tests and 199 JVM tests**, with **0 failures, 0 errors and 0 skipped**.
- Both API reports include `SaleRepositoryConcurrencyTest` **8/8** and the new `repeatedCancellationAfterRepositoryRecreationDoesNotPostAnotherReversal` case. `SaleRepositoryTest` remains **24/24** on both APIs.
- The new case cancels a sale, recreates the repository with a fresh operation gate, repeats cancellation, and verifies the original sale remains voided, stock returns to its opening balance, exactly one SALE_REVERSAL exists, and every movement preserves before + delta = after.
- Workbook PR run [#50646854495](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/50646854495) and push run [#50646850547](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/50646850547) also completed successfully.
- This closes the CI gate for cancellation replay after repository recreation. It does not replace real-device sale-screen acceptance, scanner hardware testing, or full purchase/sale UI parity verification. No APK download or installation was requested.
- Next engineering focus: continue the highest-risk sale/stock audit and verify operation-history details and edit/cancel behavior at screen level; preserve durable drafts and request idempotency. Keep the consolidated manual phone-acceptance pass until implementation and review are complete.

## Sale screen end-to-end UI test — validation pending (2026-12-20)

- Added `SaleScreenComposeTest.userCanCreateInspectAndCancelSaleWithoutLosingStockAudit` in `android-app/app/src/androidTest/java/com/medcabine/app/ui/SaleScreenComposeTest.kt`.
- The test drives the actual Compose sale screen with an in-memory Room database and real CatalogueRepository/SaleRepository. It searches and adds a product, enters unit price and customer, confirms a sale, checks the recorded amount and stock decrease, opens sale details, confirms cancellation, then checks the voided audit record, restored stock and exactly one SALE_REVERSAL movement.
- Test commit: `f178c2ca10c84f16c407be18fecc383f239a793f`; minor-unit expected amount was corrected in follow-up commit `ac3a352c074853bde82bbd656a6114755e4ffaab` before accepting test results.
- API 26/API 35 Android quality run [#50649663972](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/50649663972) is still running the JVM unit-test step at the time of this update. Do not claim the new UI test passed until instrumentation runs and its XML reports are inspected on both APIs.
- The intermediate run for the earlier test commit was cancelled during SDK-license setup when the newer commit superseded it; its missing test reports are not evidence of a source/test assertion failure.
- Previous checkpoint remains valid for the earlier commit: Android run #50646854464 had 221 instrumentation + 199 JVM tests per API, all green. The new Compose UI test is additional coverage and is not yet counted in that verified total.


## Latest engineering checkpoint — 2027-01-02 (operation timestamp validation)

- Current branch head: `3f28e9e22f0a9f59ef4da455206d3a79fe6349d1` on `feature/android-app-foundation`. PR #1 remains OPEN/DRAFT/unmerged, based on `main`; `main` was not modified.
- Android Quality run [#53251104249](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53251104249) passed on API 26 and API 35. Both jobs completed Unit tests, Debug APK assembly, instrumentation compilation/execution, XML validation and artifact upload.
- Downloaded and parsed both Android instrumentation report ZIPs: API 26 artifact `18446834133`, API 35 artifact `18445794390`. Each report bundle contains **1,571 test cases**, with **0 failures, 0 errors and 0 skipped**. Both include all four `OperationTimestampValidationTest` cases.
- Hardened operation-date validation: purchase, sale, transfer, expense and income creation reject zero/negative timestamps before writes. The sale check is at the `recordSale` commit boundary, not the draft-save path. Added four focused Room instrumentation tests that exercise zero and negative timestamps across these categories and assert no operation writes / no stock mutation / no transfer-side writes. Existing payment and operation-update paths already enforce positive dates.
- The immediately preceding attempt [#53250785022](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53250785022) failed because the sale timestamp check was initially inserted into `saveSaleDraft` where `occurredAt` does not exist. The compiler logs identified the placement error; it was corrected and the fresh current-head run above passed both APIs.
- CI produced Debug APK artifacts for both API levels, but they are validation artifacts only. Do not send/download/install an APK without the user's explicit approval.
- This checkpoint verifies CI, not final product acceptance. Remaining user-acceptance backlog below remains open: all-operation screen-level edit/delete/audit parity; purchase/sale screen parity; inventory UI flows; FIFO/partial-payment UX; dashboard colors/transfer totals; history details/actions; navigation/layout; language selector/chart types; real-device scanner/camera; safe backup/restore on a device; launcher icon/device legibility; and safe update/signature/version compatibility.
- Continue by auditing highest-risk user-facing acceptance gaps against actual current source; add tests only when they close a real uncovered requirement. Do not create a large new test count merely to increase totals. Keep restore UI blocked until the complete recovery matrix and device acceptance are satisfied. Do not merge PR or modify `main` without explicit approval.


## Latest verified CI and source audit — 2027-01-02 (run 53252478392)

- The docs-triggered Android Quality run [#53252478392](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53252478392) completed successfully on API 26 and API 35. Both jobs passed JVM tests, backup codec verification, Debug APK assembly, instrumentation compilation/execution, XML report validation and artifact upload.
- Downloaded and parsed the exact report artifacts for this run: API 26 artifact `18446489612`, API 35 artifact `18447890872`. Each report bundle contains **1,244 Android instrumentation cases + 327 JVM unit cases = 1,571 total**, with **0 failures, 0 errors and 0 skipped**. Both reports contain all four `OperationTimestampValidationTest` cases.
- Run head: `57a77f740591a452dd7d6619050ccecf8d68db69` on `feature/android-app-foundation`. This is a validation-only/docs checkpoint; no feature code was changed by this checkpoint.
- Focused source audit found a real operation-history parity gap:
  - `SaleRepository.updateSale` already implements an audited replacement flow at repository level, reversing original stock effects and posting a replacement while preserving the original operation.
  - That sale-correction path is not exposed from `OperationHistoryScreen` / `OperationHistoryViewModel`; history currently offers cancellation, not sale editing.
  - Purchase history has no equivalent audited replacement/edit workflow. `OperationRepository.voidPurchase` intentionally blocks cancellation while active payment allocations remain, and also refuses reversal if current stock cannot safely cover the receipt reversal.
  - Therefore do not expose a generic direct edit for purchase/sale. The next implementation must provide a guided, auditable correction workflow, including linked-payment handling and stock reconciliation, with repository-level atomicity and rollback tests before UI wiring.
- Dashboard source audit reconfirmed that the six-month visualization is currently bar-only. Transfer-in/out metrics are displayed separately, while the chart series cover income, purchases, expenses, payments and sales. A selectable line-chart alternative remains outstanding; avoid a pie chart that could imply mutually exclusive accounting categories or double-count payment/purchase totals.
- PR #1 remains OPEN/DRAFT/unmerged; `main` remains untouched. CI APK artifacts are validation outputs only. No APK download, installation or release is authorized.
- Next work: design and test the purchase/sale correction transaction boundaries first; then wire safe sale correction into history and implement purchase correction only after allocation reversal semantics are proven. Follow with selectable bar/line dashboard charts and focused UI tests. Keep restore UI blocked until full fault-injection, lifecycle and physical-device acceptance pass.


## Follow-up verification — 2027-01-02 (workbook builder)

- The documentation checkpoint commit `b236eac43b9f85588746d036444c781832f47303` triggered Workbook builder quality run [#53254471125](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53254471125). Its single job completed successfully, including dependency installation and `python -m unittest -v`.
- This is a separate workbook-builder validation, not an Android instrumentation run; it is not added to the Android test totals.
- Additional source review confirms the existing sale correction repository method validates the original sale snapshot, verifies each stock movement and absence of prior reversals, checks available stock after restoration, and performs reversal + replacement inside one Room writer transaction. The missing part is the operation-history UI/ViewModel integration and focused end-to-end tests for correction from that screen.
- Purchase correction remains more complex: `voidPurchase` refuses while active payment allocations exist and validates that the stock ledger exactly matches purchase lines and can be reversed without producing negative stock. A safe guided correction must first settle/reverse linked payments, then reverse the purchase, and finally post a replacement; no direct purchase-line mutation is acceptable.
- Dashboard implementation currently calls a single `FinancialBarChart` composable. Chart-type selection is still a genuine UI gap; implement at least bar/line modes with shared, explicitly labeled series and empty/zero-data handling.


## Sale correction timestamp boundary — 2027-01-02

- Source audit found that `SaleRepository.updateSale` did not validate `occurredAt` even though sale creation and the other financial correction methods reject zero/negative timestamps.
- Added the same positive-timestamp invariant at the sale-correction repository boundary.
- Added an instrumentation regression test that attempts both zero and negative dates and verifies the original sale remains active, stock balances do not change, and no reversal/replacement rows are written.
- Source commit: `d19a3ef0a1c08cde779fd0ad049bcd945dc10136`; test commit: `f93d1555c38b0ba51c27c70c98fc80f28a589ac3`.
- The earlier docs-triggered Android run `53254797761` was cancelled during report verification after subsequent branch updates; it is not a pass and its partial results are not counted. A fresh full Android run on the current head is required.
- No history UI edit button was added: a guided line editor and ViewModel flow still need design and UI tests. Purchase corrections remain blocked until linked-payment and stock reversal semantics are implemented atomically.


## Multi-partial-payment purchase cancellation guard — verified (2027-01-02)

- Added instrumentation regression `purchaseCancellationIsBlockedAcrossMultipleActivePartialPaymentsWithoutMutation` to `OperationRepositoryTest`.
- The test creates a purchase for 1,000 minor units, records two active partial payments (200 + 300), then attempts purchase cancellation. It asserts cancellation is rejected; the purchase and both payment operations remain active; exactly two allocations totaling 500 remain; stock remains at 2,000 milli-units; and no purchase-reversal movement is written.
- Test commit: `7e088bdbc30453354c601269f9144db3d592504c`.
- Android Quality PR run [#53261384508](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53261384508) completed successfully on API 26 and API 35. Both exact XML artifact bundles were downloaded and parsed: API 26 artifact `18450683918`, API 35 artifact `18450922348`. Each contains **1,573 test cases**, **0 failures, 0 errors, 0 skipped**. The new multi-partial-payment cancellation test is present and passed in both reports.
- Workbook builder run [#53261384516](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53261384516) also passed `python -m unittest -v`.
- PR #1 remains OPEN/DRAFT/unmerged at head `7e088bdbc30453354c601269f9144db3d592504c`; `main` remains untouched. The APK artifacts are CI validation outputs only and are not approved for user download or installation.
- This closes the specific repository regression for cancellation blocked by multiple active partial allocations. It does not implement purchase correction or resolve allocations automatically; a safe guided purchase correction still needs explicit allocation reversal/reassignment semantics and atomic stock reconciliation.
- Next source-review target: expose the already-audited sale replacement flow through Operation History and its ViewModel, with a focused Compose acceptance test. Keep purchase correction separate until its linked-payment transaction semantics are proven. Then implement selectable dashboard chart modes (bar/line) and test localized labels, empty data and series consistency.


## Sale history correction entry — compile failure diagnosis and fix (2027-01-02)

- Added a guided entry from Operation History to the existing audited sale-correction editor. The history callback carries the exact sale operation ID; the app opens that sale's details in SaleScreen and loads its existing lines into the correction flow. Returning with Android Back or the in-app Back control restores Operation History rather than exiting the workspace.
- Added requestedHistorySaleOpensDetailsAndEntersExistingCorrectionFlow to verify the requested sale is loaded for editing without mutating the original operation or stock before confirmation. Existing userCanEditSaleAndKeepOriginalAuditAndCorrectStock covers the confirmed replacement path and audit/stock reconciliation.
- Initial Android PR run #53267734823 failed on both API 26 and API 35 at :app:compileDebugAndroidTestKotlin; unit tests and Debug APK assembly had passed. The exact compiler diagnostic was a direct call to suspend StockMovementDao.getBalance at SaleScreenComposeTest.kt:337 outside a coroutine. Instrumentation did not run and no Android test totals are claimed from that attempt.
- Fixed the assertion by wrapping the suspend DAO read in runBlocking. Fix commit: ccbdd42d00f27cbdd3d004959a4aeb331c523c4f.
- Fresh Android Quality PR run #53268563815 was queued on the corrected head. It must complete both API jobs and its XML reports must be inspected before the sale-history entry is marked verified.
- Workbook builder PR run #53268563816 passed python -m unittest -v.
- Source navigation review confirms both the app-level Android BackHandler and SaleScreen's BackHandler return to history when editing was launched from history; the existing sale correction transaction remains atomic and auditable. PR #1 remains OPEN/DRAFT/unmerged; main remains untouched. No APK download or installation is authorized.


## Sale correction from operation history — verified on API 26/35 (2027-01-02)

- Corrected the Compose acceptance test for the sale-edit action inside the Operation History details dialog. The action row is outside the dialog's scrollable content, so calling `performScrollTo()` was invalid; the test now asserts the action is displayed and clicks it directly. The unit-price and line-total assertions remain existence checks because those values are rendered within a different semantic layout.
- The preceding attempt to fix this test was incomplete: commit `0bc91b5d2df4852efc27d8310ec837829148c4df` removed invalid scrolling from the amount assertions but left it on the edit action. Run [#53271813240](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53271813240) therefore failed on both API levels with the same Compose error: the edit action node had no parent layout with a Scroll semantics action. This was a test interaction error, not a repository or sale-correction transaction failure.
- Complete test fix commit: `7668c9cd867d93fee12b6aa9ad62924b9293c3c0`.
- Android Quality PR run [#53274204967](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53274204967) completed successfully on API 26 and API 35. Downloaded and parsed the exact report bundles: API 26 artifact `18457035260`, API 35 artifact `18455519752`. Each report contains **1,247 Android instrumentation tests + 327 JVM unit tests = 1,574 tests**, with **0 failures, 0 errors and 0 skipped**.
- Both targeted tests are present and passed in each API report: `purchaseAndSaleDetailsShowEveryItemQuantityAndPrice` and `requestedHistorySaleOpensDetailsAndEntersExistingCorrectionFlow`. Both API jobs completed all 19 workflow steps successfully.
- The history-to-sale correction entry is now CI-verified. The existing audited replacement transaction remains the mechanism; original sale audit is retained and stock reconciliation occurs through the repository transaction. This does not implement purchase correction, whose linked-payment reversal/reassignment semantics remain unresolved and must not be bypassed.
- Current validated code head: `7668c9cd867d93fee12b6aa9ad62924b9293c3c0`. This checkpoint is verified by run #53274204967; docs update follows as a separate commit. PR #1 remains OPEN/DRAFT/unmerged; `main` remains untouched. APK artifacts are CI-only and are not authorized for user download or installation.
- Next engineering step: update this durable checkpoint, then continue the dashboard chart-mode audit/implementation (bar and line) with matching localized labels, stable series semantics, empty/zero-data handling and focused UI tests. Keep restore UI gated on real-device acceptance and the remaining documented restore matrix.


## Operation-history void confirmation race — fixed and verified (2027-01-02)

- The previous docs-triggered Android run [#53276146094](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53276146094) exposed one API 26 instrumentation failure while API 35 passed. The failing case was `userMustConfirmVoidingAndVoidedOperationRemainsInHistory`; the LazyColumn was queried before the repository-backed history Flow had emitted the seeded operation. The failure was a Compose test synchronization race, not a purchase-void transaction failure.
- Updated the test to wait until `observeHistory(...).first()` contains the exact seeded operation ID, then wait for Compose idle before scrolling to the row. Fix commit: `aedacbf4861847f420d88a046115e30804c1cf09`.
- Android Quality PR run [#53277904772](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53277904772) completed all 19 steps successfully on API 26 and API 35. Downloaded and parsed the exact report bundles: API 26 artifact `18458167987`; API 35 artifact `18458136021`. Each contains **1,247 Android instrumentation tests + 327 JVM unit tests = 1,574 tests**, with **0 failures, 0 errors and 0 skipped**. The previously failing void-confirmation/history-retention test is present and passed on both APIs.
- Workbook Builder run [#53277904766](https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/53277904766) also completed successfully, including `python -m unittest -v`.
- This closes the specific test synchronization failure. It does not claim the full app is complete or replace real-device acceptance. PR #1 remains OPEN/DRAFT/unmerged; `main` remains untouched. CI APK artifacts are validation outputs only; no APK download or installation is authorized.
- Next: continue source audit of the next highest-priority acceptance gap, beginning with dashboard chart-mode selection (bar/line), while preserving accounting semantics, localization, empty/zero-data behavior and regression coverage. Do not start a new feature until this verified checkpoint is recorded.
