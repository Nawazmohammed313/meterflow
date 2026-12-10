# ADR-0012: Scalability, reliability, observability

Date: December 2026. Status: Accepted.

## Context

meterflow v0.1 proved idempotent ingestion, windowed aggregation,
entitlements, and rate limiting, with Prometheus metrics and a
provisioned Grafana dashboard. What it did not have: a durable DLQ
(Kafka topic only — no work queue, no replay), cursor pagination,
tracing, alert rules, horizontal-scaling manifests, or failure tests.
This ADR records the pass that adds those without changing any
business rule. Related: ADR-0010 (service boundaries), ADR-0011
(async aggregation split point — aggregation sync/async is decided
there, not here), ADR-0003 (incremental aggregation),
ADR-0005 (Redis token-bucket rate limiting).

## Decision

### Stateless, horizontally scalable

- The app holds no in-memory state: usage events, aggregates, credit
  ledger, and the DLQ live in Postgres; rate-limit buckets and the
  metrics cache live in Redis. Any replica can serve any request.
- `k8s/` (see `k8s/README.md`): the Deployments are the
  service-boundaries pass's (ADR-0010); this ADR adds the scaling
  layer (`k8s/scaling.yaml` — HPA 2–6 on CPU 70% / memory 80%,
  PodDisruptionBudget `minAvailable: 1`,
  `terminationGracePeriodSeconds: 45` to match
  `server.shutdown=graceful`).
- Partition math, stated plainly: `usage-events` has 3 partitions and
  the listener concurrency is 3, so one replica already uses all
  partitions. Adding replicas adds REST ingest capacity, not consumer
  parallelism. If Kafka consumption becomes the bottleneck, raise the
  partition count (and listener concurrency to match) before adding
  replicas.
- Connection pooling: HikariCP max 20 / min-idle 5, connection timeout
  5 s, max lifetime 30 min, leak detection 30 s. Tomcat threads
  capped at 100, max connections 1,000.
- Kafka producer: delivery timeout 120 s, request timeout 30 s,
  max-block 10 s, retries 3, idempotence on, `acks=all`.

### Indexed queries, pagination

- Flyway V2 adds the hot-path indexes (`docs/scalability.md` has the
  index → query map): usage by (subject, type, occurred_at) and by
  received_at (retention scans); credit ledger by
  (subject, metric, created_at).
- Usage reads gain a cursor endpoint (`GET /api/v1/usage/{subject}/page`,
  keyset on `window_start`, limit+1 trick — `platform.CursorPage`).
  The credit-ledger list is bounded (max 500, default 100) via a
  `Pageable` repository query. Batch ingest stays capped at 100.

### Caching (Redis, TTL + invalidation)

- The billable-metrics catalogue is cached (`MetricListCache`, 5 min
  TTL) as its *rendered JSON*, not the JPA entities (which have no
  setters and do not round-trip through Jackson) — a hit returns
  byte-identical JSON to a miss. Creating a metric invalidates the key
  immediately.
- What is not cached: usage aggregates (always computed from the
  upsert-maintained rows), credit balances (money reads hit Postgres),
  entitlements. A stale catalogue can only delay a new metric name
  appearing in the dashboard; it can never change billing.
- Redis failures fail open to Postgres, logged, never fatal.

### Backpressure and bounded queues

- Kafka consumer `max-poll-records: 50`, `max-poll-interval-ms:
  300000`, concurrency 3, manual ack after the ingest transaction
  commits (a crash re-delivers; `transaction_id` dedup absorbs it).
- Async work runs on a bounded executor (`AsyncConfig`: core 4 /
  max 8, queue 100, `CallerRunsPolicy`).
- Ingest rate limiting is the existing token bucket (600/min per API
  key, Lua check-and-decrement); a Redis outage fails open and is
  visible in logs/metrics.

### Reliability

- The DLQ is now durable: `DeadLetterPublisher` persists a
  `dlq_events` row *before* sending to `usage-events-dlq`, so the
  failure is recorded even if the broker is down. Rows are never
  deleted; replay is a deliberate, audited operator action
  (`POST /api/v1/dlq/{id}/replay`, `DlqReplayService`) that
  re-publishes the original payload with the original
  `transaction_id` — a replay after a partial apply is a no-op.
- The DLQ Kafka send runs behind a Resilience4j circuit breaker
  (`kafka-dlq`, fallback re-persists only when no row exists, so a
  breaker trip can never duplicate a DLQ row) with bounded retries
  (max 3, exponential backoff with full jitter — `RetryPolicies`).
- Timeouts everywhere (see the producer/consumer/Redis/Tomcat values
  above). Graceful shutdown: `server.shutdown=graceful`, 30 s
  shutdown phase, executor waits 30 s.
- Health/readiness: liveness/readiness probes enabled. A pod whose
  Postgres is down leaves rotation; a pod whose Redis is down stays
  ready — rate limiting fails open by design.
- Backups / failover: single local Postgres; PITR and Patroni-style
  failover are documented in `docs/reliability.md` as operational
  requirements, not claimed as implemented.

### Observability

- Structured logfmt via `logback-spring.xml`: every line carries
  `correlationId` (`CorrelationIdFilter`, highest precedence) plus
  `traceId`/`spanId` once tracing is on.
- OpenTelemetry tracing is wired (`micrometer-tracing-bridge-otel` +
  OTLP exporter, Jaeger all-in-one in docker-compose, 100% sampling
  locally / 10% in the k8s ConfigMap).
- Metrics: the existing `MeterflowMetrics` gains DLQ recorded/replayed
  and cache hit/miss counters (constructor unchanged — tests construct
  it directly). Tags stay outcome-only, never subject or
  `transaction_id`. A second Grafana dashboard
  (`grafana/provisioning/dashboards/meterflow-scalability.json`) covers
  ingest rate, p99, rate limiting, DLQ, cache ratio, JVM, Hikari.
- Alerts (`prometheus/alert-rules.yml`, new `meterflow-reliability`
  group alongside the existing aggregation group): app down, DLQ
  arrivals, 5xx rate > 1%, p99 > 500 ms, sustained rate limiting.
  Each links to its runbook (`docs/alerts.md`).

### Sync vs async (event-driven where necessary)

| Flow | Choice | Why |
|---|---|---|
| REST ingest write | Sync to Postgres | The write *is* the record; Postgres is the system of record (ADR-0001) |
| Kafka ingest | Async, manual ack after commit | Same service, same validation, same dedup; crash re-delivers safely |
| Aggregation | Sync upsert by default; async split in ADR-0011 | The upsert is one atomic statement; the async mode exists for volume |
| DLQ replay | Manual, audited | Automatic retry would spin on a poison event |
| Entitlement/credit updates | Sync, in the ingest tx | A credit debit must be atomic with the event that caused it |

## Consequences

- The API surface grows by additive endpoints only (`/usage/.../page`,
  `/api/v1/dlq`, bounded `limit` params); existing clients are unaffected.
- DLQ replay is now an API operation with an audit trail, not a
  kafka-console-producer incantation; the runbook is updated to use it.
- Operators get paging alerts instead of discovering DLQ growth by accident.

## Gaps (honest, not deferred silently)

- HPA scales on CPU/memory only; consumer-lag-based scaling needs a
  Prometheus adapter for custom metrics.
- Kafka consumer lag has no exported metric or alert; the lag check
  stays a CLI command (`kafka-consumer-groups.sh`).
- No read replicas; single broker locally; ClickHouse remains optional
  (ADR-0004) and is not required for the current volume.
- Tracing is wired but sampling and the Jaeger backend are local-dev grade.
