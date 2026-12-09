# Med-Cabine product specification

## Product goal

A fast, offline-first Android application for recording and understanding financial activity across multiple independent workspaces. A workspace can represent a shop, personal spending, a clinic, a project, or another activity. Workspaces are not people and do not require user accounts or a contact directory.

## Core principles

1. **Empty by default:** a fresh installation contains no sample workspaces, products, transactions, prices or imported data.
2. **Workspace isolation:** products, categories, operations, price history and reports belong to one workspace.
3. **Optional consolidated reporting:** the user may request a read-only report across selected workspaces. This never merges or moves their underlying records.
4. **Offline-first:** all first-release records are stored locally on the device.
5. **No artificial row cap:** no fixed product or transaction count such as 10,000. Use database indexes, bounded queries and paging; physical storage and device performance remain the practical limits.
6. **Fast entry:** frequently used products and recent choices should be searchable and selectable with minimal typing.
7. **Auditable history:** editing a current value must not silently rewrite historical transactions or historical purchase prices.
8. **Future-ready, not future-heavy:** stable IDs and workspace ownership support a later desktop / multi-device phase. No sync server or cloud account is part of the first release.

## Workspace behavior

- Create, rename, select, archive and restore workspaces.
- Each workspace has its own display name, icon, accent color and currency setting.
- A workspace may use a product catalog or operate without one.
- Switching workspaces changes the active data context; it never mixes records.
- Archiving hides a workspace from the normal switcher but preserves its data.
- A consolidated dashboard is opt-in and clearly labels which workspaces are included.

## Operations

The transaction model must distinguish economic activity from cash settlement:

- **Purchase (Achat):** records the value of goods or services acquired. A purchase may be paid immediately, partially paid or unpaid.
- **Expense (Dépense):** records a cost that is not represented by a catalog purchase.
- **Payment / Versement:** records money paid or transferred. A payment linked to an earlier purchase reduces its outstanding balance; it is not counted a second time as a new expense.
- Additional operation types can be introduced without changing the workspace isolation model.

The exact payment workflow and optional supplier / recipient fields will be finalized before implementing the transaction screens.

## Product catalog and price history

- Products belong to a single workspace.
- Product names are searchable, with duplicate warnings rather than destructive automatic merging.
- The catalog displays the latest known purchase price for each product.
- On a new purchase, the last valid purchase price is suggested.
- When a different price is saved on a new purchase, it becomes the new reference price.
- Earlier purchase prices remain unchanged and available in price history.
- Imported starter lists are not part of the first empty release.

## Date and time

- A new operation defaults to the phone's current local date and time when it is saved.
- The saved timestamp is immutable and does not roll forward when the app is reopened on another day.
- Historical corrections, if enabled, must be explicit edits and remain distinguishable from the original entry time.

## Dashboard and analytics

Charts and totals are calculated from the underlying records, not manually maintained counters. Planned views include:

- Purchases, expenses and payments as separate measures.
- Daily, weekly, monthly, yearly and custom date ranges.
- Trend lines, monthly bar charts, category breakdowns and product purchase-price history.
- Drill-down from a chart segment to the operations included in that figure.
- Per-workspace reports and an optional consolidated report across selected workspaces.

## Data protection

- The first release uses a local database and does not require internet access.
- Manual export, backup and restore are required before the first production release.
- Backup and restore must be tested for completeness, including large histories and app reinstall / device replacement scenarios.
- No private financial data or generated backups are stored in this public source repository.
