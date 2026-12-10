# Med-Cabine Android

Native Android application for independent financial workspaces and day-to-day transaction tracking.

## Implemented foundation

- Kotlin, Jetpack Compose and Material 3.
- Room / SQLite local persistence with explicit migrations.
- Independent workspaces with isolated data ownership.
- Workspace-scoped product catalog and immutable purchase-price history.
- Workspace-scoped product identifiers supporting multiple Barcode / QR Code values per product, with unique-code enforcement and a Room v3→v4 migration.
- Purchase-entry UI with multiple product lines, exact decimal quantity/money parsing, purchase date, supplier, note and editable last-price suggestions.
- Purchase writes are atomic: operation, line items and immutable per-product price history are committed together; latest catalogue prices update only after a successful purchase.
- Expense and income records.
- Payment allocations against an existing purchase; payments are kept separate from purchase totals.
- Indexed, bounded operation queries (no artificial 10,000-row cap).
- Empty first-run database: no sample workspace, demo products, prices, transactions or HMiDAT imports.

## First-release boundaries

- Offline-first; no sign-in, contact directory, cloud backend or device synchronization.
- Desktop and second-device synchronization are deferred.
- Payment/Versement allocation UI, expense/income forms, transaction history, dashboard charts, backup/restore, localization/RTL and device-level validation remain required before production release.

## Build

Requires JDK 17 and Android SDK Platform 37.1 (compileSdk). The app currently targets API 36 and supports Android API 26+.

    gradle -p android-app :app:testDebugUnitTest
    gradle -p android-app :app:assembleDebug

## Data principles

- Every business record is scoped to a workspace.
- No artificial row-count limit is imposed; practical capacity depends on device storage and performance.
- Money is persisted as integer minor units; binary floating-point is not used for financial values.
- Quantity is persisted in thousandths to avoid floating-point drift.
- A purchase's recorded price is preserved in history. The catalog's suggested price changes only when a newer purchase is committed.
- Purchase supplier is a separate nullable field, added through Room migration v5→v6; old operations migrate with no supplier value.
- Occurrence time and record-creation time are stored separately.
- Large operation histories are retrieved in bounded pages.
