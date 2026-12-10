# Runbook — incidents: ingestion down, duplicates suspected, aggregates wrong

## 1. Ingestion returning 5xx / Kafka consumer stalled

Symptoms: `POST /api/v1/events` returns 500, or `usage-events` lag grows.

1. Check health and dependencies:
   ```bash
   curl http://localhost:8080/actuator/health
   docker compose ps
   docker compose logs --tail=100 app
   ```
2. Check Postgres, Kafka, Redis individually (compose healthchecks):
   `pg_isready`, `kafka-topics.sh --list`, `redis-cli ping`.
3. If Redis is down, ingestion should still work (rate limiter fails
   open, dedup falls back to the Postgres unique constraint) — expect
   higher latency, not errors. If Postgres is down, ingestion fails:
   do not retry blindly from producers; events stay in the Kafka topic
   (retention-bounded) and in client retry queues.
4. After recovery, check for duplicates with `scripts/reconcile.sql`
   — a correct recovery shows zero duplicate `transaction_id`s.

## 2. Duplicates suspected (a customer says they were double-counted)

1. Do not delete anything. Query the raw events:
   ```sql
   SELECT transaction_id, subject, COUNT(*)
   FROM usage_events GROUP BY transaction_id, subject HAVING COUNT(*) > 1;
   ```
   The unique constraint should make this return zero rows. If it does
   not, the constraint is not in place — stop and check the Flyway
   migration history before ingesting more.
2. Compare aggregates to raw events with `scripts/reconcile.sql`.
   A mismatch with no duplicate raw events points at the aggregation
   upsert, not at dedup.
3. The fix is a correction, not a delete: post a compensating event
   or a credit-ledger adjustment with a clear reference, and record it
   in the incident note.

## 3. Aggregates look wrong (billing query disagrees with raw events)

1. Run `scripts/reconcile.sql` for the subject + window in question.
   It sums raw events per hour/day and diffs them against
   `aggregated_usage`.
2. If the diff is a whole event, check whether the event arrived late
   (`occurred_at` in an earlier window than `received_at`) — late
   events land in their `occurred_at` window, which can surprise a
   query that assumes arrival order.
3. If the diff is systematic, check the DLQ (`docs/runbooks/dlq-replay.md`):
   failed events never reached aggregation.

## 4. Rate limiting firing for a legitimate client (many 429s)

1. Check `meterflow_events_rate_limited_total` in Prometheus — is it
   one API key or all of them? One key = that client; all keys = the
   limit may be misconfigured or Redis may be returning errors.
2. The limit is `meterflow.ingestion.rate-limit-per-minute`
   (default 600). Raise it deliberately via environment variable,
   not by disabling the limiter.
3. Tell the client the `Retry-After` value; do not ask them to retry
   immediately in a tight loop — their retries are idempotent, but
   they still consume rate-limit budget.

## 5. Credit balance disagrees with the ledger

Balance = sum of `credit_ledger` rows for the subject. If
`entitlements.credit_balance` disagrees:

```sql
SELECT subject, SUM(amount) FROM credit_ledger
WHERE subject = 'customer-acme' GROUP BY subject;
```

The ledger is the truth (append-only); the balance column is a cached
total. Recompute the balance from the ledger, record the correction
as a ledger entry with a reference — never edit a ledger row in place.

## Severity / communication

- This is a portfolio project with synthetic data: there are no real
  customers to notify. In a production setting, any incident touching
  billing accuracy (sections 2, 3, 5) is Sev-1 for the billing team,
  even if ingestion itself is healthy.

## 7. Edge cases added Dec 2026 (see EDGE_CASES.md)

- **One bad event in a batch** returns a `FAILED` result for that event
  only; the rest of the batch lands. Re-send only the failed events
  (same `transaction_id` is safe: accepted events come back `DUPLICATE`).
- **429 with `Retry-After: 0`** cannot happen any more (minimum 1s);
  if you see a 0 in an old log line, treat it as 1s.
- **Future-dated events (clock skew)** are rejected with 400 / DLQ.
  Fix the producer clock (tolerance is 5 minutes); do not widen the
  tolerance to "make it pass" — future windows corrupt billing.
- **`OVERAGE_EXCEEDED` entries** mean usage arrived after credits ran
  out. Top up credits or invoice the overage; never re-send the usage.
