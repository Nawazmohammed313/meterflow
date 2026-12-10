# Alerts (meterflow)

Rules: `prometheus/alert-rules.yml` (loaded by Prometheus via
`rule_files`). The file has two groups: `meterflow-aggregation`
(pre-existing, ADR-0011 — async aggregation publish failures) and
`meterflow-reliability` (this pass, ADR-0012). Notifications need an
Alertmanager — not bundled in the local stack — so these rules
evaluate and show in the Prometheus UI; each one names the runbook
that fixes it. Dashboards: `grafana/meterflow-dashboard.json`
(overview) and
`grafana/provisioning/dashboards/meterflow-scalability.json`
(this pass, auto-provisioned).

| Alert | Condition | Severity | Runbook |
|---|---|---|---|
| `MeterflowAggregationPublishFailed` | `increase(meterflow_aggregation_publish_failed_total[5m]) > 0` | warning | ADR-0011, `scripts/reconcile.sql` |
| `MeterflowAppDown` | `up{job="meterflow"} == 0` for 1m | critical | `docs/runbooks/incident.md` |
| `MeterflowDlqReceiving` | `increase(meterflow_dlq_recorded_total[15m]) > 0` | warning | `docs/runbooks/dlq-replay.md` |
| `MeterflowErrorRateHigh` | 5xx rate > 1% for 5m | warning | `docs/runbooks/incident.md` |
| `MeterflowP99High` | p99 > 500 ms for 10m | warning | `docs/scalability.md` |
| `MeterflowRateLimitedHigh` | `increase(meterflow_events_rate_limited_total[5m]) > 100` | warning | `docs/runbooks/incident.md` |

## What is deliberately not alerted on

- **Kafka consumer lag:** the app does not export a lag metric, so
  there is no rule for it. Lag is checked with
  `kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group meterflow-ingestion`.
- **DLQ pending count as a gauge:** the pending count lives in
  Postgres (`GET /api/v1/dlq` shows it); the alert fires on the
  *rate* of new DLQ arrivals, which is what a new problem looks
  like. A stale pending DLQ is an ops queue to work through, not a
  page — but it should be reviewed daily.

## Tuning guidance

Thresholds are starting points for the local stack, not SLAs. After
the first real load run (`load-tests/RESULTS.md`), set the p99 and
error-rate thresholds from measured baselines.
