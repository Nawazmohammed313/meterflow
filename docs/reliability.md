# Reliability (meterflow)

Decisions: ADR-0012. Runbooks: `docs/runbooks/dlq-replay.md`,
`docs/runbooks/incident.md`. Failure matrix:
`docs/failure-modes.md`. Chaos tests: `docs/chaos-tests.md`.

## Delivery guarantees

- **At-least-once everywhere, exactly-once by idempotent consumers.**
  The dedup key is `(transaction_id, subject)` — a Postgres unique
  constraint and a Redis SETNX fast path. A retry reuses the same
  `transaction_id` and is absorbed as DUPLICATE (200), never counted
  twice. Kafka producer idempotence is on, `acks=all`; the consumer
  acks only after the ingest transaction commits, so a crash
  re-delivers and the dedup absorbs it.
- **Durable DLQ:** `DeadLetterPublisher` persists a `dlq_events` row
  *before* sending to `usage-events-dlq`. Rows are never deleted.
  Replay (`POST /api/v1/dlq/{id}/replay`) re-publishes the original
  payload with the original `transaction_id`; a replay after a
  partial apply is a no-op. Replay is manual and audited — never
  automatic.
- **Retries:** bounded (max 3, exponential backoff with full jitter —
  `RetryPolicies`), only for transient failures, only on idempotent
  operations. The DLQ Kafka send runs behind a Resilience4j circuit
  breaker (`kafka-dlq`); the fallback only re-persists when no row
  exists, so a breaker trip can never duplicate a DLQ row.
- **Aggregation safety:** the window upsert is one atomic Postgres
  statement (`ON CONFLICT … DO UPDATE`); SUM/COUNT/MAX are
  commutative, so out-of-order or late events land in the right
  window and cannot change the result. See ADR-0003 and ADR-0011
  (async aggregation split point).

## Timeouts (all in `application.yml`)

| Call | Timeout |
|---|---|
| Kafka producer delivery / request / max-block | 120 s / 30 s / 10 s |
| Kafka consumer max-poll-interval | 300 s |
| Redis | 2 s |
| Tomcat connection | 5 s |

## Graceful shutdown

`server.shutdown=graceful`, `spring.lifecycle.timeout-per-shutdown-phase:
30s`, async executor waits 30 s, k8s `terminationGracePeriodSeconds:
45`. A consumer killed mid-batch re-delivers on restart and the
dedup absorbs it.

## Health / readiness

- Liveness: `/actuator/health/liveness` (process alive).
- Readiness: `/actuator/health/readiness` (DB, Redis, Kafka). A pod
  whose Postgres is down leaves rotation; a pod whose Redis is down
  stays ready — rate limiting fails open by design, and the DLQ
  persist path logs (but does not fail) when Postgres is the thing
  that is down, because the Kafka send still happens.

## Migrations

Flyway, `validate` mode. V2 adds indexes and the `dlq_events`
table. Migrations are additive-only.

## Backups / PITR / failover (operational, not implemented here)

- **Backups:** the local stack has a single Postgres with a Docker
  volume and no backup job. Production needs nightly `pg_basebackup`
  (or the managed service's backup) plus WAL archiving for PITR, and
  a tested restore. The reconciliation query
  (`scripts/reconcile.sql`) can verify raw-events vs aggregates after
  a restore, but it is not a substitute for a backup.
- **PITR:** with WAL archiving, restore to any point in the retention
  window; aggregates are derived from raw events, so a restore
  followed by a replay of the raw events re-derives them.
- **Failover:** Patroni-style (managed Postgres with automatic
  failover, or Patroni + etcd) is the documented target. The app
  already tolerates a Postgres outage the right way: readiness goes
  DOWN, ingest fails closed with 5xx, and Kafka redelivers on
  return. What is *not* built: a standby, a failover rehearsal, or a
  read replica.
- **Kafka:** single broker locally, replication factor 1. Production:
  3 brokers, replication factor 3, `min.insync.replicas=2`. REST
  ingest keeps working while Kafka is down because Postgres is the
  system of record (ADR-0001).
- **Redis:** cache + rate-limit buckets only. Losing Redis loses
  nothing durable; the Postgres unique constraint is the dedup
  guarantee.
