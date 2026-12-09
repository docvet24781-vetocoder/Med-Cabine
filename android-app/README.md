# Med-Cabine Android

Native Android application for independent financial workspaces and day-to-day transaction tracking.

## Current foundation

- Kotlin, Jetpack Compose and Material 3.
- Room / SQLite local persistence.
- Independent workspaces; each workspace will own its catalog, transactions, categories and analytics.
- No sign-in, people directory, cloud backend or device synchronization in the first release.
- Future desktop and multi-device support is deferred; stable IDs and workspace ownership are included in the data design from the start.
- New installation starts with an empty database. No HMiDAT data, sample products, imported prices or demo transactions are bundled.

## Build

The project uses Gradle 9.6.0 and JDK 17. Open the android-app directory in Android Studio.

    gradle -p android-app :app:testDebugUnitTest :app:assembleDebug

## Data principles

- No artificial row-count cap is imposed on workspaces, products or transactions.
- Actual capacity is bounded by device storage and SQLite / device performance; large histories will use indexed queries and paging.
- Each business record belongs to one workspace. Cross-workspace reporting is read-only and opt-in.
- Transaction timestamps are stored as immutable epoch values; the UI displays local device time.
- Money will be stored as integer minor units, never floating-point values.
- Historical purchase prices are preserved. A product's current reference price is derived from its latest valid purchase.
