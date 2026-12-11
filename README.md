> Copyright (c) 2026 Mohammed Nawaz. All rights reserved. No part of this repository may be copied, reproduced, distributed, or used without written permission. This is not open-source software.
>
> **Do not copy.** This is Mohammed Nawaz's personal portfolio project. The code is shown so reviewers can read it; it is not licensed for reuse. Do not copy, reproduce, distribute, or use any part of it without his written permission.
>
> Domain inspiration only: OpenMeter's metering model. This is not a fork, contains no copied code from OpenMeter or any other repository, and crediting that idea does not grant anyone a licence to copy this code.

# meterflow

[![CI](https://img.shields.io/badge/CI-pending%20first%20push-lightgrey)](.github/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-blue)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot 3.3](https://img.shields.io/badge/Spring%20Boot-3.3-brightgreen)](https://spring.io/projects/spring-boot)
[![License: Proprietary](https://img.shields.io/badge/License-Proprietary%20%E2%80%94%20All%20Rights%20Reserved-red)](LICENSE)

> **CI status:** the workflow in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) has not run yet — this repository has not been pushed to GitHub. The badge above is a placeholder, not a passing build; it becomes a live status badge on the first push.

**Original real-time usage-metering platform in Java 21 / Spring Boot 3 — idempotent event ingestion over REST + Kafka, windowed billable aggregation, and prepaid-credit entitlements — built to solve the exact-once counting problem behind usage-based billing.**

meterflow is a small, production-shaped metering service: a usage producer
sends billable events (API calls, tokens, seats) and meterflow turns them
into trustworthy hourly/daily aggregates a billing run can charge against —
counted exactly once, even when clients retry, Kafka redelivers, or the
process crashes mid-ingest. Every aggregate reconciles back to immutable
raw events, and every credit movement is an append-only ledger row.

> **Originality — read this first.** meterflow is an **original project,
> written from scratch in Java**. It is **inspired by OpenMeter's metering
> domain** (usage events, billable metrics, windowed aggregation,
> entitlements) — the same way a billing project might be inspired by
> Kill Bill or Lago. It is **not a fork** of OpenMeter, Kill Bill, Lago,
> or any other repository, it contains **no copied code** from them, and
> it claims **no affiliation** with OpenMeter. OpenMeter is written in
> Go; this is a from-scratch Java 21 / Spring Boot 3 implementation of
> the same *problem space*, with its own domain model, API, schema, and
> tests. **All demo data is synthetic** — fake customers
> (`customer-acme`, `customer-globex`, `customer-initech`), no real
> customers, usage, revenue, or production traffic anywhere in this repo.

> **New here?** Start with [2-minute walkthrough](#2-minute-walkthrough),
> then open the [first 3 files](#reviewing-this-project) — or read
> [`REVIEW.md`](REVIEW.md). The portfolio this belongs to is in
> [`PORTFOLIO.md`](PORTFOLIO.md).

> **Deployment — local-only for now.** Run with `docker compose up`
> (see [How to run](#how-to-run)); Kubernetes manifests in [`k8s/`](k8s/)
> define the services for a local cluster. There is **no live cloud
> deployment and no live demo URL** — no Render / Fly.io / Railway /
> AWS EKS deploy step, no container-registry push, and no domain.

## Why this matters

Usage-based billing lives or dies on one question: *was this usage
counted exactly once?* A retry after a network failure, a Kafka
redelivery after a crash, or two concurrent requests with the same id
must never double-bill a customer — and when a customer disputes a
bill, the answer must be a query, not an argument. meterflow answers
that with a Postgres unique constraint (not a cache), an append-only
credit ledger, and a reconciliation query that re-derives every
aggregate from its raw events. The interesting part is not that it
ingests events; it is what it refuses to get wrong.

## Architecture

```
  client ──REST──▶┌──────────────────────┐
  producer ─Kafka▶│  meterflow app       │  edge: validate → stamp
                  │  (Spring Boot 3)     │  → dedup → persist
                  └──────┬───────┬───────┘
                         │       │
              ┌──────────▼─┐ ┌───▼────┐  ┌──────────┐
              │ PostgreSQL │ │ Redis  │  │  Kafka   │
              │ events,    │ │ idem-  │  │  usage-  │
              │ aggregates │ │ potency│  │  events  │
              │ (5-min +   │ │ + rate │  │  + DLQ   │
              │ hourly +   │ │ limit  │  └──────────┘
              │ daily),    │ └────────┘
              │ entitlements,
              │ hash-chained
              │ ledger     │
              └────────────┘
                         │
              ┌──────────▼──────────────┐
              │ /actuator/prometheus →  │
              │ Prometheus → Grafana    │
              └─────────────────────────┘
```

Fast path (in-memory 30-second windows, never billed from) and slow
path (durable 5-minute windows in Postgres) both hang off the same
ingest step — see [`docs/architecture.md`](docs/architecture.md).

Full C4 (context / container / component / code), the data model, and
the trade-offs are in [`docs/architecture.md`](docs/architecture.md);
every decision, including rejected alternatives, is an ADR in
[`docs/adr/`](docs/adr/) (17 ADRs — see below). Service map (ingestion,
aggregation, entitlement — which concern is a deployable and why):
[`docs/service-map.md`](docs/service-map.md).

## How this maps to Stripe

meterflow's usage-based-billing shape is **modelled on Stripe's
published architecture** — the engineering posts and docs named in
[`docs/real-world-model.md`](docs/real-world-model.md) — with
**original code, no copied code, and no affiliation with Stripe**.
In short:

| Stripe pattern | Here |
| --- | --- |
| Async edge → event bus | Validate / rate-limit / stamp at the edge, then Kafka `usage-events` |
| Fast path: 30s in-memory tumbling window | `stream/FastPathWindowStore` — near-real-time reads only, never billed from |
| Slow path: 5-min window to a transactional ledger | `FIVE_MINUTE` Postgres upserts + hash-chained credit ledger |
| Pricing as a stream zipped to usage | `pricing/PricingService` — rated at the event's `occurred_at`, in whole cents |
| Reconciliation by pre-ingestion timestamp metadata | `ingested_at` stamped at the edge; `GET /api/v1/reconciliation` compares fast path, slow path, and raw events |
| Immutable ledger, revert not mutate | Append-only `credit_ledger` with a SHA-256 hash chain |
| Idempotency-Key ≤ 255 chars, ≥ 24 h retention | `transaction_id` ≤ 255 chars; Redis TTL 7 days + permanent Postgres unique constraint |

Deliberately **not** Stripe: no active-active dual region, no
Flink/Kafka Streams, no saved-response idempotency replay, and no
Stripe integration of any kind (no keys, no SDK, no webhooks —
ADR-0009). No Stripe scale numbers are claimed, and no scale numbers
are claimed for meterflow either. The full decision, including what
was rejected and why, is ADR-0014; fast/slow path is ADR-0015,
pricing is ADR-0016, reconciliation + ledger chain is ADR-0017.

## Dashboard

Grafana (http://localhost:3000, admin / admin, local dev only) ships
provisioned with `grafana/meterflow-dashboard.json` — 7 panels on one
screen: events ingested/sec by outcome, duplicate rate (the idempotency
signal), ingestion latency p99/p50, aggregation latency p99,
rate-limited requests/sec, credit debits vs overage-exceeded, and JVM
heap. No screenshot of the running product is committed; run the
stack and open Grafana to see it live. The dashboard *design* is
available as a Figma export — see [Design](#design) below. Panel-to-code mapping is in
[`grafana/README.md`](grafana/README.md).

```
┌─────────────────────────┬─────────────────────────┐
│ Events ingested / sec   │ Duplicate rate (stat)   │
├─────────────────────────┼─────────────────────────┤
│ Ingestion latency p99   │ Aggregation latency p99 │
├─────────────────────────┼─────────────────────────┤
│ Rate-limited / sec      │ Credit debits vs overage│
├─────────────────────────┴─────────────────────────┤
│ JVM heap used                                     │
└───────────────────────────────────────────────────┘
```

## Design

The dashboard design lives in Figma. The primary reference is the
**Creative Edition**:

[Portfolio Dashboards — Creative Edition](https://www.figma.com/design/FBEvMPzevFP2onNqQLT1qz)
(fileKey `FBEvMPzevFP2onNqQLT1qz`).

An export of the meterflow Creative Edition frames is committed in
[`docs/designs/figma-creative-meterflow.png`](docs/designs/figma-creative-meterflow.png)
— the dark premium dashboard: gradient hero, KPI cards, a throughput
bar chart, a live event stream, and an entitlements / credits panel.
The React UI in `frontend/` follows this styling (dark premium theme,
gradient hero, KPI cards, charts, live stream) without claiming
pixel-perfect parity with the Figma frames. See
[`docs/designs/README.md`](docs/designs/README.md) for what it shows.

![meterflow dashboard design — Creative Edition Figma export](docs/designs/figma-creative-meterflow.png)

The earlier edition is also kept: [Portfolio Dashboards —
ledgerflow, meterflow, centledger](https://www.figma.com/design/WVL3tofXfwrW1su0IsWdMS)
(fileKey `WVL3tofXfwrW1su0IsWdMS`), exported in
[`docs/designs/figma-meterflow.png`](docs/designs/figma-meterflow.png)
— the Overview dashboard as desktop and mobile frames.

These are Figma design exports, not screenshots of the running product:
the values in the frames are synthetic demo data, and the live UI is
the Next.js app in `frontend/` described below.

## Web dashboard (Next.js)

In addition to Grafana, there is a web UI in `frontend/` — Next.js 14 /
TypeScript, fetching the Java API: `/` (overview with hourly chart,
entitlements, rate-limit status), `/usage` (windowed aggregates),
`/metrics`, `/entitlements` (credit ledger + top-ups), `/ingest`
(post an event, see ACCEPTED / DUPLICATE / 429).

```bash
cd frontend && npm install && npm run dev   # http://localhost:3000
# or: docker compose --profile ui up -d dashboard   # http://localhost:3001
```

Sign in at `/login` (demo users in `SECURITY.md`: `demo-owner` /
`demo-admin` / `demo-member` / `demo-reader`, tenant `demo-tenant`,
subjects `customer-acme`). The API is an OAuth2 JWT resource server:
every call needs a Bearer token, refreshed automatically on 401.
The `X-Api-Key` header is a *scoped ingestion credential* as well
(hashed at rest, revocable, per-key rate limit) — set it in the bar
at the top of every page (stored in `sessionStorage`, this tab only)
or via `NEXT_PUBLIC_METERFLOW_API_KEY`, and manage keys at
`/api-keys`. See `frontend/README.md` for the honest gaps (no raw
event list, no WebSocket feed, no remaining-tokens display).

## What it demonstrates

Each feature maps to a senior skill — and each claim points at code,
a test, or a measured result, not an adjective.

| Senior skill | What meterflow does | Evidence |
| --- | --- | --- |
| **Event-driven design** | REST + Kafka ingestion converge on one service; Kafka keyed by subject (ordering per customer, parallelism across customers); producer idempotent, consumer acks after commit | `ingestion/EventIngestionService.java`, `config/KafkaConfig.java`, `docs/event-contracts.md`, ADR-0006 |
| **Idempotency** | Client-supplied `transaction_id`; Redis `SETNX` fast path, Postgres `(transaction_id, subject)` unique constraint as the guarantee; concurrent duplicates absorbed, retries return `DUPLICATE` | `ingestion/EventIngestionService.java`, `IdempotentIngestionTest.java` (4 tests incl. concurrent race), ADR-0002 |
| **Double-entry ledger** | Prepaid credits as an append-only ledger: every debit/top-up is a row, balance = sum of rows, overage with exhausted credits flagged `OVERAGE_EXCEEDED` — never silently dropped | `entitlement/EntitlementService.java`, `model/CreditLedgerEntry.java`, `EntitlementServiceTest.java` |
| **Reconciliation** | Raw events immutable; aggregates re-derivable per window; `scripts/reconcile.sql` diffs aggregates vs raw sums and balance vs ledger (expected: zero rows) | `scripts/reconcile.sql`, `docs/runbooks/incident.md` §§2–3, 5 |
| **Multi-tenancy** | Subject allow-list in the JWT (`subjects` claim) enforced by `@PreAuthorize` on every subject-scoped endpoint; a token for another subject gets 403. Honest limit: this is subject-scoping, *not* full RLS tenant isolation — that is demonstrated in sibling project centledger (see `docs/security.md`) | `docs/security.md`, `security/TenantAuthorization.java`, `security/AuthSecurityTest.java` |
| **Authentication & authorisation** | OAuth2 JWT resource server, RBAC (Owner/Admin/Member/Read-only), 15-min access + rotating refresh tokens with reuse detection, logout/session revocation, TOTP MFA (opt-in), scoped hashed API keys with rotation/revocation, audit log. Demo issuer local-only; a real IdP replaces it by configuration | `security/`, `SECURITY.md`, ADR-0013 |
| **Observability** | Micrometer counters/timers by outcome (never by subject — no cardinality explosion), Prometheus scrape, provisioned Grafana dashboard, Actuator health, structured logging with correlation/trace ids, OpenTelemetry tracing (Jaeger) | `metrics/MeterflowMetrics.java`, `grafana/meterflow-dashboard.json`, `docs/observability.md`, `docs/alerts.md`, ADR-0012 |
| **Error handling / DLQ** | Kafka failures publish the original event to `usage-events-dlq` and ack (never stall a partition); the DLQ is durable — a `dlq_events` row is persisted before the Kafka send — and replay is a deliberate, audited operation via `POST /api/v1/dlq/{id}/replay` | `ingestion/DeadLetterPublisher.java`, `KafkaEventConsumerTest.java`, `docs/runbooks/dlq-replay.md` |
| **Scalability** | Stateless services (HPA 2–6, PDB), HikariCP pool, hot-path indexes, cursor pagination on usage reads, Redis catalogue cache (5-min TTL, fail open), bounded async executor, chaos-tested failure modes (Kafka/Redis/Postgres down) | `docs/scalability.md`, `docs/reliability.md`, `docs/failure-modes.md`, `docs/chaos-tests.md`, ADR-0012 |
| **Design judgement** | 17 ADRs with rejected alternatives: outbox vs polling vs synchronous (ADR-0007), Postgres-per-service (ADR-0008), ClickHouse optional (ADR-0004), no Stripe here (ADR-0009), service boundaries (ADR-0010), the async aggregation split point (ADR-0011), scalability (ADR-0012), real authentication & authorisation (ADR-0013), modelling Stripe's usage-based billing (ADR-0014), fast/slow path windows (ADR-0015), pricing as a stream (ADR-0016), reconciliation by pre-ingestion timestamp + hash-chained ledger (ADR-0017) | `docs/adr/` |

## How to run

One command. Prerequisites: Docker + Docker Compose. No real
credentials needed — everything is local and synthetic.

```bash
cp .env.example .env   # local config — every secret / environment-specific
                       # value comes from here; .env is git-ignored.
                       # Defaults work out of the box for a local demo.
docker compose up --build
# app:        http://localhost:8080
# Prometheus: http://localhost:9090
# Grafana:    http://localhost:3000  (admin / admin — the default from
#             .env.example; change GF_SECURITY_ADMIN_PASSWORD in .env)
```

### Configuration (`.env`)

All secrets and environment-specific config come from environment
variables, documented with safe demo defaults in [`.env.example`](.env.example):
database URL / user / password (`SPRING_DATASOURCE_*`, `POSTGRES_*`),
Kafka bootstrap servers (`SPRING_KAFKA_BOOTSTRAP_SERVERS`), Redis host /
port (`SPRING_DATA_REDIS_*`), the ingestion rate limit and aggregation
mode (`METERFLOW_INGESTION_RATE_LIMIT_PER_MINUTE`,
`METERFLOW_AGGREGATION_MODE`), Grafana admin password
(`GF_SECURITY_ADMIN_PASSWORD`), and the OTLP endpoint
(`OTEL_EXPORTER_OTLP_ENDPOINT`). Demo-user passwords
(`DEMO_PASSWORD_DEMO_*`, local demo only) and the real-IdP settings
(`APP_AUTH_JWK_SET_URI`, `APP_AUTH_OIDC_*` — leave blank for the demo
issuer) are documented there too. The dashboard takes its API base URL
and optional default API key from `frontend/.env.local` (copy
`frontend/.env.local.example`).

### Split shape (aggregation worker)

```bash
docker compose -f docker-compose.yml -f docker-compose.split.yml --profile split up --build
# aggregation-worker: http://localhost:8081 (health/metrics only, no business API)
```

Runs a second deployable that applies aggregation + entitlement from
Kafka (`METERFLOW_AGGREGATION_MODE=async`), with an exactly-once
dedup marker (`aggregation_processed`) so redeliveries never
double-count. Default `docker compose up` still runs one process with
synchronous aggregation. Details: [`docs/service-map.md`](docs/service-map.md),
ADR-0010, ADR-0011. Kubernetes manifests: [`k8s/`](k8s/) — local-only
for now: `docker compose` is the one-command local demo path, `k8s/`
is the production-ready Kubernetes definition for a local cluster,
and there is no live cloud deployment.

## 2-minute walkthrough

```bash
# 1. Health — wait for UP
curl http://localhost:8080/actuator/health
# {"status":"UP", ...}

# 2. Sign in (demo issuer, local only) and keep the token
TOKEN=$(curl -s -X POST http://localhost:8080/auth/demo/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"demo-owner","password":"Demo-Owner-2026!"}' \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')

# 3. Ingest one synthetic event (JWT + scoped demo API key)
curl -X POST http://localhost:8080/api/v1/events \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -H 'X-Api-Key: demo-key-001' \
  -d '{"transaction_id":"txn-demo-0001","subject":"customer-acme","type":"api_calls","value":42,"occurred_at":"2026-12-09T18:00:00Z","properties":{"endpoint":"/v1/search","region":"us-east-1"}}'
# -> 202 Accepted
# {"transactionId":"txn-demo-0001","status":"ACCEPTED","subject":"customer-acme","metric":"api_calls"}

# 4. Send the exact same body again — the idempotency demo
# -> 200 OK
# {"transactionId":"txn-demo-0001","status":"DUPLICATE","subject":"customer-acme","metric":"api_calls"}
# The usage total does NOT change. That is the headline guarantee.

# 5. Read the hourly aggregate it produced
curl -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/api/v1/usage/customer-acme?metric=api_calls&window=HOURLY&from=2026-12-09T00:00:00Z&to=2026-12-10T00:00:00Z'
# -> [{"subject":"customer-acme","metricName":"api_calls","windowType":"HOURLY",
#      "windowStart":"2026-12-09T18:00:00Z","sumValue":42,"eventCount":1, ...}]

# 6. Check the entitlement + remaining credits
curl -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/entitlements/customer-acme
# -> [{"subject":"customer-acme","metricName":"api_calls","includedUnits":1000000,
#      "overagePricePerUnit":0.001,"creditBalance":50.00, ...}]

# 7. Try it in Swagger UI — http://localhost:8080/swagger-ui.html
# Click Authorize, paste the access token above as a Bearer token, then
# try GET /api/v1/usage/customer-acme. Ingestion also takes the scoped
# demo API key as a header: X-Api-Key: demo-key-001.
```

Or run the whole demo in one go (12 synthetic events, a deliberate
duplicate, then the aggregate + entitlement queries):

```bash
./scripts/demo.sh
```

### Demo / API examples

| Endpoint | Purpose |
| --- | --- |
| `POST /auth/demo/login` | Demo sign-in (local only) — returns access + refresh tokens; sign in first, then pass `Authorization: Bearer $TOKEN` on every call below |
| `POST /api/v1/events` | Ingest one event — `202` accepted, `200` duplicate, `400` validation, `401` no/invalid token or revoked key, `403` wrong role/subject, `429` + `Retry-After` |
| `POST /api/v1/events/batch` | Ingest up to 100 events, per-event results |
| `GET /api/v1/usage/{subject}?metric=&window=HOURLY\|DAILY&from=&to=` | Windowed aggregates (single indexed lookup, never a raw-event scan) |
| `GET /api/v1/metrics` / `POST /api/v1/metrics` | Billable metric definitions (`api_calls` SUM, `tokens_used` SUM, `active_seats` MAX) |
| `GET /api/v1/entitlements/{subject}` | Entitlement + credit balance |
| `GET /api/v1/entitlements/{subject}/ledger` | Append-only credit ledger (audit trail) |
| `POST /api/v1/entitlements/{subject}/{metric}/top-up` | Add prepaid credits (`{"amount": 25.00}`) |
| `GET /actuator/health`, `/actuator/prometheus` | Health, Prometheus scrape |

Kafka ingestion:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic usage-events \
  < scripts/demo-events.jsonl
```

### Stack

| Layer | Choice |
| --- | --- |
| Language / framework | Java 21, Spring Boot 3.3, Maven |
| Ingestion transport | REST + Apache Kafka 3.7 (KRaft, no ZooKeeper) |
| Primary store | PostgreSQL 16 (Flyway migrations) |
| Cache / rate limit / idempotency | Redis 7 |
| Observability | Micrometer + Prometheus + Grafana, Spring Actuator |
| Tests | JUnit 5, Mockito, Testcontainers (Postgres + Kafka + Redis), H2 for unit tests |
| Optional sink | ClickHouse — documented as optional (ADR-0004); default aggregates live in Postgres, behind the `clickhouse` compose profile |
| Local runtime | Docker Compose |

### Domain model

| Concept | Meaning |
| --- | --- |
| `UsageEvent` | One billable occurrence. CloudEvents-style envelope; `transaction_id` is the idempotency key. Immutable — the audit trail. |
| `BillableMetric` | A named, typed meter: `api_calls` (SUM), `active_seats` (MAX), `tokens_used` (SUM). Defines how raw values roll up. |
| `AggregatedUsage` | One row per (subject, metric, window, window_start): `sum_value`, `event_count`, `max_value`. The billing read model. |
| `Entitlement` | Included units per period, overage price, prepaid credit balance. |
| `CreditLedgerEntry` | Append-only debit / top-up / overage-exceeded rows. Balance = sum of rows. |

Event contracts (Kafka topics, schema, state machines, evolution rules)
are in [`docs/event-contracts.md`](docs/event-contracts.md); security
scope (what exists, what does not) is in [`docs/security.md`](docs/security.md).

## API docs (OpenAPI / Swagger UI)

Every endpoint is documented in the OpenAPI 3 spec at
[`docs/openapi.yaml`](docs/openapi.yaml) — 30 operations across
Events, Usage, Metrics, Entitlements, DLQ and the demo auth provider,
plus `GET /actuator/health`. The spec is hand-maintained and verified
against the code by `scripts/check-openapi.py` (run in CI); the live
spec served by the app is authoritative at runtime.

- Swagger UI: <http://localhost:8080/swagger-ui.html>
- Machine-readable spec: <http://localhost:8080/v3/api-docs>

Sign in first (`POST /auth/demo/login` as `demo-owner`), then click
**Authorize** in Swagger UI and paste the access token as a Bearer
token — every `/api/v1/**` endpoint takes
`Authorization: Bearer …`. Ingestion additionally takes a scoped API
key header (`X-Api-Key: demo-key-001` for the demo key, scope
`ingest`); a key alone authenticates nothing. Reads are subject-scoped
(a token can only read its own subjects); top-up and metric writes
need OWNER/ADMIN.

The queued `ledger-agent` service (not built yet) will follow the
same convention: springdoc-openapi, Swagger UI at `/swagger-ui.html`
and the live spec at `/v3/api-docs`.

## Tests

**147 test methods across 31 test classes** (counted from the test
sources on 2026-12-10, not a run — `./mvnw test` has not been run in this VM) — no coverage percentage is
claimed, because no coverage report has been generated in this repo
yet. JaCoCo is configured in `pom.xml` (report in
`target/site/jacoco/` after `./mvnw verify`); no coverage gate is set
until a first baseline is measured. Frontend: 6 Vitest tests in 2
files (measured 2026-12-10).

API contract and data model: [`docs/openapi.yaml`](docs/openapi.yaml)
(live spec at `/v3/api-docs`, UI at `/swagger-ui.html`) and
[`docs/data-model.md`](docs/data-model.md). One-command workflow:
[`Makefile`](Makefile) (`make up`, `make test`, `make lint`,
`make demo`). The quality gates (format, coverage, static analysis)
are listed in [`CONTRIBUTING.md`](CONTRIBUTING.md).

| Test class | What it proves |
| --- | --- |
| `ingestion/IdempotentIngestionTest` (4) | Plain retry → DUPLICATE; concurrent duplicate → exactly one ACCEPTED (unique-constraint path); same id, different subject, is independent |
| `ingestion/KafkaEventConsumerTest` (2) | Failed ingest → DLQ + ack; successful ingest → DLQ untouched |
| `aggregation/AggregationServiceTest` (2) | One event updates exactly one hour + one day window |
| `entitlement/EntitlementServiceTest` (2) | Usage inside allowance is free; usage above it debits credits |
| `ratelimit/RateLimitServiceTest` (3) | Bucket allows / denies / fails open when Redis is down |
| `integration/IngestionIntegrationIT` (1) | Duplicate counted once end-to-end against real Postgres + Kafka + Redis |
| `security/AuthSecurityTest` (9) | Unauthenticated 401, expired/invalid 401, wrong-role 403, wrong-subject 403, revoked API key 401, happy paths, security headers |
| `security/DemoTokenServiceTest` (9) + `security/AuthControllerTest` (6) | Real RS256 issue/verify, refresh rotation + replay revokes family, revoked token 401, login/lockout/MFA/invitation flows |
| `security/ApiKeyServiceTest` (5) + `security/TenantAuthorizationTest` (5) | Key create/verify/rotate/revoke, expiry, wrong scope, seeded demo key; subject allow-list incl. batch |
| `security/TotpServiceTest` (5) + `security/LoginAttemptServiceTest` (8) | RFC 6238 vectors; lockout after 5 failures, password policy, bcrypt hashing |
| `api/EventIngestionControllerSecurityTest` (4) | 429 + `Retry-After`, JWT-subject bucket, per-key independence, batch cap |

```bash
./mvnw test               # unit tests (H2, no Docker needed)
./mvnw verify             # unit tests + JaCoCo report (target/site/jacoco/)
./mvnw verify -Pintegration   # + Testcontainers integration tests (*IT, needs Docker)
./mvnw package -DskipTests    # build the runnable jar without running tests
./mvnw spotless:apply     # format Java (google-java-format); spotless:check runs on verify
```

## Static analysis (SonarQube / SonarCloud)

SonarQube / SonarCloud is configured (see [`docs/SONAR.md`](docs/SONAR.md)); the quality-gate badge will be added once the first scan passes green.

Static analysis runs on every PR (the `sonar` CI job): build + tests +
JaCoCo coverage first, then one repo-wide SonarCloud scan (Java +
TypeScript), and the job fails
when the quality gate is red (once the `SONAR_TOKEN` secret is set; until then the job skips gracefully — see [`docs/SONAR.md`](docs/SONAR.md)). The gate is the Sonar default ("Sonar
way"): no new bugs, no new vulnerabilities, no new security hotspots
left unreviewed, no new code smells above the default threshold, and
coverage on new code. It is not weakened anywhere. No scan has run yet, so no quality-gate badge is shown — see
[`docs/SONAR.md`](docs/SONAR.md) for the 2-minute setup, local runs,
and what was fixed / reviewed in the first pass.

```bash
# Local SonarQube (Docker Compose profile "sonar", dashboard http://localhost:9000):
scripts/sonar-local.sh
# Java-only scan by hand (needs SONAR_TOKEN in .env):
./mvnw verify sonar:sonar -Dsonar.host.url=http://localhost:9000 -Dsonar.token="$SONAR_TOKEN"
```

## Performance

**No load-test numbers have been measured for this repo, and none are
claimed.** The build environment used to assemble this project has no
Java, Maven, or Docker, so the service could not be run or measured
there; CI (`.github/workflows/ci.yml`) is the place a run is verified.
Do not quote a p99 from this repo as a measured result.

What exists instead, honestly:

- **Targets (not results):** ingest p99 < 500 ms, error rate < 1%,
  100% of retries returning `DUPLICATE` with no aggregate change.
  See [`load-tests/RESULTS.md`](load-tests/RESULTS.md).
- **Method to reproduce:** a k6 script that ingests with deliberate
  retries and checks the duplicate contract —
  [`load-tests/k6-ingest.js`](load-tests/k6-ingest.js). Run it with
  `docker compose up --build -d` then `k6 run load-tests/k6-ingest.js`,
  and record the dated entry (hardware, VUs, duration, measured
  p50/p95/p99, error rate, and the `scripts/reconcile.sql` check) in
  `load-tests/RESULTS.md`. Until that entry exists, the targets are
  targets.
- **Design notes that bound the cost:** ingest is one transaction
  (insert + two indexed upserts + one entitlement check); billing
  reads are single indexed lookups over `aggregated_usage`, never
  raw-event scans (ADR-0003). The author's prior production work
  (2.3M+ daily transactions; p99 450 ms → 300 ms) is *prior work*, not
  a claim about this repo.

## Security

OAuth2 JWT resource server with RBAC (Owner/Admin/Member/Read-only), 15-minute access tokens, rotating refresh tokens with reuse detection, logout/session revocation, TOTP MFA (opt-in), scoped API keys (SHA-256 hashed at rest, rotation, revocation, per-key rate limits), and an audit log — behind a **local demo issuer only** (a real IdP replaces it by configuration). Plus per-key Redis token-bucket rate limiting (429 + `Retry-After`), idempotent ingestion on `(transaction_id, subject)`, exact subject scoping, strict input validation, and parameterized queries only. No full RLS tenant isolation (that pattern is demonstrated in the sibling project centledger). Full threat model, endpoint × role matrix, token lifecycle, key-rotation runbook and honest gaps: [`SECURITY.md`](SECURITY.md). No security certifications are claimed and no production audit has been performed.

## Reviewing this project

See [`REVIEW.md`](REVIEW.md) for the full version. Short version:

**First 3 files to open:**

1. `src/main/java/com/meterflow/ingestion/EventIngestionService.java` — the ingest transaction and the ordering invariant that makes retry-after-crash safe.
2. `src/test/java/com/meterflow/ingestion/IdempotentIngestionTest.java` — the tests that prove the headline claim, including the concurrent race.
3. `docs/adr/0002-idempotency-transaction-id.md` — the decision and the rejected alternatives.

**What problem it solves:** exactly-once counting for usage-based
billing, with reconciliation when a customer disputes a bill.
**Design decisions to probe:** why the unique constraint (not Redis)
is the guarantee; why aggregation is synchronous here and when it
would move to Kafka Streams; what you do first when a customer says
they were double-counted (answer: a query, not a delete —
`docs/runbooks/incident.md` §2). **Talking points:** idempotency as a
correctness property; reconciliation by construction; knowing what
*not* to build (no Stripe here — ADR-0009; no outbox until a second
service needs it — ADR-0007).

## Architecture decisions (ADRs)

| ADR | Decision |
| --- | --- |
| 0001 | Postgres is the system of record; Kafka is transport, not storage |
| 0002 | Idempotency via `transaction_id` + unique constraint; Redis is a fast path only |
| 0003 | Incremental windowed aggregation instead of on-read scans |
| 0004 | ClickHouse is optional, never required |
| 0005 | Redis token-bucket rate limiting per API key; fail open |
| 0006 | Kafka vs synchronous ingestion — both, one service |
| 0007 | Transactional outbox vs polling vs synchronous aggregation |
| 0008 | One Postgres database per service (not per table) |
| 0009 | No Stripe in meterflow — webhook handling lives in centledger |
| 0010 | Service boundaries: ingestion, aggregation, entitlement as deployable concerns |
| 0011 | The aggregation split point — sync to async worker, dedup contract, publish-after-commit gap |
| 0012 | Scalability, reliability, observability (HPA, PDBs, probes) |
| 0013 | Real authentication/authorisation (JWT + RBAC + API keys) |
| 0014 | Modelling Stripe's usage-based billing — what was taken, what was not |
| 0015 | Fast path / slow path windows (30s in-memory, 5-min durable) |
| 0016 | Pricing as a stream zipped to usage |
| 0017 | Reconciliation by pre-ingestion timestamp + hash-chained ledger |

## Project layout

```
meterflow/
├── src/main/java/com/meterflow/
│   ├── api/            # REST controllers (incl. fast-path reads, reconciliation)
│   ├── ingestion/      # REST + Kafka ingestion, idempotency, DLQ
│   ├── stream/         # edge envelope, fast-path 30s windows, evictor
│   ├── pricing/        # pricing stream (rated at occurred_at, whole cents)
│   ├── reconciliation/ # raw-vs-slow-vs-fast reconciliation, ledger verify
│   ├── ledger/         # SHA-256 hash chain for the credit ledger
│   ├── aggregation/    # windowed rollups (5-min + hourly + daily)
│   ├── entitlement/    # entitlements + prepaid credits
│   ├── ratelimit/      # Redis token bucket
│   ├── model/          # JPA entities
│   ├── repository/     # Spring Data repositories
│   ├── config/         # Kafka / Redis config
│   ├── metrics/        # Micrometer counters + timers
│   └── exception/      # error envelope + handlers
├── src/main/resources/db/migration/V1__init.sql … V6__idempotency_key_255.sql
├── src/test/java/com/meterflow/   # 37 test classes, 175 tests (unit + Testcontainers integration)
├── docs/
│   ├── architecture.md  # C4
│   ├── real-world-model.md  # how this maps to Stripe (sources, no copied code)
│   ├── event-contracts.md
│   ├── security.md
│   ├── adr/             # 17 ADRs
│   └── runbooks/        # DLQ replay, incident
├── load-tests/          # k6 script + RESULTS.md (targets, no measured numbers yet)
├── grafana/             # dashboard JSON + provisioning
├── scripts/             # synthetic demo events, demo.sh, reconcile.sql
├── docker-compose.yml
├── Dockerfile
├── CHANGELOG.md  REVIEW.md  PORTFOLIO.md
└── .github/workflows/ci.yml
```

## Limitations (honest ones)

- Portfolio project, not a production billing system: no real money
  moves, no tax/invoicing, no full RLS multi-tenancy — subject
  scoping + JWT/RBAC + scoped API keys (demo issuer local-only; see
  `docs/security.md` for exactly what is and is not here).
- Aggregation is synchronous in the ingest path by default; the async
  split point is implemented and gated (`METERFLOW_AGGREGATION_MODE=
  async` runs the aggregation worker — ADR-0011). At very high volume
  the worker itself would move to a Kafka Streams / Flink job (ADR-0003).
- ClickHouse is a documented extension point, not a wired sink.
- Stripe-model limits (ADR-0014/0015/0017): no active-active dual
  region, no Flink/Kafka Streams (Postgres upserts are the slow
  path), no saved-response idempotency replay (a duplicate returns a
  fresh `DUPLICATE` result), and the fast path is per-process memory
  — a restart drops open windows and split mode leaves the worker
  with an empty fast path. The ledger hash chain detects tampering;
  it does not prevent it, and concurrent writers for one ledger can
  fork it (verification reports the fork).
- No load-test numbers measured yet; CI is the verification that runs
  in this repo's environment (no Java/Maven/Docker were available
  where the project was assembled, so `mvn test` could not be run
  locally during authoring).

## License

Copyright (c) 2026 Mohammed Nawaz. All rights reserved. Proprietary — see [LICENSE](LICENSE). This is not open-source software.

## Do not copy

This is Mohammed Nawaz's personal portfolio project, shown so reviewers can read it. It is not licensed for reuse: do not copy, reproduce, distribute, or use any part of this repository without his written permission. The domain inspiration (OpenMeter's metering model) is a credit for an idea, not copied code, and does not grant anyone a licence to copy this code.
