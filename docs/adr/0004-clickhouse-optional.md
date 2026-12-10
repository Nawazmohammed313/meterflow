# ADR-0004: ClickHouse is optional, never required

- Status: Accepted
- Date: 2026-12-09

## Context

At very high event volume, Postgres rollups are fine for billing
lookups but heavy for ad-hoc analytics (e.g. "usage by endpoint and
region over 90 days"). ClickHouse is the usual answer for that shape.

## Decision

- **Default: Postgres aggregates only.** The project runs, tests, and
  demonstrates fully without ClickHouse.
- ClickHouse is available behind the `clickhouse` Docker Compose profile
  (`docker compose --profile clickhouse up`) as a future sink for
  high-volume rollups. It is **not wired as a sink in code yet** — the
  extension point is the `AggregationService` upsert contract and the
  raw `usage_events` table, which a sink would read from.
- No code path depends on ClickHouse being up.

## Consequences

- One fewer required service for anyone running or reviewing the project.
- Analytics at scale is a documented next step, not a hidden dependency.
- If ClickHouse is adopted, it consumes raw events (or the Kafka topic),
  never replaces Postgres as the billing system of record.
