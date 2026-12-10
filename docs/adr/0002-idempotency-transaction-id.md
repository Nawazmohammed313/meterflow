# ADR-0002: Idempotency via `transaction_id` + unique constraint (Redis is a fast path only)

- Status: Accepted
- Date: 2026-12-09

## Context

Clients retry. Networks fail after the server has committed. A metering
system that double-counts a retry over-bills a customer — the worst
failure mode in this domain.

## Decision

Every event carries a client-supplied `transaction_id`. Dedup has two layers:

1. **Fast path — Redis `SETNX`** on `idem:{subject}:{transaction_id}`
   (7-day TTL). A hit returns DUPLICATE without touching Postgres.
2. **Guarantee — Postgres unique constraint** on
   `(transaction_id, subject)` in `usage_events`. If two requests race
   past Redis, exactly one insert succeeds; the other gets a
   `DataIntegrityViolationException`, translated to DUPLICATE.

Ordering matters: Postgres is written **before** Redis is relied on, and
the Redis write happens in the same flow as the insert, so a crash after
the insert but before the Redis write still dedups on retry (via the
constraint). If Redis is flushed entirely, correctness is unchanged —
only latency degrades.

## Alternatives considered

- Redis only: fast, but a flush or eviction would re-count retries.
- Kafka idempotent producer only: covers producer retries, not REST
  retries or a client re-POSTing.
- Distributed lock per transaction: correct, but slower and a new
  failure mode; the unique constraint already serialises the race.

## Consequences

- Retries are safe for callers: 202 first time, 200 DUPLICATE after.
- The key is `(transaction_id, subject)`, so two customers may reuse a
  client-side id without colliding.
- Covered by `IdempotentIngestionTest` (unit) and
  `IngestionIntegrationIT` (real Postgres).
