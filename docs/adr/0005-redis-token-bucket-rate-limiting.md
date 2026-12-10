# ADR-0005: Redis token-bucket rate limiting per API key

- Status: Accepted
- Date: 2026-12-09

## Context

One noisy tenant must not starve the ingestion pipeline for everyone
else. Rate limiting has to be shared across app instances, so it cannot
live in process memory.

## Decision

- A **token bucket per API key** in Redis, checked with a single Lua
  script (check-and-decrement is atomic, so concurrent requests cannot
  both pass on the last token).
- Default 600 requests/minute per key, burst up to the limit, continuous
  refill. Configurable via `meterflow.ingestion.rate-limit-per-minute`.
- On limit: **429 + `Retry-After`** header. On Redis failure: **fail open**
  — ingestion continues, because metering availability beats strict
  limiting, and the outage is visible in logs/metrics.

## Alternatives considered

- Fixed window counters: simpler, but allow 2× bursts at window edges.
- Per-subject limiting: finer, but the API key is the authenticated
  identity at the edge; subject-level limits can be added on top later.
- Fail closed on Redis outage: stricter, but turns a cache outage into
  a full ingestion outage.

## Consequences

- Rate-limit state is ephemeral (60s TTL); losing it only resets buckets.
- The 429 contract is part of the API and is documented in the README.
