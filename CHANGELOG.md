# Changelog

All notable changes to meterflow. Dates are in UTC. This is a portfolio
project; versions are `0.x` until a first tagged release.

## [Unreleased]

### Public demo: sign-in removed (2026-12-11)

- Merged the live demo state from GitHub HEAD (aa200ac): sign-in is removed for now, auth to be re-added later. `/api/v1/**` is public, `@EnableMethodSecurity` is commented out, the JWT resource server is commented out, and the frontend no longer redirects to `/login` (no-token visitors are demo operators). Auth code is disabled, not deleted. Applies to the new reconciliation and fast-path endpoints as well. The `/api-keys` page still requires auth server-side (accepted exception, as on the live demo).

### Stripe-modelled usage-based billing (2026-12-10)

Modelled on Stripe's published usage-based-billing architecture
("How we built it: Usage-based billing", 2025-01-28) and Stripe's
Ledger post — original code only, no Stripe code, SDK, keys, or
affiliation. See `docs/real-world-model.md` and ADR-0014–0017.

- Fast path / slow path (ADR-0015): in-memory 30-second tumbling
  windows (`stream/FastPathWindowStore`, read at
  `GET /api/v1/usage/fast/{subject}`, never billed from) and a
  durable 5-minute `FIVE_MINUTE` Postgres window alongside
  HOURLY/DAILY (`AggregationService`).
- Pricing as a stream (ADR-0016): `pricing/PricingService` holds
  versioned price changes (integer milli-cents/unit); overage is
  rated at the event's `occurred_at` in whole cents, falling back to
  the entitlement's stored price when the stream has none.
- Reconciliation by pre-ingestion timestamp (ADR-0017): `ingested_at`
  stamped once at the edge (Flyway V4), carried across Kafka in the
  `x-meterflow-ingested-at` header, compared by
  `GET /api/v1/reconciliation` (raw events vs slow path vs fast
  path) and `scripts/reconcile.sql` queries 5–6.
- Hash-chained credit ledger (ADR-0017): `previous_hash` /
  `entry_hash` SHA-256 chain on every new ledger row (Flyway V5),
  verified by `GET /api/v1/reconciliation/ledger/{subject}`.
- Idempotency keys up to 255 chars (Flyway V6), Stripe's limit.
- Fixed a latent compile error in `EventIngestionService`: the
  6-arg constructor delegated with a `boolean` where the other
  constructor expects a `String` aggregation mode.
- Fixed `scripts/demo.sh`: the seeded demo API key is scoped to
  `customer-acme` only, so the `customer-globex` demo events now go
  without the key (it is optional) instead of 403ing; the script
  also demos the 5-minute window, reconciliation, and ledger-chain
  endpoints.
- Docs: `docs/architecture.md` rewritten around the fast/slow path,
  `docs/real-world-model.md` added (exact Stripe sources),
  `docs/data-model.md` and `docs/event-contracts.md` updated
  (V4–V6, FIVE_MINUTE, 255-char keys), OpenAPI spec extended with
  the three new endpoints (check-openapi still passes).

### Quality pass — exceptional-engineer bar (2026-12-10)

- Fixed `docker-compose.yml`: the `dashboard` service was indented
  under top-level `volumes:`, so it parsed as a volume, not a service
  — `docker compose --profile ui up dashboard` could not work.
  Verified with a YAML parse (service now listed, volumes clean).
- Added `docs/openapi.yaml` (30 paths, verified against the
  controllers, incl. metrics, DLQ, and demo-auth endpoints) +
  springdoc dependency and `OpenApiConfig`, so the live spec is served
  at `/v3/api-docs` (UI at `/swagger-ui.html`).
- Added `docs/data-model.md` (tables, constraints, and the four
  invariants, derived from the Flyway migrations V1–V3).
- Removed the placeholder `<url>https://example.invalid/meterflow</url>`
  from `pom.xml`; pinned the Surefire version (was left to Maven
  defaults); added JaCoCo reporting and Spotless formatting (bound to
  `verify`; fix drift with `./mvnw spotless:apply`).
- Fixed `.env.example`: `DEMO_PASSWORD_DEMO_*` was defined twice with
  different values (`Demo-Owner-2026!` vs `change-me-local-demo-only`);
  the last occurrence wins in `.env` parsing, so copying the file
  as-is would have broken `scripts/demo.sh` login. One definition now.
