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