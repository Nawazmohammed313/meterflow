# Roadmap (meterflow)

## Next: the queued ledger-agent (not built here)

A fourth project, **ledger-agent**, is queued after ledgerflow,
meterflow, and centledger are live: an AI agent for billing
operations (natural-language ledger queries, anomaly detection, a
reconciliation assistant with human review, RAG, tool-calling, audit
trail). It is **not built in this repo**. The events it will consume
from meterflow are:

- `usage-events` — the usage stream, keyed by subject, for
  natural-language usage questions ("how many API calls did
  customer-acme make last week?").
- The windowed aggregates (`GET /api/v1/usage/{subject}/page`) for
  cheap historical answers — the agent should query aggregates, not
  scan raw events.
- The durable DLQ (`GET /api/v1/dlq`) for anomaly detection input:
  poison events are often the first sign of a broken producer.

Every event carries `transaction_id` (dedup) and the ingestion path
propagates correlation ids; the agent must deduplicate like any
other consumer, and any action it proposes that moves money goes
through human review.

The same standards apply to it as to the first three projects
(clean code, feature-branch → PR → main, no hiring-manager framing
in docs, real-world authn/authz, security, edge cases, scalable /
reliable / observable / event-driven, no backdating, All Rights
Reserved). Deployment is local-only, like the first three:
docker-compose + Kubernetes manifests in `k8s/`; no cloud
deployment, no container-registry push, no live demo URL.

## After that (this service)

- HPA on consumer lag (Prometheus adapter for custom metrics).
- Consumer-lag metric export + alert.
- More partitions + listener concurrency, measured from lag.
- ClickHouse sink for high-volume aggregates (ADR-0004, optional).
- Read replicas for the usage-query path.
