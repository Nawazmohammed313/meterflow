# ADR-0001: Postgres is the system of record; Kafka is transport, not storage

- Status: Accepted
- Date: 2026-12-09

## Context

Usage events arrive over REST and Kafka. We need a store that billing can
trust, and a transport that producers can publish to without coupling to
the database.

## Decision

- **PostgreSQL is the system of record** for raw events, aggregates,
  entitlements, and the credit ledger. Flyway owns the schema.
- **Kafka is transport only.** The `usage-events` topic is keyed by subject
  (ordering per customer, parallelism across customers). Consumers ack
  only after the ingest transaction commits, so a crash re-delivers — and
  the `transaction_id` dedup makes re-delivery harmless.
- **Redis is a cache**, never a source of truth (see ADR-0002).

## Consequences

- Billing queries never read Kafka; they read `aggregated_usage`.
- Replaying the topic is safe (idempotent ingest) and is the recovery
  path if Postgres ever needs rebuilding.
- Kafka retention bounds how far back a replay can go; raw events in
  Postgres are the long-term audit trail.
