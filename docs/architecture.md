# Architecture (C4-style)

## C1 — System context

```
                ┌──────────────────┐
                │  Usage producer  │  SaaS product / API gateway emitting
                │  (client / SDK)  │  billable usage (API calls, tokens, seats)
                └──────┬───────────┘
                       │ REST (POST /api/v1/events) or Kafka
                ┌──────▼───────────┐
                │    meterflow     │  ingest → dedup → aggregate →
                │  (this system)   │  entitlements / credits
                └──────┬───────────┘
                       │
        ┌──────────────┼──────────────┐
        ▼              ▼              ▼
  ┌───────────┐  ┌───────────┐  ┌───────────┐
  │  Billing  │  │  Finance  │  │   Ops /   │
  │  (reads    │  │  (reads   │  │  SRE      │
  │  aggregates│  │  ledger)  │  │  (metrics │
  │  via REST) │  │           │  │  + Grafana│
  └───────────┘  └───────────┘  └───────────┘
```

meterflow is the metering layer, not the billing system: it turns raw
usage into trustworthy, windowed, billable aggregates and a credit
ledger. Invoicing, tax, and payment collection live downstream (in this
portfolio, that is ledgerflow's and centledger's job).

## C2 — Containers

```
  ┌─────────────┐   REST    ┌─────────────────────────────────┐
  │   Client    ├──────────▶│  meterflow app (Spring Boot 3)  │
  │  / producer │   Kafka   │  Java 21 · port 8080            │
  └─────────────┘──────────▶│  controllers · ingestion ·      │
                           │  aggregation · entitlements ·   │
                           │  rate limiting · metrics        │
                           └──────┬──────────┬───────┬───────┘
                                  │          │       │
                     ┌────────────▼─┐ ┌──────▼──┐ ┌──▼────────┐
                     │ PostgreSQL 16│ │ Redis 7 │ │ Kafka 3.7 │
                     │ events, agg- │ │ idem-   │ │ usage-    │
                     │ regates,     │ │ potency │ │ events +  │
                     │ entitlements,│ │ cache + │ │ usage-    │
                     │ ledger       │ │ rate    │ │ events-dlq│
                     │ (Flyway)     │ │ limit   │ │ (KRaft)   │
                     └──────────────┘ └─────────┘ └───────────┘
                                  │
                     ┌────────────▼──────────────────┐
                     │ Prometheus → Grafana          │
                     │ /actuator/prometheus scrape   │
                     └───────────────────────────────┘
  Optional (profile "clickhouse"): ClickHouse as an analytics sink.
  See docs/adr/0004-clickhouse-optional.md — never required.
```

All containers are defined in `docker-compose.yml`; one command runs them:
`docker compose up --build`.

## C3 — Components (inside the app)

| Component | Responsibility | Key file |
| --- | --- | --- |
| REST API | Ingest (single + batch), usage queries, metrics, entitlements | `api/*Controller.java` |
| Kafka consumer | Same ingest path from `usage-events`; failures → DLQ | `ingestion/KafkaEventConsumer.java` |
| Ingestion service | Validate → dedup → persist → aggregate → credits, one transaction | `ingestion/EventIngestionService.java` |
| Aggregation service | Incremental hourly/daily upserts | `aggregation/AggregationService.java` |
| Entitlement service | Included units, overage price, prepaid-credit ledger | `entitlement/EntitlementService.java` |
| Rate limiting | Redis token bucket per API key (Lua, atomic) | `ratelimit/RateLimitService.java` |
| Metrics | Micrometer counters/timers, Prometheus scrape | `metrics/MeterflowMetrics.java` |
| Persistence | JPA entities + Spring Data repos; Flyway `V1__init.sql` | `model/`, `repository/` |

## C4 — Code: the ingest flow

```
POST /api/v1/events  (or Kafka record)
  → rate limit (Redis token bucket; 429 + Retry-After)
  → EventIngestionService.ingest()
      1. Redis SETNX idem:{subject}:{transaction_id}   (fast-path dedup)
      2. INSERT usage_events  (unique constraint = guarantee)
         on DataIntegrityViolationException → DUPLICATE
      3. AggregationService.apply()  (hourly + daily upserts)
      4. EntitlementService.applyUsage()  (credit debit / OVERAGE_EXCEEDED)
  → 202 ACCEPTED | 200 DUPLICATE | 400 validation | 429 rate-limited
```

## Data model

See `src/main/resources/db/migration/V1__init.sql` (the authoritative
schema) and the README's domain-model table. The constraints are the
design: `(transaction_id, subject)` UNIQUE on `usage_events`,
`(subject, metric, window, window_start)` UNIQUE on `aggregated_usage`,
and an append-only `credit_ledger` (no UPDATE/DELETE in the app).

## Key trade-offs

Full reasoning, including rejected alternatives, lives in `docs/adr/`:

- 0001 Postgres = system of record, Kafka = transport
- 0002 Idempotency: Redis fast path, Postgres unique constraint as guarantee
- 0003 Incremental aggregation vs batch rollup vs Kafka Streams/Flink
- 0004 ClickHouse optional, never required
- 0005 Redis token-bucket rate limiting, fail-open
- 0006 Kafka vs synchronous ingestion (when each path is used)
- 0007 Transactional outbox vs polling vs synchronous aggregation
- 0008 One Postgres database vs Postgres-per-service
- 0009 Why meterflow has no Stripe integration (and where it lives instead)
- 0010 Service boundaries: ingestion, aggregation, entitlement — which
  concern becomes a deployable, and why only aggregation does
- 0011 The aggregation split point: sync → async worker, the dedup
  contract, and the publish-after-commit gap (stated, not hidden)
- 0012 Scalability, reliability, observability (HPA, PDBs, probes)

## Split shape — aggregation worker (ADR-0011)

The diagram above is the default shape: one process, aggregation
inline in the ingest transaction. The split shape moves aggregation
(and entitlement, which reads aggregates) out of the ingest path:

```
producer ──REST/Kafka──▶ meterflow-app:8080 ──after-commit──▶ usage-events
   (persist raw event, return)                               │
                                                             ▼
                                              aggregation-worker:8081
                                              (group meterflow-aggregation)
                                              apply aggregation + entitlement
                                              (dedup: aggregation_processed)
```

Run it: `docker compose -f docker-compose.yml -f docker-compose.split.yml
--profile split up --build`. The full map is
[`docs/service-map.md`](service-map.md). Kubernetes manifests for both
deployables are in `k8s/`. There is no API gateway wired: the dashboard
calls the app directly and the worker has no business API.
