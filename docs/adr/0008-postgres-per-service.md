# ADR-0008: One Postgres database for this service (not Postgres-per-service)

- Status: Accepted
- Date: 2026-12-09

## Context

Microservice guidance says one database per service. meterflow is one
service with several concerns (events, aggregates, entitlements,
ledger). Should each concern get its own database?

## Decision

**One Postgres database, one schema, separate tables per concern.**
The service boundary is meterflow itself; the tables are its private
implementation detail, owned by this codebase and migrated by Flyway
in one history (`V1__init.sql`).

## Alternatives considered

- **Postgres per concern (events DB, aggregates DB, ledger DB):**
  rejected. The ingest transaction spans events + aggregates + credits
  (ADR-0007); splitting the databases would turn that atomic
  transaction into a distributed transaction or a saga, and would make
  reconciliation (`scripts/reconcile.sql`, which joins raw events to
  aggregates to the ledger) a cross-database operation. That is a large
  correctness cost for a separation no other service needs — nothing
  outside meterflow reads these tables directly.
- **One shared database across portfolio services:** rejected. Each
  portfolio project (ledgerflow, meterflow, centledger) has its own
  database in its own compose stack. They communicate over APIs /
  Kafka, never by sharing tables.

## Consequences

- Cross-table consistency is a local transaction, not a saga.
- If meterflow ever splits (e.g. a dedicated credit service), the
  split point is the `EntitlementService` / `credit_ledger` boundary,
  and the transactional outbox (ADR-0007) becomes the migration path.
- The rule is per *service*, not per *table*: one service, one database.
