# ADR-0017: Reconciliation by pre-ingestion timestamp + hash-chained ledger

- Status: Accepted
- Date: 2026-12-10
- Parent: ADR-0014 (Stripe model), ADR-0011 (aggregation split point)

## Context

Two copies of the same stream will disagree — that is not a bug, it
is the reason reconciliation exists. Stripe runs its usage pipeline
active-active in two regions and restores consistency with event
metadata: "a standardised timestamp generated *before* the two Flink
apps, plus event type/source, so the two streams can be
compared/reconciled when one lags". Stripe's Ledger adds the second
half: money movement is immutable and append-only, corrections are
revert + reprocess, and a clearing account that does not zero out
proves a transaction is missing, late, or wrong.

meterflow has two copies (fast path / slow path, ADR-0015) and one
ledger (the credit ledger). Before this ADR it had a reconciliation
query (`scripts/reconcile.sql`, aggregates vs raw events) but no
shared timestamp the two paths could be compared on — `occurred_at`
is the client's clock and `received_at` is a database default at
insert time — and its ledger rows were append-only but not chained,
so a deleted or edited row was undetectable except by the balance
invariant.

## Decision

### Pre-ingestion timestamp

- `ingested_at` is stamped once in `EventIngestionService.ingest`,
  before validation, before the fast/slow paths split, and persisted
  on the `usage_events` row (Flyway V4, backfilled from
  `received_at`). It travels across Kafka in the
  `x-meterflow-ingested-at` record header so the aggregation worker's
  copy carries the edge's stamp, and the fast path is fed the same
  stamped event.
- `ReconciliationService.reconcileWindow` re-derives SUM/COUNT from
  raw events for a window (ground truth) and compares the durable
  5-minute slow-path aggregates and the still-open fast-path windows
  against it. It also counts late arrivals — events whose
  `occurred_at` is inside the window but whose `ingested_at` is
  outside it — and reports the newest `ingested_at` seen as the
  watermark a second pipeline copy would compare against.
- The endpoint (`GET /api/v1/reconciliation`) and
  `scripts/reconcile.sql` (queries 5–6) are the same checks in two
  forms. Both only *report*: matched / mismatched / missing. Neither
  repairs anything — a reconciliation that silently auto-fixed would
  destroy the audit trail it exists to protect. Repair is replay from
  raw events or the DLQ runbook, by an operator.

### Hash-chained ledger

- Every new `credit_ledger` row stores `previous_hash` (the previous
  row's `entry_hash` for the same subject + metric, or `GENESIS` for
  the first chained row) and `entry_hash` (SHA-256 over the row's
  fields plus `previous_hash`) — see `ledger/LedgerHashChain`
  (Flyway V5). `EntitlementService` chains each write in the same
  transaction as the balance update.
- `GET /api/v1/reconciliation/ledger/{subject}` replays a ledger in
  id order and reports the first break: a recomputed hash that
  differs, or a `previous_hash` that does not equal the previous
  chained row's hash. Rows written before the chain existed (the V1
  seed row) have null hashes and are skipped, not failed.

## Honest limits

- The chain is tamper-*evidence*, not tamper-*proof*: it detects a
  change, it does not prevent one, and it is only as trustworthy as
  the database access controls around the table.
- Two concurrent writers for the same (subject, metric) can read the
  same previous hash and fork the chain. Verification reports the
  fork instead of hiding it. Serialising writers (e.g. a per-subject
  lock, or the same-subject partition ordering the async path already
  gives) is a documented follow-up.
- The fast-path comparison only covers windows that are still open:
  evicted windows are reported as "not comparable", not as zero.
  That is the fast path working as designed (ADR-0015), not a gap in
  the check.

## Alternatives considered

- **Reconcile only in SQL (kept, not replaced):**
  `scripts/reconcile.sql` remains the operator's psql form of the
  same checks. The service exists because the fast path lives in
  process memory — SQL cannot see it — and because the hash chain
  needs SHA-256 recomputation, which this stack does not assume
  `pgcrypto` for.
- **Full double-entry ledger with clearing accounts (deferred):**
  Stripe's clearing-account proof ("find the clearing accounts with
  nonzero balance") is the stronger invariant, and the sibling
  project ledgerflow implements the double-entry form. meterflow's
  credit ledger is a single-sided balance ledger (debits + top-ups);
  the hash chain plus the balance invariant
  (`credit_balance = SUM(amount)`) is the proportionate check for a
  metering service that takes no money itself.
- **Auto-repair on mismatch (rejected):** see above. A mismatch is
  evidence; deleting the evidence to make the check pass is the one
  failure this ADR exists to prevent.