- Added `Makefile` (`make up`, `make test`, `make lint`, `make demo`,
  `make reconcile`); `./mvnw` wrapper (Maven 3.9.9, SHA-512-verified
  download) is now the pinned build entry point in CI and the Makefile.
- Frontend: added `.eslintrc.json`, `.prettierrc.json`, ESLint +
  Prettier devDeps. `next lint` previously dropped into an interactive
  prompt (no config, no eslint installed) and could not run in CI.
  Now: lint clean, format clean, typecheck clean, Vitest 6/6,
  `next build` clean (after clearing a stale `.next` cache that
  broke the first build attempt).
- CI: added the missing frontend job (lint, format check, typecheck,
  test, build, npm audit); JaCoCo reports upload on every run.
- README: CI badge is now an honest "pending first push" placeholder
  (the repo has not been pushed; the live badge comes with the first
  CI run); test counts corrected to 147 methods / 31 classes.
- Verification status: Java/Maven/Docker were not available in the
  build VM, so no Java test or coverage number is claimed — JaCoCo
  reports are wired into CI and the first CI run is the proof.

### Static analysis — SonarQube / SonarCloud (2026-12-10)

- `sonar-maven-plugin` (3.11.0.4183) + `sonar.*` properties in `pom.xml`
  (`projectKey Nawazmohammed313_meterflow`, local `sonar.host.url` default, JaCoCo XML
  coverage path, exclusions for generated code / `node_modules` / `target`).
- `sonar-project.properties` for the repo-wide scanner run (Java +
  TypeScript), and a CI `sonar` job
  (SonarCloud scan action) that runs build + tests + JaCoCo first, then
  the scan, and fails when the default Sonar quality gate is red.
- Local SonarQube option: `sonarqube` service in `docker-compose.yml`
  (opt-in `sonar` profile, dashboard `http://localhost:9000`),
  `SONAR_TOKEN` / `SONAR_HOST_URL` in `.env.example` (token via `.env` /
  CI secret only, never committed), `scripts/sonar-local.sh`, and
  `docs/SONAR.md`.
- Findings fixed by inspection in this pass: Extracted `security/TokenGenerator`: `ApiKeyService` and `RefreshTokenStore` shared identical SHA-256-hash + `SecureRandom` token code; both now delegate to the one class (which also narrows the old broad `catch (Exception e)` to `NoSuchAlgorithmException`).
- Verification status: no Sonar scan has been run yet (no JVM/Maven,
  Docker, or Sonar server in the build environment), so the first real
  scan — local or CI — is still the proof. See `docs/SONAR.md`.


### Scalability, reliability, observability (2026-12-10)

- ADR-0012 + `docs/scalability.md`, `docs/reliability.md`,
  `docs/failure-modes.md`, `docs/alerts.md`, `docs/chaos-tests.md`,
  `docs/roadmap.md`: stateless horizontal scaling (HPA 2–6, PDB in
  `k8s/scaling.yaml`), HikariCP pool, Flyway V2 hot-path indexes,
  cursor pagination (`platform.CursorPage`) on usage reads, Redis
  metrics-catalogue cache (5-min TTL, eager invalidation, fail open),
  Kafka `usage-events` 3 partitions keyed by subject, bounded async
  executor (CallerRunsPolicy).
- **Durable DLQ:** `DeadLetterPublisher` now persists a `dlq_events`
  row before sending to `usage-events-dlq`; `DlqReplayService` +
  `DlqAdminController` (`GET /api/v1/dlq`, `POST
  /api/v1/dlq/{id}/replay`) replay the original payload with the
  original `transaction_id`. Replay is manual and audited — never
  automatic. DLQ admin endpoints are ops-network-gated until the auth
  pass covers them.
- Reliability: Resilience4j breakers (`kafka-publish`, `kafka-dlq`)
  + `RetryPolicies` full-jitter backoff, timeouts everywhere,
  graceful shutdown (30 s), liveness/readiness probes, Flyway V2,
  backup/PITR/Patroni failover notes (documented, not implemented —
  local stack is single Postgres).
- Observability: `logback-spring.xml` structured logging with
  correlation/trace/span ids, `CorrelationIdFilter`,
  `MeterflowMetrics` extended (DLQ + cache counters),
  OpenTelemetry tracing + Jaeger, `prometheus/alert-rules.yml`
  `meterflow-reliability` group (5 rules),
  `grafana/provisioning/dashboards/meterflow-scalability.json`
  (8 panels, auto-provisioned), new `docs/observability.md`.
