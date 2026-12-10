# ADR-0011: The aggregation split point — sync to async worker

- Status: Accepted (implemented, gated; default is sync)
- Date: 2026-12-10
- Parent: ADR-0010 (service boundaries)

## Context

ADR-0003 decided incremental aggregation over batch rollups, and
ADR-0007 decided synchronous aggregation inside the ingest
transaction. Both were right at the time: one transaction per event
is the simplest correct design. The split point — the moment
aggregation leaves the ingest path — is when ingest latency or
aggregate-upsert contention, not volume alone, makes the synchronous
step the bottleneck. This ADR implements that split point so it is a
configuration change, not a rewrite, when the trigger fires.

## Decision

### The mode flag

`meterflow.aggregation.mode` (`sync` | `async`, default `sync`):

- **sync (default):** unchanged behaviour. `EventIngestionService`
  persists the raw event, applies aggregation, and applies
  entitlement in one transaction (ADR-0007).
- **async:** the ingest path persists the raw event and returns —
  no aggregation, no entitlement inline. After the transaction
  commits, the event is published to `usage-events`; the
  `aggregation-worker` (consumer group `meterflow-aggregation`)
  applies aggregation + entitlement. The worker is a second
  deployable of the same image (Compose profile `split`, K8s
  Deployment `aggregation-worker`).

### The worker contract

- **Dedup:** `aggregation_processed` (`transaction_id` PK,
  migration `V2__aggregation_processed.sql`). The worker checks the
  marker, applies aggregation + entitlement, then records the
  marker — all in one transaction. A Kafka redelivery finds the
  marker and applies nothing. Without the marker, the upsert would
  double-count on redelivery (SUM is not idempotent by itself);
  the marker is what makes at-least-once delivery safe here.
- **Ordering:** per-subject ordering is preserved — the topic is
  keyed by `subject`, the worker's listener concurrency is 3 with
  one thread per partition, and SUM/COUNT/MAX are commutative, so
  cross-partition order cannot change a result.
- **Entitlement moves with aggregation:** the worker applies
  entitlement *after* aggregation in its own transaction, reading
  the aggregates it just wrote. Entitlement never runs in the ingest
  path in async mode, because it reads period-to-date aggregates —
  reading them from the ingest path would mean reading stale
  aggregates and charging the wrong amount.
- **Failure:** a worker failure publishes to `usage-events-dlq`
  (via the shared `DeadLetterPublisher`) and acks, exactly like the
  ingest consumer — one bad record never stalls the partition.
  Replay is the DLQ runbook, not an automatic loop.
- **Bulkhead:** the worker uses its own listener container factory
  (`aggregationKafkaListenerContainerFactory`, concurrency 3), so
  aggregation threads and ingest threads are separate pools.

### The publish step, and its honest gap

In async mode the ingest path publishes with
`TransactionSynchronizationManager.registerSynchronization(afterCommit
→ kafkaTemplate.send(...))` — the publish happens only after the
database transaction commits, so a worker can never process an event
whose raw row does not exist. The residual gap is the same dual-write
shape centledger documents in its ADR-0005: if the process crashes
between commit and publish, the event is persisted but never
aggregated. That is bounded and detectable — the reconciliation query
(`scripts/reconcile.sql`, raw events vs aggregates) catches it, and
the `meterflow.aggregation.publish_failed` counter fires on a failed
send — but it is a real gap. The fix is the transactional outbox
(write the publish intent in the ingest transaction, relay it
afterwards), which is the documented follow-up; it was not built
here because the sync default never needs it, and the async path is
opt-in. Until the outbox lands, async mode is the documented
migration path, and the README says so.

### Metrics (new)

- `meterflow.aggregation.async.applied` — events aggregated by the worker.
- `meterflow.aggregation.async.duplicate` — redeliveries absorbed by the marker.
- `meterflow.aggregation.publish_failed` — after-commit publishes that failed.
- Worker lag is observable as the gap between `meterflow.events.ingested`
  and `meterflow.aggregation.async.applied`; alert on it growing, not
  on its absolute value.

## Alternatives considered

- **Publish before the DB commit (rejected):** the worker could
  aggregate an event whose raw row then fails to persist — the
  aggregates would say usage happened that the audit trail cannot
  show. After-commit ordering is strictly better: the failure mode
  is "late", never "phantom".
- **Outbox now (deferred, not rejected):** the right end state for
  the async path (same pattern ledgerflow already uses). Deferred
  because the sync default does not need it and the async path is
  opt-in; building it now would add a table, a relay, and a failure
  mode to a path nobody runs by default.
- **A separate aggregation database now (rejected):** see ADR-0010 —
  the worker's entitlement step needs aggregates and credits in one
  transaction. The database split follows the service split, it does
  not lead it.

## Consequences

- The split point is code, not prose: flip
  `METERFLOW_AGGREGATION_MODE=async`, run the worker, and
  aggregation leaves the ingest path. Flip it back and it returns.
- Sync mode is byte-for-byte the old behaviour; async mode trades
  the single-transaction atomicity for ingest latency and
  independent scaling, with the trade stated in this ADR and in the
  README, not hidden.
- The worker is covered by unit tests (`AggregationWorkerTest`,
  mock-based, no Kafka/Postgres); the publish-after-commit branch
  is covered by construction (existing ingestion tests still pass
  in sync mode) and by the reconciliation query in async mode.
