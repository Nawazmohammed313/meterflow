# ADR-0014: Modelling Stripe's usage-based billing — what was taken, what was not

- Status: Accepted
- Date: 2026-12-10
- Parent: ADR-0003 (incremental aggregation), ADR-0011 (aggregation split point)

## Context

meterflow meters usage so a billing run can charge for it. The best
published description of how that problem is solved at scale is
Stripe's "How we built it: Usage-based billing" (Taras Mitran & Karan
Dhabalia, 2025-01-28) plus Stripe's Ledger post and its idempotency /
webhook docs — all listed with links in
[`docs/real-world-model.md`](real-world-model.md). The question this
ADR answers is: which of Stripe's patterns does meterflow adopt, which
does it deliberately not adopt, and why — so a reviewer can see the
line between "modelled on" and "copied".

## Decision

Adopt, as architecture patterns (original code, written from scratch):

1. **Async edge → event bus.** The edge does stateless
   auth/validation/rate-limiting and stamps the event, then hands it to
   the bus; no synchronous database transaction sits on the high-volume
   path. In meterflow the edge is the REST controller +
   `EventIngestionService.ingest` up to the raw-event persist, and the
   bus is Kafka `usage-events`.
2. **Fast path / slow path.** A 30-second in-memory tumbling window
   for near-real-time reads; a 5-minute window to the transactional
   ledger for the numbers that get billed. See ADR-0015.
3. **Pricing as a stream.** Prices are a stream of changes zipped
   against the usage stream at aggregation time, never baked into raw
   events. See ADR-0016.
4. **Reconciliation by pre-ingestion metadata.** Every event carries a
   timestamp generated before the paths split; the two copies are
   compared on it. See ADR-0017.
5. **Immutable, append-only ledger; revert, don't mutate.** Corrections
   are new reversing rows. See ADR-0017.
6. **Idempotency as an API contract.** Keys ≤ 255 chars, retained well
   past Stripe's ≥ 24 h minimum (Redis TTL 7 days, Postgres unique
   constraint forever), duplicates absorbed, never errors.

## Deliberate deviations (the edge is not Stripe's edge)

- **Durable-first persist.** Stripe's UBB edge is fire-and-forget
  onto the bus: it does no database write at all, and failures are
  invisible to the caller (Stripe compensates with real-time Dashboard
  tracing + webhooks on validation failure). meterflow persists the
  raw event synchronously in the ingest transaction and returns 202
  only after the row exists. That is the Adyen PAL pattern
  (stateless edge, local Postgres queue) rather than Stripe's pure
  edge — chosen because this portfolio's correctness bar is "never
  lose an event", and the local Postgres *is* the queue. The cost is
  one indexed insert on the ingest path; at this scale that is the
  right trade.
- **No active-active dual pipeline.** Stripe runs Flink active-active
  in two regions processing the same event, and reconciles the two
  copies. meterflow has two paths (fast/slow) in one process, not two
  regions. The reconciliation metadata exists so a second copy *could*
  be compared; there is no second copy to compare yet.
- **No Flink / Kafka Streams.** The slow path is Postgres upserts in
  the same process (sync mode) or a Kafka consumer worker (async
  mode). A stream processor is the right answer at millions of
  events/minute (ADR-0003); it is a second runtime this service does
  not need yet.
- **No saved-response idempotency replay.** Stripe saves the status
  code + body of the first request and returns the saved response on
  retry. meterflow returns a fresh `DUPLICATE` result with the same
  fields. The observable contract (same transaction, same outcome,
  counted once) is identical; storing full responses is a follow-up,
  not a correctness gap — but it is a gap in fidelity to Stripe, and
  it is stated here rather than implied away.
- **No Stripe integration.** Unchanged from ADR-0009: no Stripe keys,
  no webhook endpoint, no Stripe SDK. Stripe is the *model*, not a
  dependency. Webhook handling lives in centledger.

## Consequences

- The ingest path is: validate → stamp → dedup → persist → fast path
  → slow path (or publish-after-commit in async mode). Every step is
  in `EventIngestionService.ingest` and each is independently testable.
- `ingested_at` exists on every event (Flyway V4) and travels across
  Kafka in a record header, so the worker's copy carries the edge's
  stamp.
- `transaction_id` accepts up to 255 chars (Flyway V6), matching
  Stripe's limit; the 128-char limit it replaced is documented as a
  superseded decision, not silently widened.
- Money: rating is computed in whole cents (`long`); stored money
  remains exact-decimal `NUMERIC(19,4)` — never float/double. A full
  migration of the stored columns to cents-as-BIGINT is a documented
  follow-up (ADR-0016), not something this ADR pretends is done.

## What was deliberately NOT copied

- No Stripe code, SDK, API, or sample was copied or vendored. The
  only Stripe artefacts in this repo are the URLs in
  `docs/real-world-model.md` and the pattern names in these ADRs.
- No Stripe scale numbers are claimed (no "100,000 events/second",
  no availability figure). The README claims no scale at all.
- No affiliation with Stripe is claimed anywhere.
