# Runbook — dead-letter queue (DLQ) replay

## When this applies

A Kafka record failed to ingest (transient database/Redis failure, or a
record that throws in `EventIngestionService`) and was published to
`usage-events-dlq` by `DeadLetterPublisher`. The main partition kept
moving — the DLQ is the only place the failed event lives. Symptoms:
`Failed to ingest` / `Sending event … to DLQ` in the app logs, or a
growing `usage-events-dlq` lag.

## What the DLQ guarantees

- The original event (same `transaction_id`, `subject`, `type`, `value`,
  `occurred_at`) is preserved unchanged, keyed by `subject`.
- Replaying it through the normal ingest path is safe: if the event
  actually landed before the failure, the replay is a `DUPLICATE` and
  is not double-counted (see ADR-0002).

## Durable DLQ (Dec 2026, ADR-0012)

The DLQ is now durable, not just a Kafka topic: `DeadLetterPublisher`
persists a `dlq_events` row **before** sending to
`usage-events-dlq`, so a failed event survives a broker outage and is
visible even when Kafka is down. Rows are never deleted; replay
marks them `REPLAYED` (with `replayed_at`) instead.

## Inspect the DLQ

```bash
# list pending DLQ rows (oldest first) — the durable view
curl 'http://localhost:8080/api/v1/dlq?status=PENDING&limit=50'
# or the Kafka view (synthetic demo data only in this repo)

```bash
# list DLQ records (synthetic demo data only in this repo)
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic usage-events-dlq \
  --from-beginning --max-messages 10
```

Note the `transaction_id` of each record before replaying. If the
record is malformed (missing `transaction_id`, negative `value`),
fix the producer — do not hand-edit a record and replay it, or the
audit trail will not match the producer's log.

## Replay (safe)

Replay through the API, not by re-publishing to Kafka by hand — the
durable DLQ has a dedicated endpoint:

```bash
# replay one DLQ row by id (same transaction_id, original payload)
curl -X POST http://localhost:8080/api/v1/dlq/<id>/replay \
  -H 'X-Api-Key: demo-key-001'
# 202 ACCEPTED  -> it had not landed; now counted once
# 200 DUPLICATE -> it had already landed; nothing changed
# 409           -> already replayed; replaying twice is refused
```

The endpoint is operator-facing and is not gated by operator auth in
v0.1 — run it from the ops network only until the auth pass covers
it (see ADR-0012).

Or replay through the REST API, not by re-publishing to Kafka, so you get
an explicit per-event result:

```bash
# one DLQ record, as JSON (copy it verbatim from the consumer output)
curl -X POST http://localhost:8080/api/v1/events \
  -H 'Content-Type: application/json' \
  -H 'X-Api-Key: demo-key-001' \
  -d '{"transaction_id":"txn-demo-0001","subject":"customer-acme","type":"api_calls","value":42,"occurred_at":"2026-12-09T18:00:00Z"}'
# 202 ACCEPTED  -> it had not landed; now counted once
# 200 DUPLICATE -> it had already landed; nothing changed
```

Or replay the whole DLQ file through the batch endpoint
(`POST /api/v1/events/batch`, max 100 per call) and keep the response:
it is the audit record of the replay.

## Verify after replay

```bash
# the hourly aggregate must move by exactly the replayed value (once)
curl 'http://localhost:8080/api/v1/usage/customer-acme?metric=api_calls&window=HOURLY&from=2026-12-09T00:00:00Z&to=2026-12-10T00:00:00Z'
# cross-check with the reconciliation query in scripts/reconcile.sql
```

## If replay keeps failing

1. Stop replaying — do not loop it. The DLQ is not a retry queue.
2. Check the root cause first: `docker compose logs app`,
   Postgres health (`pg_isready`), Redis (`redis-cli ping`).
3. Fix the cause, then replay once. If the same record fails three
   times, escalate with the record's `transaction_id` and the app log
   lines around it — the record may need a producer-side fix.
4. Never delete DLQ records to "clear" the queue. Deleting them
   deletes the only copy of that usage.
