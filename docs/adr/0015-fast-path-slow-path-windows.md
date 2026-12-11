# ADR-0015: Fast path / slow path windows (30s in-memory, 5-min durable)

- Status: Accepted
- Date: 2026-12-10
- Parent: ADR-0003 (incremental aggregation), ADR-0014 (Stripe model)

## Context

One pipeline cannot serve two budgets. A billing alert ("this
customer is about to exhaust their credits") needs an answer in
seconds and can tolerate an approximate one; an invoice needs an
answer that is exactly right, including events that arrived late or
out of order, and can wait minutes. Stripe splits these into a fast
path (30-second tumbling window, in-memory, for alerts / credit
exhaustion) and a slow path (5-minute window to a transactional
ledger, for invoicing / analytics / revenue recognition), with P95
< 30 s for time-sensitive operations and ~5 min end-to-end for rated
output.

meterflow previously had one path: synchronous Postgres upserts for
hourly + daily windows inside the ingest transaction. It was correct
but it conflated the two budgets — every near-real-time question paid
the price of a durable write, and the durable write had no faster
sibling to absorb a burst.

## Decision

- **Fast path:** `stream/FastPathWindowStore` — 30-second tumbling
  windows (`stream/TumblingWindow`), held in a `ConcurrentHashMap`,
  fed from `EventIngestionService.ingest` after the raw event is
  persisted. One window per (subject, metric, window start); SUM /
  COUNT / MAX, all commutative. `stream/FastPathWindowEvictor` drains
  closed windows every 30 s (logged + metered, never billed from).
  Read at `GET /api/v1/usage/fast/{subject}`.
- **Slow path:** `AggregationService.apply` now upserts three windows
  per event — `FIVE_MINUTE` (new, the Stripe-modelled slow path),
  `HOURLY`, `DAILY` (unchanged billing read-model windows). The
  5-minute window is what reconciliation compares raw events against.
- **Shared window math:** `TumblingWindow` is the single definition
  of "tumbling window" for both paths. A window that means one thing
  in memory and another in Postgres is how aggregates stop
  reconciling.
- **Both paths are fed the same event with the same `ingested_at`.**
  The fast path never sees an event the durable record does not have
  (it is fed after the persist), and the slow path never sees a
  different stamp (the worker restores it from the Kafka header).

## Consequences

- Near-real-time reads no longer touch Postgres. Credit-exhaustion
  checks have a fast source; billing still reads only the slow path.
- The fast path is ephemeral by design: closed windows are evicted, a
  restart drops open windows, and in split mode (ADR-0011) the worker
  process has its own, empty fast path. Losing the fast path loses
  nothing billable. Anyone who bills from
  `GET /api/v1/usage/fast/{subject}` is misusing it — the endpoint,
  the OpenAPI description, and this ADR all say so.
- Memory is bounded by eviction: at most one live window per
  (subject, metric) per 30 seconds.
- `meterflow.fast_path.events`, `meterflow.fast_path.windows_closed`
  are the only durable trace of the fast path; alert on the gap
  between fast-path events and slow-path applies, not on absolute
  values.

## Alternatives considered

- **Redis for the fast path (rejected):** Redis already holds the
  idempotency cache and the rate-limit buckets, but a fast-path window
  in Redis is a second write on the ingest path and a second thing to
  keep consistent. In-process memory is faster, simpler, and its loss
  mode (restart drops windows) is already acceptable for a path that
  is never billed from. Redis stays a cache, not a second aggregate
  store.
- **Only the slow path, with a shorter window (rejected):** a 5-minute
  durable window answers "what happened 5 minutes ago", not "what is
  happening now". The alert use case needs the 30-second view.
- **Kafka Streams / Flink for the windows (deferred):** the right
  answer when one process cannot hold the windows (ADR-0003). The
  window contract (one row per window, atomic increment, commutative
  rollups) is deliberately the contract a stream job would preserve.
