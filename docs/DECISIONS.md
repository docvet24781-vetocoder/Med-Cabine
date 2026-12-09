# Med-Cabine — Architecture and Product Decisions

This file records decisions that should not be silently changed. Add new decisions with date, context, decision and consequences.

## ADR-001 — Android-first, offline-first
**Status:** Accepted  
**Decision:** Deliver the first version as a native Android application using local Room/SQLite storage. Defer PC, multi-device synchronization and cloud services until after the Android version is stable.  
**Reason:** Keep the first release focused, responsive and independent of recurring cloud costs or connectivity.

## ADR-002 — Independent workspaces
**Status:** Accepted  
**Decision:** Each workspace behaves like a separate file/account, with all products and operations scoped to that workspace.  
**Consequence:** Repository and DAO methods must enforce workspace ownership. Add database-level composite constraints where practical.

## ADR-003 — Empty initial database and privacy
**Status:** Accepted  
**Decision:** First launch contains no demo data and no automatic import from HMiDAT or the earlier workbook. The public repository must never contain private user records or backups.

## ADR-004 — Financial precision
**Status:** Accepted  
**Decision:** Store money in integer minor units and quantities in thousandths. Preserve entered purchase prices in immutable history. Do not use floating-point for financial calculations.

## ADR-005 — Payments are not purchases
**Status:** Accepted  
**Decision:** Versement/payment is a separate operation allocated to an existing purchase. It reduces the outstanding balance but is not added again to purchase/expense totals.

## ADR-006 — Barcode and QR identity
**Status:** Accepted — data foundation implemented; camera workflow pending  
**Decision:** A product may have multiple external or internal identifiers. Store identifiers in a separate workspace-scoped table, with unique code values within a workspace. Support common 1D barcode formats and QR Code. Keep scanning offline for identifiers already stored locally, and retain manual entry as fallback.  
**Consequences:** Room schema v4 adds `product_codes`; camera scanning and purchase-form integration remain explicit follow-up work. Do not make product creation depend on an external lookup service.

## ADR-007 — GitHub as canonical project memory
**Status:** Accepted  
**Decision:** The public GitHub repository is the durable source of truth for product requirements, architecture decisions, implementation status, test evidence and next steps. `docs/PROJECT_STATE.md` is the canonical handoff file.  
**Consequences:** Update it after every meaningful development session. A new ChatGPT conversation must read it and verify the repository/CI state before continuing.

## ADR-008 — Branch and review discipline
**Status:** Accepted  
**Decision:** Develop on `feature/android-app-foundation` through PR #1. Do not push feature work directly to `main`, and do not merge without explicit user approval.
