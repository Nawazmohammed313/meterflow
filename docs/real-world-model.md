# How meterflow models Stripe (real-world model)

> **Original code, modelled architecture, no affiliation.** meterflow
> is an original project written from scratch in Java. Its
> usage-based-billing shape is *modelled on* Stripe's published
> architecture — the engineering blog posts and docs listed below.
> It contains **no copied code** from Stripe, no Stripe SDK, no
> Stripe API key, and no Stripe account. It is **not affiliated with,
> endorsed by, or connected to Stripe** in any way. Stripe's scale
> numbers are quoted here only to say what meterflow does *not*
> claim: this repo claims no throughput, availability, or scale
> figure of its own.

## The exact sources

All links were verified live on 2026-12-11 (see
`~/workspace/research_notes/real-company-payment-billing-projects-20261211-0148/report.md`
for the verification notes). Only these primary Stripe sources were
used as the model; third-party reconstructions were not used.

| # | Source | What meterflow takes from it |
| --- | --- | --- |
| 1 | **"How we built it: Usage-based billing"**, Taras Mitran & Karan Dhabalia, 2025-01-28 — https://stripe.com/blog/how-we-built-it-usage-based-billing | The whole shape: async edge → event bus; fast path (30-second in-memory tumbling window) / slow path (5-minute window to a transactional ledger); pricing as a stream zipped to usage; reconciliation by a timestamp generated *before* the two pipelines split. |
| 2 | **"Ledger: Stripe's system for tracking and validating money movement"**, stripe.dev — https://stripe.dev/blog/ledger-stripe-system-for-tracking-and-validating-money-movement | Immutability (published transactions cannot be deleted or modified; corrections are revert + reprocess) and double-entry as a correctness proof. meterflow's credit ledger is append-only and hash-chained; revert-not-mutate is the rule. |
| 3 | **"Stripe's payments APIs: The first 10 years"**, stripe.dev — https://stripe.dev/blog/payment-api-design | The state-machine lesson (one server-side state machine; fulfilment off the critical path). Informative background; meterflow's ingestion state machine (ACCEPTED → DUPLICATE on retry) follows the same "one outcome, no lost update" shape. |
| 4 | **"Scaling your API with rate limiters"**, 2017-03-30 — https://stripe.com/blog/rate-limiters | Token bucket in Redis, fail open on limiter failure, 429 with an actionable message. meterflow's rate limiting already followed this; it is unchanged by this change. |
| 5 | **Idempotent requests** (docs) — https://docs.stripe.com/api/idempotent_requests | Keys ≤ 255 chars, V4 UUID recommended, retained ≥ 24 h, reuse with different parameters errors, retries return the saved response. meterflow adopts the 255-char limit and the ≥ 24 h retention (7-day Redis TTL + permanent Postgres constraint); saved-response replay is a documented follow-up, not implemented (ADR-0014). |
| 6 | **Receive Stripe events in your webhook endpoint** (docs) — https://docs.stripe.com/webhooks | At-least-once, unordered, untrusted until verified; verify the signature on the raw body; dedupe on `event.id`. meterflow has no Stripe webhooks (ADR-0009); the principle is applied to its own event bus instead — at-least-once Kafka delivery, dedup on `transaction_id`, ack only after the transaction commits. |
| 7 | **How subscriptions work** (docs) — https://docs.stripe.com/billing/subscriptions/overview | Subscription lifecycle and the Product → Price → Subscription → Invoice → PaymentIntent chain. Background only: meterflow is the metering layer upstream of billing, not the subscription system. |

Secondary references (patterns only, not Stripe): OpenMeter / Lago
metering shapes, as surveyed in
`~/workspace/research_notes/best-payment-billing-projects-20261211-0145/report.md`
— billable metrics, windowed aggregation, entitlements, idempotent
ingestion by `transaction_id`. Same rule: architecture patterns only,
no copied code (Lago is AGPL-3.0; nothing from it is in this repo).

## How each Stripe pattern maps to code

| Stripe pattern | meterflow implementation | Where |
| --- | --- | --- |
| Stateless edge: auth/validation, then straight onto the event bus | REST controller + `EventIngestionService.ingest` (validate, rate-limit, stamp) → Kafka `usage-events` | `api/EventIngestionController.java`, `ingestion/EventIngestionService.java` |
| Fast path: 30s tumbling window, in-memory, for alerts / credit exhaustion | `FastPathWindowStore` (30s windows) + `FastPathWindowEvictor`; read at `GET /api/v1/usage/fast/{subject}` | `stream/` |
| Slow path: 5-min window to a transactional ledger, absorbs delayed/out-of-order events | `FIVE_MINUTE` Postgres upserts in `AggregationService`; hash-chained credit ledger | `aggregation/AggregationService.java`, `entitlement/EntitlementService.java` |
| Pricing as a stream zipped to usage events | `PricingService` (versioned price changes, milli-cents/unit) rated at the event's `occurred_at` | `pricing/` |
| Reconciliation by pre-ingestion timestamp metadata | `ingested_at` stamped at the edge, carried in a Kafka header, compared by `ReconciliationService` | `stream/EdgeEventEnvelope.java`, `reconciliation/` |
| Immutable ledger, revert not mutate | Append-only `credit_ledger` + SHA-256 hash chain; corrections are new reversing rows | `ledger/LedgerHashChain.java` |
| Idempotency-Key ≤ 255 chars, ≥ 24 h retention | `transaction_id` ≤ 255 (Flyway V6), Redis TTL 7 days, Postgres unique constraint | `ingestion/EventValidator.java` |

## What was deliberately NOT taken from Stripe

- **No active-active dual region.** Stripe runs Flink active-active
  in two regions; meterflow runs one process (plus an optional async
  worker). The reconciliation metadata exists so a second copy could
  be compared; there is no second copy.
- **No Flink / Kafka Streams.** The slow path is Postgres upserts.
- **No saved-response idempotency replay.** A duplicate returns a
  fresh `DUPLICATE` result, not the stored original response.
- **No Stripe integration at all.** No keys, no SDK, no webhooks
  (ADR-0009). Stripe is the model, not a dependency.
- **No Stripe scale claims.** Stripe's post cites 100,000
  events/second per business and 99.999% edge availability.
  meterflow cites no throughput or availability number anywhere.

## How to verify the mapping

1. Read ADR-0014 (the decision), ADR-0015 (fast/slow path),
   ADR-0016 (pricing stream), ADR-0017 (reconciliation + ledger).
2. Run the stack (`docker compose up --build`), ingest the demo
   events (`./scripts/demo.sh`), then:
   - `GET /api/v1/usage/fast/customer-acme?metric=api_calls` — the
     fast path, while its windows are still open.
   - `GET /api/v1/usage/customer-acme?metric=api_calls&window=FIVE_MINUTE&from=...&to=...`
     — the slow path.
   - `GET /api/v1/reconciliation?subject=customer-acme&metric=api_calls&from=...&to=...`
     — the two paths compared against raw events.
   - `GET /api/v1/reconciliation/ledger/customer-acme?metric=api_calls`
     — the ledger hash chain.
3. Read the tests: `stream/`, `pricing/`, `ledger/`,
   `reconciliation/` under `src/test/java/com/meterflow/`.
