# Chaos tests (meterflow)

Script: `scripts/chaos-test.sh [all|kafka|redis|postgres]`.
Local docker compose stack only — never run against a shared
environment. The script stops a dependency, asserts the documented
behaviour, then restores the stack (a `trap` restores on exit, even
on failure).

## Scenarios

### 1. Kafka down (REST ingest must keep working)

- Stop `kafka`. REST ingest must still return 202 — Postgres is the
  system of record (ADR-0001), and the Kafka path is not on the REST
  write path.
- Restart `kafka`. Replaying the same `transaction_id` must return
  200 DUPLICATE, never a second count.
- Proves: the Kafka outage does not take down ingestion, and the
  consumer redelivery path is safe.

### 2. Redis down (rate limiting fails open)

- Stop `redis`. Ingest must still return 202 — the token bucket
  fails open, and the Postgres unique constraint is the dedup
  guarantee.
- Restart `redis`. Stack recovers with no action.
- Proves: Redis is a cache/bucket store, never a source of truth.

### 3. Postgres down (fail closed)

- Stop `postgres`. Readiness (`/actuator/health/readiness`) must
  report DOWN — the pod leaves rotation — and ingest must fail with
  5xx, not a half-written 202.
- Restart `postgres`. The app recovers.
- Proves: fail-closed money handling and readiness semantics.

## Not automated (manual, documented)

- **Kill the consumer mid-batch:** stop the app while a Kafka burst
  is in flight, restart it, and confirm usage totals are unchanged
  (redelivery + `transaction_id` dedup) via `scripts/reconcile.sql`.
  Automating the timing reliably in bash would be flaky, so it stays
  a manual rehearsal.
- **Poison event → DLQ → replay:** send a malformed record to
  `usage-events`, confirm it appears in `GET /api/v1/dlq`, fix the
  cause, replay it with `POST /api/v1/dlq/{id}/replay`, and confirm
  the usage total moves exactly once. Steps are in
  `docs/runbooks/dlq-replay.md`.

## Status

Not yet run in this environment (no Docker here to run the stack).
The script is written and syntax-checked (`bash -n`); the first run
and its results belong in `load-tests/RESULTS.md` next to the
load-test numbers, with the date and hardware recorded.