- Load test `load-tests/k6-ingest.js` rewritten (ingest + retry,
  batch with duplicate, cursor-page walk); chaos script
  `scripts/chaos-test.sh` (Kafka/Redis/Postgres down). Neither has
  been run in this environment — targets only, no results claimed.
- New tests: `RetryPoliciesTest`, `CursorPageTest`,
  `CorrelationIdFilterTest`, `CircuitBreakerTest`,
  `DlqReplayServiceTest`, `AggregationCursorPageTest`,
  `BillableMetricCacheTest`, `RateLimitRedisDownTest`. Written, not
  run here (no Java/Maven in this environment).

### Authentication & authorisation (2026-12-10)

- Real auth (ADR-0013, `SECURITY.md`): OAuth2 JWT resource server,
  RBAC (Owner/Admin/Member/Read-only), 15-min access tokens,
  rotating refresh tokens with reuse detection (replay revokes the
  whole family), logout/session revocation, bcrypt demo passwords
  from env vars, 5-failure/15-min lockout (423) + 30/min per-IP auth
  rate limit, TOTP MFA (opt-in), OIDC config interface, Owner-only
  invitations, audit log. Demo issuer local-only (ephemeral RSA
  key, `/.well-known/jwks.json`); a real IdP replaces it by
  configuration. No production IdP, MFA enforcement, live
  breached-password check, or CAPTCHA is claimed.
- Subject allow-list is the tenant boundary: the JWT `subjects`
  claim is enforced by `@PreAuthorize` on every subject-scoped
  endpoint (wrong subject → 403). Full Postgres RLS stays a
  roadmap item, honestly labelled.
- Scoped API keys (`security/ApiKeyService.java`): `mf_live_…`
  secrets, SHA-256 hashed at rest, scopes, per-key rate limits,
  rotation, revocation, last-used tracking; endpoints under
  `/auth/api-keys` (Owner/Admin). A key alone authenticates
  nothing — ingest still needs a JWT; the key must agree with the
  token on tenant and subject. Seeded demo key `demo-key-001`.
  The old `anonymous` rate-limit bucket is gone.
- 47 new security tests (see `SECURITY.md` for the list) + 4
  updated controller tests. Written in a VM without Java/Maven;
  `mvn test` is still required before claiming a green build.
- Dashboard: `/login` (demo login + MFA step/setup), `/api-keys`,
  token refresh on 401, role-gated ingest/top-up/create-metric
  buttons. Demo script and README walkthrough sign in first.

### Microservices where they add value (2026-12-10)

- Flyway renumber (2026-12-10, found during verification): the
  scalability pass had added `V2__scalability_indexes_and_dlq.sql`
  alongside this pass's `V2__aggregation_processed.sql` — two
  migrations with version 2, which Flyway rejects at startup. The
  scalability file was renumbered to `V3__scalability_indexes_and_dlq.sql`
  (content untouched, header version updated); no V3 existed and
  nothing references the old filename. The same collision existed
  in ledgerflow (two V4s); see its CHANGELOG.
- `docs/service-map.md` + ADR-0010: service boundaries. One backend
  service by default, two deployables in the split shape. Aggregation
  is the split point; ingestion stays (it owns the dedup key) and
  entitlement moves with the worker (it reads aggregates). No gateway
  wired (documented, not faked).
- ADR-0011 + `AggregationWorker` / `AggregationApplier`: the async
  aggregation split point, implemented and gated by
  `meterflow.aggregation.mode` (default `sync`, unchanged behaviour).
  In `async` mode ingest persists the raw event and publishes it to
  `usage-events` after commit; the worker (own consumer group
  `meterflow-aggregation`, own listener thread pool — the bulkhead)
  applies aggregation + entitlement exactly once via the
  `aggregation_processed` dedup marker (migration `V2`). New tests:
  `AggregationApplierTest`, `AggregationWorkerTest`.
- Honest gap, stated in ADR-0011: a crash between commit and publish
  leaves an event persisted but never aggregated. Detectable by
  `scripts/reconcile.sql` and counted in
  `meterflow.aggregation.publish_failed`; the fix (transactional
  outbox) is the documented follow-up, not built here.
- Split shape is opt-in (`docker-compose.split.yml`, profile `split`);
  K8s manifests for both deployables in `k8s/`; Prometheus scrape job
  + alert rule for publish failures (`prometheus/alert-rules.yml` —
  the file `prometheus.yml` already referenced but did not exist).
  Fixed the app healthcheck to use `wget` (the image has no `curl`).
