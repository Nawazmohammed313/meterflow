# Scalability (meterflow)

Decisions: ADR-0012. Load-test method: `load-tests/k6-ingest.js`
and `load-tests/RESULTS.md` (targets only — no Java API benchmark
has been run yet).

## Stateless services, horizontal scaling

The app holds no in-memory state. Usage events, aggregates, credit
ledger, and the durable DLQ live in Postgres; rate-limit buckets and
the metrics cache live in Redis. Any replica can serve any request.
Kubernetes: HPA 2–6 replicas on CPU 70% / memory 80% for the app and
CPU 70% only for the aggregation-worker (`k8s/scaling.yaml`),
PodDisruptionBudget `minAvailable: 1`. The
Deployments are the service-boundaries pass's (ADR-0010); this pass
adds only the scaling layer.

## The partition math (read before scaling replicas)

`usage-events` has 3 partitions and the listener concurrency is 3,
so one replica already uses all partitions. Adding replicas adds
REST ingest capacity, not consumer parallelism. If Kafka consumption
becomes the bottleneck, raise the partition count (and the listener
concurrency to match) before adding replicas. The key is the
`subject`: all events for one customer land on the same partition
(ordering per customer, parallelism across customers).

## Connection pooling

HikariCP: max 20, min-idle 5, connection timeout 5 s, max lifetime
30 min, leak detection 30 s. Tomcat: threads max 100, min-spare 10,
max connections 1,000, connection timeout 5 s.

## Indexes (Flyway V2) — the hot paths never full-scan

| Index | Query it serves |
|---|---|
| `usage_events (subject, type, occurred_at)` | Ingest dedup read + subject/type history scans |
| `usage_events (received_at)` | Retention / cleanup scans, oldest first |
| `aggregated_usage (subject, metric_name, window_type, window_start)` (unique) | Aggregation upsert + usage queries |
| `credit_ledger (subject, metric_name, created_at)` | Entitlement + credit-ledger history |
| `dlq_events (status, created_at)` | Pending-DLQ list (oldest first) |
| `dlq_events (transaction_id, subject)` | DLQ dedup guard in the breaker fallback |

Usage queries never scan raw events — they read the windowed
aggregates (`AggregationService.query` javadoc).

## Pagination

- Usage reads: cursor pagination (`GET /api/v1/usage/{subject}/page`,
  keyset on `window_start`, limit+1 trick, `platform.CursorPage`).
  Page size capped at 100. A malformed cursor is a 400.
- Credit-ledger list: bounded `limit` (default 100, max 500) via a
  `Pageable` repository query — the ledger is append-only and grows
  without bound.
- Batch ingest: max 100 events per request, per-event results so one
  bad event does not fail the batch.

## Caching (Redis)

| Cached | TTL | Invalidation | Never cached |
|---|---|---|---|
| Billable-metrics catalogue (rendered JSON) | 5 min | Eager on create | Usage aggregates, credit balances, entitlements |

The cached value is the rendered JSON, not the JPA entities (which
have no setters and do not round-trip through Jackson): a hit returns
byte-identical JSON to a miss. A stale catalogue can only delay a new
metric name appearing in the dashboard; it can never change billing,
because ingestion aggregates unknown metric types anyway. Redis
failures fail open to Postgres, logged.

## Kafka

Producer: idempotence on, `acks=all`, delivery timeout 120 s,
request timeout 30 s, max-block 10 s, retries 3. Consumer:
`max-poll-records: 50`, `max-poll-interval-ms: 300000`, manual ack
after the ingest transaction commits. At very high volume the
synchronous aggregation upsert would move to a stream processor —
see ADR-0003 for that trade-off and ADR-0011 for the async split
point that already exists.

## Backpressure / bounded queues

- Token bucket: 600/min per API key, Lua check-and-decrement, 429 +
  `Retry-After` when exhausted. A Redis outage fails open.
- Async executor (`AsyncConfig`): core 4 / max 8, queue 100,
  `CallerRunsPolicy`.
- DLQ replay is one event at a time, operator-triggered — never an
  automatic retry loop.

## Async vs sync

Sync where correctness needs it (ingest write, credit debit in the
ingest transaction); async where fan-out adds value (Kafka ingest,
async aggregation mode in ADR-0011). The full table is in ADR-0012.

## What would scale next (not done here)

- HPA on consumer lag needs a Prometheus adapter for custom metrics.
- More partitions + listener concurrency, measured from consumer lag.
- ClickHouse remains optional (ADR-0004) for high-volume aggregates.
- Read replicas for the usage-query path.
