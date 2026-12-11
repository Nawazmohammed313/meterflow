# Service map — meterflow

How meterflow is deployed, who owns what, and how the pieces talk.
The decisions behind this map are ADR-0010 (service boundaries),
ADR-0011 (the aggregation split point), and ADR-0014–0017 (the
Stripe-modelled fast/slow path, pricing stream, and reconciliation);
the one-database rule is ADR-0008.

## Deployables

| Deployable | Dir / image | Port | Owns | Health | Metrics job |
|---|---|---|---|---|---|
| `meterflow-app` (ingestion + query API) | `src/` (same image as the worker) | 8080 | Ingest (REST + Kafka), validation, dedup, raw events, fast-path 30s windows, usage/entitlement/reconciliation queries, rate limiting | `/actuator/health` | `meterflow` |
| `aggregation-worker` (split shape only) | same image, `METERFLOW_AGGREGATION_MODE=async` | 8081 | Windowed aggregation + entitlement application, from Kafka | `/actuator/health` | `meterflow-aggregation-worker` |
| `dashboard` | `frontend/` | 3000 (mapped 3001) | Read-only operator UI | Next.js built-in | — |
| `postgres` | Compose only | 5432 | One DB `meterflow` for both deployables (ADR-0010 — table ownership, not database-per-service, yet) | `pg_isready` | — |
| `kafka` | Compose only | 9092 | `usage-events`, `usage-events-dlq` | topic list | — |
| `redis` | Compose only | 6379 | Idempotency cache + token bucket (not source of truth) | `PING` | — |
| `prometheus` / `grafana` | `prometheus/`, `grafana/` | 9090 / 3000 | Metrics + dashboard | — | — |
| `clickhouse` (optional profile) | Compose only | 8123 | Analytics sink, never required (ADR-0004) | — | — |

**Fleet size: 1 backend service by default, 2 deployables in the
split shape.** Ingestion, aggregation, and entitlement are separate
concerns, not separate services — until the split trigger in ADR-0011
fires.

## Ownership (concern → deployable, by table)

| Table / topic | Owner | Notes |
|---|---|---|
| `usage_events` | ingestion (`meterflow-app`) | Append-only; the audit trail aggregates reconcile against. Each row carries `ingested_at`, stamped once at the edge (ADR-0017) |
| `aggregated_usage` | aggregation (inline in sync mode, worker in async mode) | One row per (subject, metric, window, start); upsert only. Windows: 5-minute (slow path), hourly, daily |
| `aggregation_processed` | aggregation worker | Dedup marker; PK `transaction_id`. Only the worker writes it |
| `entitlements`, `credit_ledger` | entitlement (inline in sync mode, worker in async mode) | Credit decisions read aggregates in the same transaction as the credit write; ledger rows are hash-chained (ADR-0017) |
| `billable_metrics` | ingestion API (admin writes) | Metric definitions |
| `usage-events` (Kafka) | producers → ingestion consumer (`meterflow-ingestion`) / worker (`meterflow-aggregation`) | Keyed by `subject` |
| `usage-events-dlq` | DLQ runbook (human replay) | No automatic consumer |

## Communication

```
producer ──REST──▶ meterflow-app:8080 ──sync──▶ aggregate + credits (same tx)
producer ──Kafka─▶ usage-events ──▶ meterflow-app consumer (group meterflow-ingestion)
                                  └─▶ aggregation-worker (group meterflow-aggregation, async only)

async mode only:
  meterflow-app ──after-commit publish──▶ usage-events ──▶ aggregation-worker
  (gap: crash between commit and publish ⇒ event persisted, never
   aggregated; detected by scripts/reconcile.sql; fix = outbox — ADR-0011)

dashboard ──REST──▶ meterflow-app:8080 (usage + entitlement queries)
both deployables ──JDBC──▶ postgres:5432/meterflow · ──Redis──▶ redis:6379
```

- **Synchronous (REST):** clients → ingestion API only. The worker
  has no business API.
- **Asynchronous (Kafka):** `usage-events` is the boundary between
  ingestion and aggregation in async mode. At-least-once delivery;
  idempotency is by `(transaction_id, subject)` at ingest and by
  the `aggregation_processed` marker at the worker.
- **No gateway, no service mesh.** The dashboard calls the app
  directly. Service discovery is DNS.

## Scaling

| Deployable | Scale by | How |
|---|---|---|
| `meterflow-app` | Ingest rate, query load | Replicas; Kafka consumer concurrency 3; Redis token bucket per API key |
| `aggregation-worker` | Aggregate lag / event volume | Replicas + listener concurrency 3 (its own thread pool — the bulkhead) |

## Failure modes across the boundary

| Failure | Behaviour |
|---|---|
| Worker down (async mode) | Aggregates lag; ingest keeps accepting (raw events persist). Queries show stale aggregates; the lag metric grows; no usage is lost |
| Worker slow | Same as down, but partial: lag grows, then drains |
| Kafka down | REST ingest still works in sync mode; in async mode the after-commit publish fails, `meterflow.aggregation.publish_failed` fires, and the reconciliation query catches the gap |
| Postgres down | Both deployables down (shared DB — the honest cost of ADR-0010's one-database decision) |
| Redis down | Ingest fails open to the Postgres unique constraint (ADR-0002); rate limiting fails open (ADR-0005) |

## Run shapes

```bash
docker compose up --build            # default: one process, sync aggregation
docker compose -f docker-compose.yml -f docker-compose.split.yml \
    --profile split up --build       # split: app + aggregation-worker
```

Kubernetes manifests for both deployables are in `k8s/`.
