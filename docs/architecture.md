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

The shape of this system is modelled on Stripe's published
usage-based-billing architecture — see
[`docs/real-world-model.md`](real-world-model.md) and ADR-0014. The
mapping, in one paragraph: a stateless edge (validate, rate-limit,
stamp) hands events to a bus (Kafka); a fast path (in-memory 30-second
tumbling windows) serves near-real-time reads; a slow path (durable
5-minute windows in Postgres) produces the numbers that get billed;
pricing is a stream zipped to usage at aggregation time; and the two
paths are reconciled by a timestamp stamped at the edge, before they
split. The code is original — no Stripe code, no Stripe SDK, no Stripe
account anywhere in this repo.

## C2 — Containers

```
  ┌─────────────┐   REST    ┌─────────────────────────────────┐
  │   Client    ├──────────▶│  meterflow app (Spring Boot 3)  │
  │  / producer │   Kafka   │  Java 21 · port 8080            │
  └─────────────┘──────────▶│  controllers · edge · stream ·  │
                           │  pricing · reconciliation ·     │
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
| REST API | Ingest (single + batch), usage queries, metrics, entitlements, fast-path reads, reconciliation | `api/*Controller.java` |
| Edge | Validate, rate-limit, stamp `ingested_at` once, before the paths split | `ingestion/EventIngestionService.java`, `stream/EdgeEventEnvelope.java` |
| Event bus | Kafka `usage-events` (keyed by subject); async aggregation + DLQ | `config/KafkaConfig.java`, `ingestion/KafkaEventConsumer.java` |
| Fast path | In-memory 30-second tumbling windows; near-real-time reads only, never billed from | `stream/FastPathWindowStore.java`, `stream/FastPathWindowEvictor.java` |
| Slow path | Durable 5-minute + hourly + daily windows in Postgres (atomic upserts) | `aggregation/AggregationService.java` |
| Pricing stream | Versioned price changes (milli-cents/unit), rated at the event's `occurred_at` | `pricing/PricingService.java` |
| Reconciliation | Re-derive windows from raw events; verify the ledger hash chain | `reconciliation/ReconciliationService.java` |
| Ingestion service | Validate → dedup → persist → fast path → aggregate → credits, one transaction | `ingestion/EventIngestionService.java` |
| Aggregation worker | Async slow path: applies aggregation + entitlement exactly once | `aggregation/AggregationWorker.java`, `aggregation/AggregationApplier.java` |
| Entitlement service | Included units, overage price (from the pricing stream), prepaid-credit ledger | `entitlement/EntitlementService.java` |
| Rate limiting | Redis token bucket per API key (Lua, atomic) | `ratelimit/RateLimitService.java` |
| Metrics | Micrometer counters/timers, Prometheus scrape | `metrics/MeterflowMetrics.java` |
| Persistence | JPA entities + Spring Data repos; Flyway `V1__init.sql` … `V6` | `model/`, `repository/` |

## C4 — Code: the ingest flow

```
POST /api/v1/events  (or Kafka record)
  → rate limit (Redis token bucket; 429 + Retry-After)
  → EventIngestionService.ingest()
      0. stamp ingested_at once (edge; before validation, before the split)
      1. Redis SETNX idem:{subject}:{transaction_id}   (fast-path dedup)
      2. INSERT usage_events  (unique constraint = guarantee)
         on DataIntegrityViolationException → DUPLICATE
      3. fast path: FastPathWindowStore.add(event)     (in-memory 30s windows)
      4. slow path: AggregationService.apply()         (5-min + hourly + daily upserts)
         + EntitlementService.applyUsage()              (pricing stream → credit debit)
         — or, in async mode, publish the envelope to usage-events after
           commit (ingested_at in a record header) and let the worker do 4.
  → 202 ACCEPTED | 200 DUPLICATE | 400 validation | 429 rate-limited
```

The two paths after step 2, and why there are two of them:

```
                       ┌── fast path ─────────────────────────────┐
                       │ in-memory 30s tumbling windows         │
  event ──stamp──▶     │ near-real-time reads (alerts, credit     │
  ingested_at          │ exhaustion); evicted when closed; lost   │
                       │ on restart; NEVER billed from            │
                       └──────────────────────────────────────────┘
                       ┌── slow path ─────────────────────────────┐
                       │ durable 5-min windows in Postgres        │
                       │ (upserts) + hash-chained credit ledger;  │
                       │ absorbs delayed/out-of-order events;     │
                       │ this is what billing reads               │
                       └──────────────────────────────────────────┘
```

Both paths are fed the same event with the same `ingested_at`, so
`GET /api/v1/reconciliation` can compare them (ADR-0017).

## Data model

See `src/main/resources/db/migration/` (the authoritative schema,
V1–V6) and [`docs/data-model.md`](data-model.md). The constraints are
the design: `(transaction_id, subject)` UNIQUE on `usage_events`
(`transaction_id` ≤ 255 chars, Stripe's idempotency-key limit),
`(subject, metric, window, window_start)` UNIQUE on `aggregated_usage`,
an append-only, hash-chained `credit_ledger` (no UPDATE/DELETE in the
app), and `ingested_at` on every event (the pre-ingestion edge stamp
the fast and slow paths reconcile on).

## Pricing is a stream, not a column

Raw events carry no price. The price that applies to an event is
looked up at aggregation time from `PricingService` — a versioned
stream of price changes — at the event's `occurred_at`, so a price
change mid-period prices earlier events at the old price and a delayed
event is rated at the price that applied when the usage happened.
Amounts are computed in whole cents (`long`), from integer milli-cent
unit prices; the ledger stores exact-decimal dollars. See ADR-0016 and
[`docs/real-world-model.md`](real-world-model.md).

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
- 0013 Real authentication/authorisation (JWT + RBAC + API keys)
- 0014 Modelling Stripe's usage-based billing — what was taken, what was not
- 0015 Fast path / slow path windows (30s in-memory, 5-min durable)
- 0016 Pricing as a stream zipped to usage
- 0017 Reconciliation by pre-ingestion timestamp + hash-chained ledger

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

In split mode the fast path lives in the ingest process only: the
worker process has its own, empty fast-path store. Fast-path reads
(`GET /api/v1/usage/fast/{subject}`) therefore reflect the ingest
process's windows; the slow path is the same in both processes. That
is a known limit, documented in ADR-0015 — not a bug to discover in
production.

## Honest limits

- Single Postgres is the only system of record; there is no
  active-active second region (Stripe runs Flink active-active in two
  regions — meterflow does not, and does not claim to).
- The fast path is per-process memory. A restart loses open windows;
  the bill never notices, because it never reads them.
- The ledger hash chain detects tampering; it does not prevent it,
  and concurrent writers for one ledger can fork it (verification
  reports the fork). See ADR-0017.
- No saved-response idempotency replay (Stripe saves the first
  response and replays it): a duplicate here returns a fresh
  `DUPLICATE` result with the same fields, not the stored original
  response. See ADR-0014.
- No live cloud deployment; local-only docker-compose + Kubernetes
  manifests. No scale numbers are claimed anywhere in this repo.
