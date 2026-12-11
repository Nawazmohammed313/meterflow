# meterflow — data model

Source: Flyway migrations `src/main/resources/db/migration/` (V1–V6).
The schema is the contract: where the docs and the SQL disagree, the SQL
wins and the docs are wrong — fix the docs. The entity classes in
`src/main/java/com/meterflow/model/` mirror these tables.

Money and quantities are `NUMERIC(19,4)` — never floating point near
billable values. All timestamps are `TIMESTAMPTZ`.

## Tables

### `billable_metrics`
What can be metered, and how it rolls up. Seeded in V1 with
`api_calls` (SUM), `tokens_used` (SUM), `active_seats` (MAX).

| Column | Type | Notes |
| --- | --- | --- |
| `id` | BIGINT identity PK | |
| `name` | VARCHAR(128) UNIQUE | e.g. `api_calls` |
| `description` | VARCHAR(512) | |
| `aggregation_type` | VARCHAR(16), default `SUM` | `SUM`, `COUNT`, `MAX` |
| `unit` | VARCHAR(64) | e.g. `calls`, `tokens` |
| `active` | BOOLEAN, default true | Inactive metrics reject new events |

### `usage_events` — the immutable source of truth
One row per accepted usage event. Rows are never updated or deleted
in the app; retention is a separate, explicit cleanup (see the
`received_at` index below). Every aggregate and every credit movement
must be re-derivable from this table.

