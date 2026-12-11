# Event contracts

## Kafka topics

| Topic | Partitions | Key | Value | Producer | Consumer |
| --- | --- | --- | --- | --- | --- |
| `usage-events` | 3 | `subject` | `UsageEventRequest` (JSON) | Client / SDK, or the REST path's future publisher | `KafkaEventConsumer` (`meterflow-ingestion` group, concurrency 3) |
| `usage-events-dlq` | 1 | `subject` | `UsageEventRequest` (JSON) | `DeadLetterPublisher`, on ingest failure only | Human / replay runbook — no automatic consumer |

Keying by `subject` gives ordering per customer and parallelism across
customers. The producer is configured idempotent (`enable.idempotence=true`,
`acks=all`); see `config/KafkaConfig.java`.

## Event schema — `UsageEventRequest`

CloudEvents-style envelope, JSON over both REST and Kafka (same type,
same validation, same service):

```json
{
  "transaction_id": "txn-demo-0001",
  "subject": "customer-acme",
  "type": "api_calls",
  "value": 42,
  "occurred_at": "2026-12-09T18:00:00Z",
  "properties": {"endpoint": "/v1/search", "region": "us-east-1"}
}
```

| Field | Type | Required | Meaning |
| --- | --- | --- | --- |
| `transaction_id` | string, ≤255 | yes | **Idempotency key.** Client-supplied; a retry reuses it. Dedup key is `(transaction_id, subject)`. 255 is Stripe's `Idempotency-Key` limit (ADR-0014). |
| `subject` | string, ≤128 | yes | Billable entity, e.g. `customer-acme`. Also the Kafka key and the tenancy scope (see `docs/security.md`). |
| `type` | string, ≤128 | yes | Metric name, e.g. `api_calls`, `tokens_used`, `active_seats`. Must match a `BillableMetric` to be priced; unknown types are still aggregated, never dropped. |
| `value` | decimal, ≥ 0 | yes | Billable quantity for this event. |
| `occurred_at` | ISO-8601 instant | yes | When the usage happened. Windows are derived from this, not arrival time, so late events land in the right window. |
| `properties` | object | no | Free-form context (endpoint, region, model). Stored as JSON text; never used for billing. |

Validation failures on REST are `400` with the field-level envelope
from `GlobalExceptionHandler`. On Kafka, a record that throws during
ingest goes to the DLQ (see `docs/runbooks/dlq-replay.md`).

## Edge envelope — `ingested_at` (ADR-0017)

The ingest payload above is the *value*; the edge adds metadata
around it. `ingested_at` is stamped once in
`EventIngestionService.ingest`, before validation, before the fast
path and the slow path split — it is when the edge first saw the
event, and it is what the two paths are reconciled on. It is not
`occurred_at` (the client's clock) and not `received_at` (the
database default at insert time).

