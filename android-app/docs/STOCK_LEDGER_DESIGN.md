# Stock ledger design (pre-implementation review)

## Status

Approved engineering direction for the offline-first stock foundation. This document is a design decision, not a claim that inventory behavior is implemented. The current schema remains version 8 until the migration and runtime tests are delivered.

## Core decision: movements are the source of truth

Do not add a mutable stock quantity as the sole source of truth on `products`. On-hand quantity is the sum of immutable, workspace-scoped stock movements for that product. A cached balance may be introduced later only if it can be reconciled against the ledger and updated in the same database transaction.

All quantities use the same fixed-point scale as purchase lines: `quantityMilli` (one unit = 1,000 milli-units). No floating-point quantities.

## Stock movement record

The v9 schema is expected to introduce a `stock_movements` table with:

- Stable movement ID.
- `workspaceId` and `productId`.
- Signed `quantityDeltaMilli` (positive = stock in, negative = stock out).
- `quantityBeforeMilli` and `quantityAfterMilli`, captured at posting time.
- A constrained movement kind: `PURCHASE`, `SALE`, `ADJUSTMENT_IN`, `ADJUSTMENT_OUT`, `CONSUMPTION`, `RETURN_TO_SUPPLIER`, `CUSTOMER_RETURN`, `OPENING_BALANCE`, or `REVERSAL`.
- Nullable source operation and source line IDs for auditable linkage.
- Nullable original movement ID for a reversal.
- A workspace-scoped unique idempotency key.
- Occurrence and creation timestamps, plus a reason/note for manual adjustments.

Foreign keys must enforce product/workspace ownership and source-operation/workspace ownership. Index by workspace/product/time, source operation, and reversal target. The idempotency key must be unique within a workspace. Do not hard-delete posted movement records.

## Posting invariants

1. A purchase posts its operation, purchase lines, price history, and positive stock movements in one writer transaction. If any step fails, none of them commit.
2. A sale posts its operation, sale lines, and negative stock movements in one writer transaction. The repository checks the current ledger balance inside that transaction and rejects any line that would make stock negative.
3. Stock adjustments require an explicit reason and are also posted as movements; they never silently overwrite a balance.
4. Consumption and return-to-supplier are stock-out movements. Customer returns and opening balances are stock-in movements.
5. A correction or cancellation posts a compensating reversal movement linked to the original movement. It never deletes or rewrites the original movement.
6. A movement idempotency key prevents retries from posting the same movement twice.
7. Every read and write is scoped to the active workspace. A product or operation from another workspace must be rejected even if its ID is supplied.
8. A movement's before/after quantities must reconcile with the ordered ledger. Posting is serialized by the existing database writer transaction / operation gate.

## Migration from schema v8 to v9

- Preserve all existing rows.
- Backfill one positive `PURCHASE` movement for every existing purchase line, using its historical `quantityMilli`, purchase operation timestamp, and purchase-line ID as the stable source identity.
- Do not invent quantities for legacy purchase operations that have no purchase lines. Their stock is unknown and remains zero until the user records an opening balance.
- Validate workspace ownership of every backfilled line before migration completes. Any inconsistent row must fail migration rather than be silently reassigned.
- Add indexes and foreign keys, then verify `PRAGMA foreign_key_check` is clean.
- Test migration from v1 and from v8, preservation of historical records, and rollback behavior on invalid legacy data.

## Required automated tests before exposing stock or sale UI

- Purchase increases on-hand quantity exactly once.
- Duplicate idempotency key cannot double-post.
- Sale / consumption / supplier return reduce stock.
- Insufficient stock rejects the complete sale without partial operation, lines, or movements.
- Adjustment requires a reason and changes the ledger by the exact fixed-point amount.
- Reversal restores the prior balance while retaining both original and reversal records.
- Workspace isolation for products, operations, movements, and balance queries.
- Multiple lines for one product are normalized or rejected consistently.
- Fractional quantities, rounding boundaries, and overflow are handled safely.
- v1→v9 and v8→v9 migrations preserve data and leave no foreign-key violations.
- Database close/reopen preserves the exact balance and movement history.

## Scope boundary

This foundation does not itself deliver the Sale screen. Once the ledger and purchase integration pass on API 26 and API 35, the next stage can implement sale lines, stock validation, barcode/QR lookup, customer/note fields, and audited edit/cancel behavior on top of the verified ledger.
