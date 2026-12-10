# ADR-0010: Service boundaries — ingestion, aggregation, entitlement

- Status: Accepted
- Date: 2026-12-10
- Extends: ADR-0008 (one Postgres per service)

## Context

meterflow has three concerns with different profiles: ingestion
(high-volume, spiky, latency-sensitive, must never lose an event),
aggregation (compute over windows, commutative upserts, can lag by
seconds), and entitlements/credits (money-adjacent, reads aggregates,
must never over-charge). They currently run in one Spring Boot
process, in one transaction per event (ADR-0007). The question is
which concern becomes a separately deployable service, when, and
what the split point is.

The governing rule is the same as the sibling projects': **a split
must be justified by a difference in scaling, failure isolation, or
data model — not by the shape of the code.** A package boundary is
not a service boundary.

## Decision — the service map

| # | Deployable | Owns | Data | Scales with |
|---|---|---|---|---|
| 1 | `meterflow-app` (ingestion + query API) | REST/Kafka ingest, validation, dedup, raw events, usage/entitlement queries | Postgres `meterflow` (`usage_events`, `entitlements`, `credit_ledger`, `billable_metrics`) | Ingest rate, interactive queries |
| 2 | `aggregation-worker` (split shape only) | Windowed aggregation + entitlement application, consumed from Kafka | Same Postgres `meterflow` today (see below); owns `aggregated_usage` + `aggregation_processed` tables | Event volume / aggregate lag |
| 3 | `dashboard` | Read-only operator UI | None | Operator sessions |

Fleet size: **1 backend service in the default shape, 2 in the split
shape.** Ingestion, aggregation, and entitlement are separate
concerns in one service by default — and the aggregation worker is a
second deployable of the same codebase, not a rewrite, when the split
trigger fires (ADR-0011).

### What is split, and why: aggregation (and only aggregation)

Aggregation is the split point because it is the only concern whose
failure mode is "lag", not "loss": an aggregate that is seconds late
is still correct (SUM/COUNT/MAX are commutative; windows are keyed by
`occurred_at`, not arrival time), while an ingestion failure is a lost
or duplicated event. Moving aggregation out of the ingest path:

- **Scaling:** ingest latency stops including aggregate upserts; the
  worker scales on event volume independently of the ingest API.
- **Failure isolation:** a slow aggregate upsert (lock contention on
  a hot window row) no longer blocks ingest responses or holds the
  ingest transaction open.
- **Data model:** the worker owns `aggregated_usage` and the
  `aggregation_processed` dedup table; the ingest path owns
  `usage_events`. Ownership is by table, enforced by code review,
  in one database today (see below).

### What stays in the ingestion service, and why

| Concern | Why it stays | Extraction trigger |
|---|---|---|
| Ingestion (validation, dedup, raw-event persist) | It is the correctness root: the `(transaction_id, subject)` unique constraint is the exactly-once guarantee. Splitting it from the raw-event write would put the dedup key in another service's transaction. | Never, on its own — ingestion *is* the service. |
| Entitlements / credits | Credit decisions read period-to-date aggregates and write the append-only `credit_ledger` in the same transaction as the aggregation update. In sync mode that atomicity is the correctness story (ADR-0007). In async mode entitlement moves *with* the worker (it runs after aggregation in the worker's transaction), it does not become a third service. | A credit service only if credit decisions need different scaling or a different store — and then the split point is the `credit_ledger` boundary with the outbox as the migration path (ADR-0008). |
| Query API (usage, entitlements, metrics) | Reads of the tables the service owns; no scaling difference from ingestion today. | Read volume diverging (read replicas / a query service). |

### Data: one database, table ownership, and the honest limit

Both deployables use the **same Postgres database** in v0.1.1. That
is a deliberate, documented deviation from database-per-service, and
it is the reason the worker is a *deployable* split rather than a
full service split:

- The ingest transaction (raw event + dedup) and the worker
  transaction (aggregates + credits + processed marker) never span
  each other, so no distributed transaction is needed — but the
  worker's entitlement step *reads* the aggregates it just wrote,
  which is only atomic if both live in one database.
- The migration path to database-per-service is named, not hidden:
  when the worker gets its own database, the `aggregated_usage`
  table moves with it, entitlement reads become an API call to the
  worker (with the lag that implies — see ADR-0011), and the
  `aggregation_processed` table is the dedup that makes the move
  safe. Until that trigger fires, a second database buys
  operational cost and loses the atomicity that makes credits
  reconcilable.

### Communication

- **Synchronous (REST):** clients → ingestion API only. The worker
  exposes no business API; its HTTP surface is health/metrics.
- **Asynchronous (Kafka):** `usage-events` is the boundary. In sync
  mode the ingest path applies aggregation inline and the topic is
  an input channel (external producers). In async mode the ingest
  path publishes each accepted event to `usage-events` after its
  transaction commits, and the worker (consumer group
  `meterflow-aggregation`) applies aggregation + entitlement.
  `usage-events-dlq` is the poison-event channel for both groups.
- **No gateway, no service mesh.** The dashboard calls the app
  directly; the worker is addressed only by health/metrics scrapes.
  Service discovery is DNS (`aggregation-worker:8081`).

### Deployment and operations (per deployable)

Each deployable has its own Compose service, its own K8s Deployment
(+ Service for scraping), its own health/readiness endpoints, and
its own Prometheus scrape job. Both run the same image with a
different role selected by env (`METERFLOW_AGGREGATION_MODE=async`
for the worker; the app runs the same mode flag so it knows to
publish instead of applying inline). The worker is a separate
process with a separate Kafka listener container factory
(concurrency 3, its own thread pool) — the bulkhead between ingest
threads and aggregation threads.

## Alternatives considered

- **Split all three concerns into three services now (rejected):**
  entitlement's correctness depends on reading aggregates in the
  same transaction as the credit write; splitting it now converts
  that into eventual consistency for money-adjacent decisions, with
  no scaling evidence to justify it.
- **Kafka Streams / Flink for aggregation now (rejected):** the
  right end state at very high volume (ADR-0003), but a new runtime
  for a workload the Postgres upsert handles. The worker preserves
  the upsert contract (one row per window, atomic increment), so a
  Streams job can replace it later without changing producers.
- **Stay one process forever (rejected as the end state):** ingest
  latency includes aggregate upserts today (ADR-0007); the split
  point is implemented and gated, not just imagined.

## Consequences

- Default run is unchanged: one process, sync aggregation, one
  transaction per event. The split is opt-in
  (`docker-compose.split.yml`, profile `split`).
- The worker's dedup contract (`aggregation_processed`, PK on
  `transaction_id`) is what makes async aggregation safe under
  at-least-once delivery: a redelivered event re-applies nothing.
- Entitlement correctness in async mode depends on worker lag; the
  lag is a metric (`meterflow.aggregation.async.*`) with an alert
  threshold, not an assumption. See ADR-0011.