On the async path the stamp travels in the Kafka record header
`x-meterflow-ingested-at` (ISO-8601); the value stays the plain
`UsageEventRequest`, so external producers are unaffected, and the
aggregation worker restores the stamp onto its copy. A record without
the header (anything not published by this service's ingest path)
falls back to the worker's receipt time — the event is still
aggregated; only its stamp is weaker.

## Ingestion state machine

```
                ┌─────────────────────────┐
                │  (transaction_id,       │
                │   subject) unseen       │
                └───────────┬─────────────┘
                            │ ingest (stamp ingested_at first)
                ┌───────────▼─────────────┐
                │  ACCEPTED               │──▶ raw event persisted
                │  202 (REST)             │──▶ fast path fed (30s windows)
                └───────────┬─────────────┘──▶ 5-min + hourly + daily aggregates
                            │                  updated (or published for the
                            │                  worker in async mode)
                            │               ──▶ credits debited / overage flagged
                            │                  (priced from the pricing stream
                            │                  at occurred_at — ADR-0016)
              retry, same   │  Redis SETNX hit, or
              transaction_id│  Postgres unique-constraint violation
                            ▼
                ┌─────────────────────────┐
                │  DUPLICATE              │
                │  200 (REST)             │──▶ nothing counted again
                └─────────────────────────┘
```

There is no other terminal state for an accepted event: raw events are
immutable, aggregates only move forward via the upsert, and credit
movements are append-only ledger rows.

## Credit / entitlement states

```
  usage ≤ included units        → free, no ledger row
  usage > included, credits ≥ charge
                                → DEBIT ledger row, balance -= charge
  usage > included, credits < charge
                                → OVERAGE_EXCEEDED ledger row, balance unchanged,
                                  usage still counted (never dropped)
  top-up (POST /entitlements/{subject}/{metric}/top-up)
                                → TOP_UP ledger row, balance += amount
```

## REST contracts

| Endpoint | Success | Duplicate / error |
| --- | --- | --- |
| `POST /api/v1/events` | `202` + `{"transactionId","status":"ACCEPTED","subject","metric"}` | `200` + `"status":"DUPLICATE"`; `400` validation; `429` + `Retry-After` |
| `POST /api/v1/events/batch` | `202` + per-event result list (max 100) | `400` if > 100 events |
| `GET /api/v1/usage/{subject}?metric=&window=HOURLY\|DAILY\|FIVE_MINUTE&from=&to=` | `200` + array of `AggregatedUsage` rows | `400` on bad window/dates |
| `GET /api/v1/usage/fast/{subject}?metric=` | `200` + array of open 30-second fast-path windows (ADR-0015) | `200` + `[]` when nothing is still open — never bill from this |
| `GET /api/v1/reconciliation?subject=&metric=&from=&to=` | `200` + `ReconciliationReport` (raw vs slow vs fast) | `400` if `from` is not before `to` |
| `GET /api/v1/reconciliation/ledger/{subject}?metric=` | `200` + `LedgerVerification` (hash chain holds or first break) | — |
| `GET /api/v1/entitlements/{subject}` | `200` + entitlements (incl. `creditBalance`) | `200` + `[]` if none |
| `POST /api/v1/entitlements/{subject}/{metric}/top-up` | `200` + updated entitlement | `400` if amount ≤ 0; `400` if no entitlement |

## Schema evolution rules

- New fields are optional; never rename or remove a field in place.
- A breaking change needs a new topic version or a new API version
  (`/api/v2/…`), not a silent change to `v1`.
- `transaction_id` semantics never change: it is the dedup key forever.
- Consumers ignore unknown fields and unknown `type` values (log and
  skip, never crash) — the forward-compatibility rule that makes
  optional-field additions safe.

## Correlation propagation (ADR-0012)

Every HTTP request gets an `X-Correlation-Id` (generated, or echoed
from the caller) by `CorrelationIdFilter`, and it travels in MDC
through the ingest path. The Kafka consumer restores the correlation
id from the record headers into MDC, so one id links the producer's
log, the Kafka record, and the consumer's ingest logs. The trace id
is separate: OpenTelemetry spans (`traceId`/`spanId` in the log
pattern) cover the in-process and Kafka-client hops.

## Where synchronous REST is the right choice (ADR-0012)

Events are used where fan-out adds value; the synchronous call is
kept where the caller needs the answer now:

| Flow | Choice | Why |
|---|---|---|
| Usage ingest write | **Sync REST** | The producer needs the 202/duplicate answer before moving on; Postgres is the system of record (ADR-0001) |
| Credit debit in the ingest transaction | **Sync** | The debit must be atomic with the event write — an async debit could double-charge or lose the charge |
| Usage queries | **Sync REST** | A read has no fan-out; the query reads windowed aggregates, never raw events |
| Kafka ingest (`usage-events`) | **Async via Kafka** | A second ingest path for producers that publish directly; dedup on `transaction_id` makes redelivery safe |
| Async aggregation mode | **Async** | See ADR-0011 — the split point where aggregation moved off the ingest path |

The rule: if the caller needs to know whether it worked, it is
synchronous; if other systems need to know that it happened, it is
an event.
