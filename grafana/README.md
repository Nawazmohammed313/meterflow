# Grafana dashboard — meterflow

Import `meterflow-dashboard.json` (or run the compose stack — it is
provisioned automatically, with Prometheus as the default datasource).
Grafana: http://localhost:3000 (admin / admin, local dev only).

## What you see (7 panels, one screen)

```
┌──────────────────────────────────┬──────────────────────────────────┐
│ Events ingested / sec            │ Duplicate rate                 │
│ (by outcome: accepted/duplicate/ │ (stat — the idempotency signal;│
│  rejected)                       │  spikes here mean retries, not │
│                                  │  double-counting)              │
├──────────────────────────────────┼──────────────────────────────────┤
│ Ingestion latency p99 / p50      │ Aggregation latency p99        │
├──────────────────────────────────┼──────────────────────────────────┤
│ Rate-limited requests / sec      │ Credit debits vs               │
│                                  │ overage-exceeded               │
├──────────────────────────────────┴──────────────────────────────────┤
│ JVM heap used                                               │
└─────────────────────────────────────────────────────────────────┘
```

## Panel → code mapping (evidence, not decoration)

| Panel | PromQL (in the JSON) | Source in code |
| --- | --- | --- |
| Events ingested / sec | `rate(meterflow_events_ingested_total[5m])` by `outcome` | `metrics/MeterflowMetrics.java` |
| Duplicate rate | duplicate / total ingest rate | `ingestion/EventIngestionService.java` |
| Ingestion / aggregation latency | `histogram_quantile(0.99, …_bucket[5m])` | `MeterflowMetrics` timers |
| Rate-limited / sec | `rate(meterflow_events_rate_limited_total[5m])` | `ratelimit/RateLimitService.java` |
| Credit debits vs overage-exceeded | `rate(meterflow_credits_debited_total[5m])`, `…_overage_exceeded_total` | `entitlement/EntitlementService.java` |
| JVM heap | `jvm_memory_used_bytes{area="heap"}` | Spring Boot Actuator / Micrometer |

No screenshot is committed (text-only repo, no binaries). Run
`docker compose up` and open Grafana to see the live dashboard; the
panel layout above is what you will see.
