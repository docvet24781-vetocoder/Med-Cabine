# Initial data model and invariants

## Workspace boundary

Every business record must carry a non-null `workspaceId` foreign key. A repository method that reads or writes a business record must require the active workspace ID. Cross-workspace queries are reserved for explicit consolidated reports.

## Planned entities

- `Workspace`: stable UUID, name, icon key, color key, currency code, creation/update timestamps, archive state.
- `Category`: workspace ID, name, kind, display order and archive state.
- `Product`: workspace ID, name, optional internal code, unit, current reference price (derived or maintained transactionally), archive state.
- `Operation`: workspace ID, operation kind, occurrence timestamp, creation timestamp, note and optional category.
- `PurchaseLine`: operation ID, product ID, quantity, unit price and line total.
- `Payment`: operation ID, amount, payment date and optional link to a payable purchase / balance.
- `PriceHistory`: product ID, purchase operation ID, unit price and occurrence timestamp; immutable historical source.
- `WorkspacePreference`: workspace ID and display / reporting preferences.

The exact schema will be reviewed before transaction implementation. Do not add unused columns speculatively.

## Money

Persist money as integer minor units (for DZD, centimes) or an equivalent exact decimal representation. Never use binary floating-point for persisted financial values. Apply explicit rounding rules at input and display boundaries.

## Time

Persist occurrence time as an epoch timestamp and retain the local zone / offset used for entry when needed for faithful historical display. Creation time and occurrence time are distinct concepts.

## Integrity rules

- Foreign keys must prevent records from being attached to a missing workspace.
- Deleting or archiving a product must not erase purchase lines or price history.
- A purchase price suggestion may only come from a purchase that occurred before or at the new operation's timestamp.
- A new purchase price updates the catalog reference only after the purchase is successfully committed.
- Payment records must not be added to purchase / expense totals as if they were another purchase.
- Aggregate reports must identify the selected workspaces and date range.
- Large operation lists must use indexed, paged queries rather than loading the entire history into memory.

## Future synchronization readiness

Stable UUID identifiers and explicit workspace ownership are included now. A later sync design will add conflict handling, deletion tombstones, schema compatibility and encrypted transport. These mechanisms are intentionally not implemented in the offline-first first release.