- Java tests for the above were written in a VM without Java/Maven and
  have not been run yet — `mvn test` is still required before claiming
  a green build.

### Edge cases (2026-12-10)

- See `EDGE_CASES.md` for the full table. Highlights: shared
  `EventValidator` gate for REST and Kafka (blanks, negatives, >4
  decimals, clock skew beyond 5 min rejected before any idempotency
  key is claimed); Redis-outage fail-open to the Postgres unique
  constraint; window-boundary / late / out-of-order aggregation;
  allowance-straddling and exact-balance entitlement edges;
  entitlement-period guard; negative/zero top-up rejection; per-event
  batch isolation (`FAILED` results instead of aborting the batch);
  `Retry-After` minimum 1s (was 0 at the default limit); null/blank
  API key bucketed as `anonymous`.
- Java tests for the above were written in a VM without Java/Maven and
  have not been run yet — `mvn test` is still required before claiming
  a green build.

### Security (2026-12-10)

- `SECURITY.md`: threat model, auth/RBAC, subject scoping, rate
  limiting, replay protection, audit trail, secrets, scanning,
  disclosure note.
- Added `EventIngestionControllerSecurityTest` (429 + `Retry-After`,
  `anonymous` default bucket, per-key independence, 100-event batch
  cap) and `UsageEventRepositoryParameterizationTest` (SQL-injection
  payloads match nothing; hostile values round-trip exactly).
- Dependency scanning in CI: dependency-review on PRs, Dependabot
  (Maven).
- Honest gaps recorded: no auth/RBAC, no full RLS tenant isolation
  (roadmap, `SECURITY.md`).

### Added

- Kafka dead-letter topic (`usage-events-dlq`), `DeadLetterPublisher`,
  and DLQ replay runbook (`docs/runbooks/dlq-replay.md`).
- `docs/architecture.md` (C4), `docs/event-contracts.md`,
  `docs/security.md`, incident runbook, reconciliation SQL
  (`scripts/reconcile.sql`).
- ADRs 0006–0009: Kafka vs synchronous ingestion, outbox vs polling
  vs synchronous aggregation, one Postgres database per service, and
  why Stripe lives in centledger, not here.
- k6 load-test script (`load-tests/k6-ingest.js`) and a results file
  that records targets and the reproduction method — no measured
  numbers yet (see `load-tests/RESULTS.md`).
- `REVIEW.md` and `PORTFOLIO.md`.

## [0.1.0] — 2026-12-09

### Added

- Original real-time usage metering / event ingestion platform:
  Java 21, Spring Boot 3.3, Maven, Kafka (KRaft), PostgreSQL 16,
  Redis 7, Prometheus + Grafana, Docker Compose, GitHub Actions CI.
- REST + Kafka ingestion converging on one `EventIngestionService`,
  with idempotency on `(transaction_id, subject)` — Redis fast path,
  Postgres unique constraint as the guarantee.
- Incremental hourly/daily windowed aggregation via atomic Postgres
  upsert (`ON CONFLICT … DO UPDATE`).
- Billable metrics (`api_calls`, `tokens_used`, `active_seats`),
  entitlements, and prepaid credits as an append-only ledger with
  overage flagging (`OVERAGE_EXCEEDED`, never silently dropped).
- Redis token-bucket rate limiting per API key (`429` + `Retry-After`).
- Micrometer / Prometheus metrics and a Grafana dashboard JSON.
- Flyway `V1__init.sql` with seeded demo metrics and one demo
  entitlement (synthetic data only).
- Unit tests (JUnit 5 / Mockito) and a Testcontainers integration
  test (Postgres + Kafka + Redis); ADRs 0001–0005.

## Roadmap (what is next, in order)

1. **Measure the load test.** Run `load-tests/k6-ingest.js` on stated
   hardware and record the first dated entry in `load-tests/RESULTS.md`.
   Until then, all latency figures are targets, not results.
2. **OAuth2 resource server + per-tenant API keys.** Replace the demo
   `X-Api-Key` header with real authentication and RLS tenant
   isolation (pattern already demonstrated in centledger).
3. **Kafka Streams aggregation** behind a flag, for the volume where
   synchronous upserts stop being the right trade-off (ADR-0003).
4. **ClickHouse sink** for analytics rollups (ADR-0004) — wired, not
   just profiled.
5. **Outbox** if a second service needs ingest notifications (ADR-0007).
