# ADR-0003: Incremental windowed aggregation (hourly/daily) instead of on-read scans

- Status: Accepted
- Date: 2026-12-09

## Context

Billing queries ask "how much did customer X use of metric Y in period Z?"
Scanning raw events per query is O(events) and gets slower exactly as
the business grows.

## Decision

Each accepted event updates two rollup rows — the hour and the day
containing `occurred_at` — via a single atomic Postgres upsert
(`ON CONFLICT … DO UPDATE`, incrementing `sum_value`/`event_count`,
`GREATEST` for `max_value`). `aggregated_usage` has one row per
(subject, metric, window, window_start), so a billing query is one
indexed lookup.

Aggregation runs synchronously in the ingest transaction for now:
the aggregate is always current, and there is no second system to
keep in sync.

## Alternatives considered

- Batch rollup job (hourly cron): simpler ingest path, but aggregates
  lag and the job is a new failure mode.
- Kafka Streams / Flink: the right answer at very high volume
  (millions of events/minute), but a second runtime, state store, and
  exactly-once configuration for a portfolio-scale service. The upsert
  contract (one row per window, atomic increment) is deliberately the
  contract a future stream job would preserve, so the migration is a
  transport change, not a model change.

## Consequences

- Ingest latency includes two upserts; at this scale that is sub-ms
  on indexed rows (p99 budget is in the README's performance notes).
- A replay of an accepted event never reaches aggregation (dedup first).
- Late-arriving events (occurred_at in a past window) still land in
  the correct window, because the window is derived from `occurred_at`,
  not arrival time.
