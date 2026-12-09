# Med-Cabine

Med-Cabine is being developed as a native Android application for managing multiple independent financial workspaces: a shop, personal spending, a clinic, or any other activity.

## Android application

The primary application project is in [android-app](android-app/).

- Kotlin, Jetpack Compose and Material 3.
- Local Room / SQLite storage; works offline.
- Independent workspaces with isolated catalogs, operations and analytics.
- No people directory, sign-in system, cloud backend or device synchronization in the first release.
- Future desktop and multi-device support is deferred, not part of the first delivery.
- The database starts completely empty. No HMiDAT workbook data, imported products, prices, sample accounts or demo transactions are included.

See [Android project instructions](android-app/README.md).

## Project continuity and engineering log

- [Canonical project state and next steps](docs/PROJECT_STATE.md) — read this first when resuming work in a new chat.
- [Architecture and product decisions](docs/DECISIONS.md).
- [Development changelog](docs/CHANGELOG.md).

## Legacy workbook prototype

The Python workbook generator at the repository root is retained as a reference for some business rules only. It is not the Android application's database and is not used to seed or import application data.

Never commit real purchase records, private workbooks or personal data to this public repository.

## Privacy

The repository is public. Do not upload user-owned Excel workbooks, exports, backups, financial records or other private data.
