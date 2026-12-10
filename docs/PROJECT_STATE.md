# Med-Cabine — Canonical Project State

> **This is the single source of truth for project continuity across ChatGPT conversations.**
> Read this file first before making changes. Update it at the end of every meaningful work session.

Last verified: 2026-12-10  
Repository: https://github.com/docvet24781-vetocoder/Med-Cabine  
Active development branch: `feature/android-app-foundation`  
Pull request: #1 — https://github.com/docvet24781-vetocoder/Med-Cabine/pull/1  
Latest verified feature-branch code commit: `11b53f2e03529c6d6631c27d8dc22527e67ff792` (corrected v4→v5 migration-test fixture); continuity documents were then updated in commits `b08220467bd0401359d3dcd786036e8e1465dae6` and `bb3533d6241f630cb015d5919585c16f964a7e8e`.
Latest Android validation runs #170 (push) and #171 (PR) both completed successfully: unit tests PASS, debug APK assembly PASS, instrumentation Kotlin compilation PASS, emulator-backed `connectedDebugAndroidTest` PASS, and report artifact upload PASS. Run #170 XML report independently inspected: 11 tests, 0 failures, 0 errors, 0 skipped (ProductCodeRepositoryTest 8/8; MedCabineMigrationTest 2/2; ProductCodeMigrationTest 1/1). Evidence: https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48488771486 and https://github.com/docvet24781-vetocoder/Med-Cabine/actions/runs/48488776972. Artifact `android-instrumentation-reports` for Run #170 confirms the 100% success rate.
Root cause of previous Run #166/#167 failure was the hand-built schema-v4 test fixture omitting existing v4 tables, notably `price_history`; it did not represent a valid v4 database. Corrected `ProductCodeMigrationTest.kt` by creating the complete v4 operations, payment_allocations, purchase_lines and price_history schema/indexes, seeding a purchase and price-history row, and asserting history survives migration. Production `MIGRATION_4_5` was not changed. The corrected migration/repository instrumentation suite is now verified green.
Next implementation stage: add CameraX/ML Kit barcode/QR scanning with runtime camera permission requested only when the user opens scan, local/offline product-code lookup, explicit unknown-code handling and manual-entry fallback. First inspect current Gradle dependency versions, app navigation and repository APIs before implementation. Do not claim scanner integration until built and tested.
## 1. Product mission

Med-Cabine is a native Android app for tracking purchases, expenses, payments and other transactions across multiple independent workspaces. A workspace can represent a shop, personal expenses, a clinic or another activity.

The app must be practical for frequent phone use, fast, clear, reliable and visually polished. Quality and data integrity take priority over speed of delivery.

## 2. Non-negotiable product decisions

- Android-first. Do not block the first release on PC, a second phone, cloud hosting or synchronization.
- Offline-first local Room/SQLite database.
- No sign-in, people directory, contact records or unnecessary personal profiles.
- Each workspace is an isolated account/file-like area. Data must never leak between workspaces.
- First launch is completely empty. No sample records, demo products, HMiDAT data or imported workbook data.
- No artificial 10,000-row cap. Use pagination and indexes; real capacity is bounded by device storage and performance.
- The Android app is a redesign for phone UX, not a literal Excel clone.
- The repository is public: never commit private workbooks, personal financial data, exports or backups.
- Do not edit or merge `main` directly. Work on the feature branch and PR. Do not merge without explicit user approval.
- Do not claim a feature is complete because it compiles. Require relevant tests and, where applicable, device validation.

## 3. Core business rules

- Catalogue is the master list of products, scoped to a workspace.
- A purchase contains one or more product lines.
- On purchase, preserve the exact entered unit price in immutable price history.
- The catalogue's suggested/latest purchase price changes only after a purchase is successfully committed.
- On future purchases, suggest the latest known price, but allow the user to edit it.
- Operation date defaults to the phone's current date/time at entry; occurrence time and creation time are stored separately.
- Versement/payment is a separate operation allocated against an existing purchase. It must not be counted as a second purchase or expense.
- Do not allow allocations to exceed the remaining purchase balance.
- Store money as integer minor units; avoid binary floating-point for financial amounts.
- Store quantities in thousandths to avoid floating-point drift.

## 4. Current architecture and implemented foundation

- Native Android: Kotlin, Jetpack Compose, Material 3.
- Local persistence: Room / SQLite with explicit migrations.
- Independent workspaces and workspace-scoped product catalogue.
- Product price history.
- Operation models for PURCHASE, EXPENSE, PAYMENT, INCOME and TRANSFER.
- Purchase header and multi-line purchase records.
- Payment allocations against purchases.
- Bounded/indexed operation queries.
- Exact money/quantity calculation helpers and unit tests.
- Product Barcode/QR data foundation:
  - Room entity/table: `product_codes`.
  - Multiple codes can belong to one product.
  - Unique code value per workspace.
  - DAO lookup and assignment validation.
  - Offline repository lookup and add/remove operations.
  - Supported format identifiers include EAN-8, EAN-13, UPC-A/E, Code 128/39, ITF, Codabar, QR Code, Data Matrix, PDF417, Aztec and UNKNOWN.
  - Room database schema is version 5; migration 3→4 creates product-code table and indexes, and migration 4→5 adds a composite `(workspaceId, id)` product key plus a composite product-code FK so SQLite itself rejects cross-workspace links. The production `MainActivity` database builder registers all migrations through 4→5.
  - Shared ProductCodePolicy validates code values and supported format identifiers; focused JVM tests have been added.
  - Android instrumentation tests cover multiple codes per product, duplicate rejection per workspace, same code across workspaces, workspace validation, scoped deletion and direct database-level rejection of cross-workspace links.
  - Added a dedicated v4→v5 fixture with a pre-existing product code to verify row preservation, foreign-key integrity and rejection of a cross-workspace association after migration. This test is committed but awaiting CI execution.
  - **Not yet implemented:** camera scanning, scan-result routing, purchase-form integration and real-device scanner validation.

