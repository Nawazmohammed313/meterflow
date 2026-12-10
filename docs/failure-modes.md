# Failure modes (meterflow)

What happens when each dependency fails. "Fail open" means the
service keeps serving; "fail closed" means it refuses rather than
risk a wrong answer. Detection and recovery are per row; the chaos
script (`scripts/chaos-test.sh`) proves rows 1–3 on the local stack.

| Dependency | Failure | Behaviour | Detection | Recovery |
|---|---|---|---|---|
| Kafka down | Broker unreachable | **REST ingest keeps working** (Postgres is the system of record); Kafka consumer stalls, catches up on return | Consumer lag via `kafka-consumer-groups.sh`; readiness stays UP | Automatic on broker return; retry of the same `transaction_id` is DUPLICATE |
| Kafka consumer killed mid-batch | Pod dies after ingest, before ack | **Safe:** record re-delivers on restart; `transaction_id` dedup makes it a no-op | Lag CLI; duplicate-rate counter stays flat | Automatic |
| Kafka poison event | Record throws during ingest | **Fail safe:** persisted to durable DLQ + `usage-events-dlq`, then acked; one bad record never stalls the partition | `meterflow.dlq.recorded` counter; alert `MeterflowDlqReceiving`; `GET /api/v1/dlq` | Fix cause, `POST /api/v1/dlq/{id}/replay` (same `transaction_id`) |
| Redis down | Cache/buckets unreachable | **Fail open:** rate limiting allows traffic (ingestion continues); metrics catalogue reads Postgres | Warn logs; `meterflow.cache` miss rate | Automatic on Redis return |
| Redis down | Idempotency fast path gone | **Safe:** Postgres unique constraint is the dedup guarantee; Redis was only a fast path | None needed — correctness unchanged | Automatic |
| Postgres down | DB unreachable | **Fail closed:** readiness DOWN, pod leaves rotation; ingest fails 5xx; nothing half-written (single-tx ingest) | Readiness probe; alert `MeterflowAppDown` | Restart Postgres; app recovers; Kafka redelivers |
| Postgres slow | Pool exhausted / slow queries | **Degrade:** Hikari leak detection logs at 30 s; requests time out rather than queueing forever | Hikari metrics, p99 alert | Scale pool/read replicas |
| Downstream slow (any) | Latency spike | **Bounded:** timeouts everywhere (see `docs/reliability.md`); retries use full jitter | p99 alert | Fix the downstream |

## What is never done

- Never delete DLQ rows to "clear" a problem — the DLQ is an audit trail.
- Never replay with a new `transaction_id` (double-count risk).
- Never drop usage (overage is still counted, flagged
  OVERAGE_EXCEEDED — see `docs/event-contracts.md`).
- Never auto-replay the DLQ — replay is a deliberate operator action.