| Column | Type | Notes |
| --- | --- | --- |
| `id` | BIGINT identity PK | |
| `transaction_id` | VARCHAR(255) | Client idempotency key (≤ 255 chars, Stripe's limit; V6) |
| `subject` | VARCHAR(128) | Who the usage belongs to |
| `type` | VARCHAR(128) | Billable metric name |
| `value` | NUMERIC(19,4) | `>= 0` (validated in the API) |
| `occurred_at` | TIMESTAMPTZ | When the usage happened (client clock) |
| `received_at` | TIMESTAMPTZ, default now() | When meterflow saw it |
| `ingested_at` | TIMESTAMPTZ, default now() | Pre-ingestion edge stamp (V4): captured once before validation, before the fast/slow paths split; what the two paths reconcile on (ADR-0017) |
| `source` | VARCHAR(16), default `REST` | `REST` or `KAFKA` |
| `properties_json` | TEXT | Free-form event attributes |

**Constraint that matters:** `UNIQUE (transaction_id, subject)` is
the idempotency guarantee — not Redis. Redis is a fast-path cache;
a cache flush can never re-enable double-counting (ADR-0002).

Indexes: `(subject, occurred_at)`, `(type, occurred_at)`,
`(subject, type, occurred_at)` (V3), `(received_at)` (V3, retention scans),
`(subject, ingested_at)` (V4, reconciliation scans).

### `aggregated_usage` — the billing read model
Windowed aggregates. Upserted, never appended: one row per
(subject, metric, window, window_start).

| Column | Type | Notes |
| --- | --- | --- |
| `subject`, `metric_name` | VARCHAR(128) | |
| `window_type` | VARCHAR(16) | `FIVE_MINUTE` (durable slow path, ADR-0015), `HOURLY`, `DAILY` |
| `window_start`, `window_end` | TIMESTAMPTZ | Half-open window `[start, end)` |
| `sum_value` | NUMERIC(19,4) | Running sum for the window |
| `event_count` | BIGINT | Events folded into the window |
| `max_value` | NUMERIC(19,4), nullable | For `MAX` metrics (e.g. seats) |
| `updated_at` | TIMESTAMPTZ | Last upsert |

**Constraint:** `UNIQUE (subject, metric_name, window_type, window_start)`
makes the upsert safe under concurrent ingest. Index:
`(subject, window_start)` — the usage query is a single indexed
lookup and never scans raw events.

### `entitlements`
Prepaid-credit position per (subject, metric). `credit_balance` is a
**cached total**; the truth is `credit_ledger` (below). If they
disagree, the ledger wins — see `docs/runbooks/incident.md` §5.

| Column | Type | Notes |
| --- | --- | --- |
| `subject`, `metric_name` | VARCHAR(128) | `UNIQUE (subject, metric_name)` |
| `included_units` | NUMERIC(19,4) | Units included per period |
| `overage_price_per_unit` | NUMERIC(19,6), nullable | Price of one unit over the inclusion |
| `credit_balance` | NUMERIC(19,4) | Cached total of the ledger |
| `period_start`, `period_end` | TIMESTAMPTZ | Current billing period |

### `credit_ledger` — append-only
One row per credit movement (top-up, debit for usage, overage flag).
No `UPDATE`/`DELETE` in the app. The opening-balance seed in V1
inserts the `TOP_UP` row for `customer-acme` ($50.00) so the invariant
`credit_balance = SUM(credit_ledger.amount)` holds from the start
(checked by `scripts/reconcile.sql`, query 4).

| Column | Type | Notes |
| --- | --- | --- |
| `subject`, `metric_name` | VARCHAR(128) | |
| `amount` | NUMERIC(19,4) | Negative = debit (usage consumed) |
| `balance_after` | NUMERIC(19,4) | Balance after this movement |
| `type` | VARCHAR(32) | `TOP_UP`, `DEBIT`, `OVERAGE_EXCEEDED` |
| `reference_transaction_id` | VARCHAR(255), nullable | Links a debit to its event |
| `previous_hash` | VARCHAR(64), nullable | Previous row's `entry_hash` for this (subject, metric), or `GENESIS` (V5, ADR-0017) |
| `entry_hash` | VARCHAR(64), nullable | SHA-256 of this row's fields + `previous_hash` (V5). Null for rows written before the chain existed |
| `created_at` | TIMESTAMPTZ | |

Index: `(subject, created_at)` and `(subject, metric_name, created_at)` (V3).

### `aggregation_processed` (V2)
Dedup marker for the async aggregation worker (ADR-0011): one row
per `transaction_id` the worker has applied, written in the same
transaction as the aggregation upserts, so a Kafka redelivery
applies nothing. `transaction_id` is the PK (VARCHAR(255) since V6).

### `dlq_events` (V3)
Durable dead-letter queue. Kafka's `usage-events-dlq` topic is the
transport; this table is the ops work queue — queryable, countable,
replayable one event at a time. **Rows are never deleted**; the DLQ
is an audit trail. `status` is `PENDING` or `REPLAYED`.

| Column | Type | Notes |
| --- | --- | --- |
| `id` | BIGINT identity PK | |
| `transaction_id`, `subject` | VARCHAR(255) | Identity of the failed event |
| `payload_json` | TEXT | Original event payload |
| `error_message` | TEXT, nullable | Why it failed |
| `source_topic` | VARCHAR(128) | Topic it came from |
| `status` | VARCHAR(16), default `PENDING` | `PENDING` / `REPLAYED` |
| `created_at`, `replayed_at` | TIMESTAMPTZ | `replayed_at` null until replayed |

Indexes: `(status, created_at)`, `(transaction_id, subject)`.

## Invariants (enforced by constraints, not just code)

1. **Exactly-once counting:** `usage_events (transaction_id, subject)`
   UNIQUE + `aggregation_processed.transaction_id` PK.
2. **Aggregates reconcile:** every `aggregated_usage` row re-derives
   from `usage_events` for its window (`scripts/reconcile.sql`).
3. **Credits reconcile:** `entitlements.credit_balance =
   SUM(credit_ledger.amount)` per (subject, metric).
4. **Ledger is append-only:** no update/delete path exists in the app.
5. **Ledger is hash-chained:** every row written since V5 commits to
   the previous row for its (subject, metric); verification
   (`GET /api/v1/reconciliation/ledger/{subject}`) reports the first
   break instead of hiding it.

## What is deliberately not here

- **No per-tenant partitioning.** Subjects are the isolation unit
  (tenant-scoped subjects via `@tenantAuthorization`); there is no
  Postgres RLS in meterflow. Full multi-tenant RLS is demonstrated in
  the sibling project centledger — see `PORTFOLIO.md`.
- **No ClickHouse tables.** ClickHouse is an optional sink
  (ADR-0004); the default aggregates live in Postgres.
