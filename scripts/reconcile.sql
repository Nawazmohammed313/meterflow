-- meterflow reconciliation — aggregates vs raw events.
-- Run against Postgres:  psql $DATABASE_URL -f scripts/reconcile.sql
-- Or with docker compose: docker compose exec postgres psql -U meterflow -d meterflow -f /dev/stdin < scripts/reconcile.sql
-- Expected result on a healthy system: zero rows from query 1 (no
-- duplicate transaction_ids), query 3 (no aggregate diffs), query 4
-- (no balance diffs), and query 6 (no unchained rows after the first
-- chained entry per ledger). Query 5 counts late-arriving events; a
-- non-zero count is normal — it is the population the slow path exists
-- to absorb — but a sudden jump deserves a look.
-- The same checks are available over HTTP (GET /api/v1/reconciliation
-- and GET /api/v1/reconciliation/ledger/{subject}); this file is the
-- SQL form, for an operator with psql and no running app.
-- All data in this repo is synthetic demo data.

-- 1. Duplicate transaction_ids (should be zero rows; the unique
--    constraint on (transaction_id, subject) prevents them).
SELECT transaction_id, subject, COUNT(*) AS occurrences
FROM usage_events
GROUP BY transaction_id, subject
HAVING COUNT(*) > 1;

-- 2. Raw-event sums per subject / metric / hour (the ground truth).
SELECT subject, type AS metric,
       date_trunc('hour', occurred_at) AS window_start,
       SUM(value) AS raw_sum, COUNT(*) AS raw_count
FROM usage_events
GROUP BY subject, type, date_trunc('hour', occurred_at)
ORDER BY subject, metric, window_start;

-- 3. Diff: hourly aggregate vs raw events (should be zero rows).
--    Replace the subject filter to scope to one customer.
WITH raw AS (
    SELECT subject, type AS metric,
           date_trunc('hour', occurred_at) AS window_start,
           SUM(value) AS raw_sum, COUNT(*) AS raw_count
    FROM usage_events
    GROUP BY subject, type, date_trunc('hour', occurred_at)
)
SELECT r.subject, r.metric, r.window_start,
       r.raw_sum, a.sum_value AS agg_sum,
       r.raw_count, a.event_count AS agg_count
FROM raw r
LEFT JOIN aggregated_usage a
  ON a.subject = r.subject
 AND a.metric_name = r.metric
 AND a.window_type = 'HOURLY'
 AND a.window_start = r.window_start
WHERE a.sum_value IS DISTINCT FROM r.raw_sum
   OR a.event_count IS DISTINCT FROM r.raw_count;

-- 4. Credit balance vs ledger (should be zero rows).
--    Balance = sum of ledger rows; the entitlements row caches that total.
SELECT e.subject, e.metric_name,
       e.credit_balance AS cached_balance,
       COALESCE(SUM(l.amount), 0) AS ledger_sum
FROM entitlements e
LEFT JOIN credit_ledger l
  ON l.subject = e.subject AND l.metric_name = e.metric_name
GROUP BY e.subject, e.metric_name, e.credit_balance
HAVING e.credit_balance IS DISTINCT FROM COALESCE(SUM(l.amount), 0);

-- 5. Late-arriving events, by pre-ingestion timestamp metadata
--    (ADR-0017): occurred_at inside the last hour, but the edge stamp
--    ingested_at outside it. These are the events the 5-minute slow
--    path absorbed after the fast path's 30-second window had closed.
--    A row here is not a failure — it is the delayed-event population.
SELECT subject, type AS metric,
       date_trunc('hour', occurred_at) AS window_start,
       COUNT(*) AS late_events,
       MAX(ingested_at) AS max_ingested_at
FROM usage_events
WHERE occurred_at >= NOW() - INTERVAL '1 hour'
  AND (ingested_at < date_trunc('hour', occurred_at)
       OR ingested_at >= date_trunc('hour', occurred_at) + INTERVAL '1 hour')
GROUP BY subject, type, date_trunc('hour', occurred_at)
ORDER BY subject, metric, window_start;

-- 6. Ledger hash-chain coverage (ADR-0017): rows written after the
--    chain exists must carry previous_hash/entry_hash. Rows with NULL
--    hashes after the first chained entry of their ledger would mean a
--    writer bypassed the chain — investigate, do not delete.
--    (Full chain verification — recomputing every SHA-256 link — is
--    GET /api/v1/reconciliation/ledger/{subject}; SQL cannot do it
--    without the pgcrypto extension, which this stack does not assume.)
SELECT subject, metric_name, COUNT(*) AS unchained_rows_after_first_chained
FROM credit_ledger l
WHERE l.entry_hash IS NULL
  AND EXISTS (
      SELECT 1 FROM credit_ledger c
      WHERE c.subject = l.subject AND c.metric_name = l.metric_name
        AND c.entry_hash IS NOT NULL AND c.id < l.id)
GROUP BY subject, metric_name;