## 5. Build and CI baseline

- JDK 17.
- Android Gradle Plugin 9 built-in Kotlin support; avoid adding a redundant Kotlin Android plugin.
- Android compile SDK is configured to API 37.1 because the resolved AndroidX Compose/Core dependencies require it.
- targetSdk remains 36; minSdk 26.
- GitHub Actions workflow: `.github/workflows/android.yml`.
- Latest verified baseline Run #109 (commit `fdebd64...`): unit tests PASS and debug APK assembly PASS; includes ProductCodePolicy tests.
- Run #113 failed because the hosted Android emulator did not boot / was not discoverable (`emulator-5554 not found`), before `connectedDebugAndroidTest` executed. This is an environment failure, not a migration-test assertion failure.
- Updated emulator to API 35 with SwiftShader and no-window options; added a separate `compileDebugAndroidTestKotlin` step. Run #151 exposed the exact startup cause: emulator was launched with `-accel off`, but Android Emulator requires `ANDROID_I_WANT_MY_TCG=yes` to force TCG software CPU emulation. Workflow now sets that variable, disables snapshots/metrics, and pins runner to `ubuntu-24.04`; validation is pending.
- Room migration instrumentation tests cover v1→v5 and v2→v5; ProductCodeRepository instrumentation tests added. These are NOT yet verified green. Run #149 exposed and prompted a `runBlocking` fix for suspend DAO calls in the v4→v5 fixture; Run #151 confirms the test sources now compile, but emulator startup failed before instrumentation execution. The TCG environment fix is committed and awaiting CI.
- The earlier failure was caused by dependencies requiring API 37.1 while compileSdk was 36; this was corrected.
- A separate earlier plugin conflict was also corrected. Do not reintroduce the legacy Kotlin Android plugin.
- Always inspect the actual run and job steps before reporting CI status.

## 6. What is not finished

- Workspace dashboard and polished navigation.
- Full catalogue UI (browse, search, add/edit/archive products, code management).
- Purchase-entry UI with multi-line products, latest-price suggestion and editable price.
- Expense and income entry UI.
- Versement/payment UI with outstanding balances.
- Transaction history, filters and pagination UI.
- Barcode/QR camera scanning and purchase workflow integration.
- Dashboard summaries, monthly trends and charts.
- Backup/restore and recovery validation.
- Room migration/integration tests: v1→v5 and v2→v5 instrumentation coverage added; emulator execution pending.
- ProductCodeRepository instrumentation suite added; compile/emulator verification pending.
- Extend composite workspace foreign-key protection to other related tables such as purchase lines and price history where appropriate; product-code relationship is now protected at SQLite level.
- Arabic/French localization and RTL verification.
- Real Android device testing, camera permission testing and scanner behavior.
- Accessibility, usability and performance checks.
- Release APK delivery and installation validation.

## 7. Central continuity system established

- `docs/PROJECT_STATE.md` is the canonical handoff and must be read first in every new chat.
- `docs/DECISIONS.md` records accepted architecture/product decisions.
- `docs/CHANGELOG.md` records dated engineering progress and CI evidence.
- Root README links to all three documents.
- Keep these files synchronized with actual code and CI; the repository is authoritative, chat memory is supplementary.

## 8. Immediate next actions — execute in this order

1. Verify the Android CI run triggered by commit `30bd1957...`: confirm the emulator boots with TCG and execute v1→v5/v2→v5/v4→v5 migrations plus ProductCodeRepository instrumentation. Diagnose actual test failures before scanner work.
2. If emulator boot remains unreliable, move instrumentation execution to a stable supported runner configuration rather than treating the job as passed.
3. After database and repository instrumentation are green, implement camera scanning using a maintained Android scanning library; support common 1D formats and QR. Request camera permission only when the user invokes scanning. Keep manual code entry as fallback.
5. Integrate scanning into purchase entry:
   - Existing code → resolve product in active workspace and add/select purchase line.
   - Unknown code → offer create-product flow and associate the scanned code.
   - Duplicate/ambiguous or unsupported code → show a clear recoverable message.
   - Never rely on internet for codes already stored locally.
6. Build the actual Catalogue and purchase UI before moving to charts.
7. Add payment/Versement and outstanding-balance UI, then expenses/income and transaction history.
8. Implement dashboard analytics only after operation data flows are fully usable and tested.
9. Add backup/restore, localization/RTL, and real-device test coverage.
10. Update this file, CHANGELOG and relevant decisions at each milestone.

## 9. Working protocol for every future ChatGPT session

At the beginning:
1. Read this file first.
2. Check the active branch, PR #1 and latest CI run.
3. Inspect recent commits and the actual code before proposing changes.
4. Continue from the first incomplete item in Section 7; do not restart or ask the user to repeat settled requirements.

At the end of each work session:
1. Commit code and tests on the feature branch only.
2. Run or inspect CI; record exact run URL, result and commit SHA.
3. Update this file's verified date, branch commit, CI result, completed work, unresolved issues and next action.
4. Append a concise entry to `docs/CHANGELOG.md`.
5. Record material architecture/product decisions in `docs/DECISIONS.md`.
6. Leave a concise handoff note in the PR description if appropriate.
7. Never report unverified work as complete.

## 10. How to resume from any chat

The user can simply say: **"Continue Med-Cabine from GitHub."**

The assistant should use this repository's `docs/PROJECT_STATE.md` as the authoritative handoff, verify it against the current branch/PR/CI, and continue. This repository document is the durable project memory; ChatGPT conversation memory is supplementary only.
