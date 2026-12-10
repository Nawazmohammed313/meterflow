-- meterflow reconciliation — aggregates vs raw events.
-- Run against Postgres:  psql $DATABASE_URL -f scripts/reconcile.sql
-- Or with docker compose: docker compose exec postgres psql -U meterflow -d meterflow -f /dev/stdin < scripts/reconcile.sql
-- Expected result on a healthy system: zero rows from query 3 (no diffs),
-- zero rows from query 4 (no duplicate transaction_ids).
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
