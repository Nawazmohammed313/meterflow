# Observability (meterflow)

Decisions: ADR-0012. Alerts: `docs/alerts.md`. Dashboards:
`grafana/meterflow-dashboard.json` (overview) and
`grafana/provisioning/dashboards/meterflow-scalability.json`
(this pass, auto-provisioned).

## What is wired up

- **Spring Boot Actuator:** `health`, `info`, `metrics`, `prometheus`
  are exposed (`application.yml`). `GET /actuator/health` is the
  readiness signal; liveness and readiness probes are enabled
  (`management.endpoint.health.probes.enabled=true`).
- **Prometheus:** scrapes `app:8080/actuator/prometheus` every 15 s
  (`prometheus/prometheus.yml`); alert rules in
  `prometheus/alert-rules.yml` are loaded via `rule_files`.
- **Grafana:** provisioned dashboards in
  `grafana/provisioning/dashboards/` — the overview dashboard plus
  the scalability dashboard (8 panels: ingest, DLQ, usage p99,
  errors, rate limits, pool, cache).
- **Structured logging:** `logback-spring.xml` — logfmt with
  `correlationId`, `traceId`, `spanId`; `CorrelationIdFilter`
  generates/propagates `X-Correlation-Id` on every HTTP request and
  the Kafka consumer restores it into MDC from the record headers.
- **Metrics:** `MeterflowMetrics` — ingestion by outcome
  (accepted/duplicate/failed/rate-limited), DLQ recorded/replayed,
  cache hits/misses, fast-path events/windows closed, reconciliation
  runs/mismatches. Counters are by outcome, never by subject —
  subjects are high-cardinality and must never be a label.
- **Distributed tracing:** micrometer-tracing-bridge-otel + OTLP
  exporter; Jaeger all-in-one in `docker-compose.yml`. Sampling 1.0
  locally, 0.1 in the k8s ConfigMap.
- **Health/readiness:** liveness + readiness probes (DB, Redis,
  Kafka). A pod whose Postgres is down leaves rotation; a pod whose
  Redis is down stays ready — rate limiting fails open by design.

## What is NOT wired up (stated, not faked)

- **Kafka consumer lag** has no Grafana panel: the app does not export
  a lag metric. Check lag with
  `kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group meterflow-ingestion`.
- **No Alertmanager in the local stack:** alert rules evaluate and
  show in Prometheus; notifications need an Alertmanager wired up
  later.
- **No screenshot is bundled:** no benchmark or long run has been
  executed, so there is no real Grafana screenshot to show. A
  screenshot belongs here after the first real run.

## Key metrics to watch

| Signal | Source | Why |
|---|---|---|
| `meterflow_events_ingested_total` by outcome | Prometheus | Ingest health vs duplicate rate |
| `meterflow_dlq_recorded_total` | Prometheus | Poison events — see `docs/runbooks/dlq-replay.md` |
| `http_server_requests_seconds` p99 | Prometheus / Grafana | Latency vs the 500 ms target |
| `meterflow_events_rate_limited_total` | Prometheus | Rate-limit pressure (a correct outcome, not an error) |
| Kafka consumer lag | `kafka-consumer-groups.sh` | Ingestion backlog |
| Aggregates vs raw events | `scripts/reconcile.sql` | The correctness check after any incident |
| `meterflow_fast_path_events_total` | Prometheus | Fast-path feed — should track ingest |
| `meterflow_reconciliation_mismatches_total` | Prometheus | Slow path disagreeing with raw events — alert on any increase |
| `meterflow_aggregation_async_total{outcome="applied"}` vs `meterflow_events_ingested_total` | Prometheus | Async worker lag (ADR-0011) |
