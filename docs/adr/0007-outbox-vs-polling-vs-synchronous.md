# ADR-0007: Transactional outbox vs polling vs synchronous aggregation

- Status: Accepted
- Date: 2026-12-09

## Context

Ingest writes a raw event and updates aggregates and credits. If those
writes are not atomic, a crash can leave an event counted but not
aggregated (or vice versa). The standard fixes are a transactional
outbox, a polling publisher, or doing it synchronously in one transaction.

## Decision

**Synchronous, in one transaction** (for this service, at this scale):

- `EventIngestionService.ingest()` persists the event, applies the
  hourly/daily upserts, and applies the credit check inside a single
  `@Transactional` method. Either all of it commits or none of it does.
- No outbox table, no polling publisher, no second writer.

## Alternatives considered

- **Transactional outbox** (write event + outbox row atomically, relay
  publishes to Kafka): the right pattern when *another service* must be
  notified reliably — it is used in the sibling project ledgerflow,
  where billing events fan out to invoicing and reconciliation. In
  meterflow the consumers of an ingest are all in this service's own
  database, so an outbox would add a table, a relay, and a failure mode
  for no benefit.
- **Polling publisher / CDC (Debezium):** same objection, plus an
  external dependency (Kafka Connect / Debezium) for a problem the
  transaction already solves.
- **Eventual aggregation via a batch job:** rejected in ADR-0003 —
  aggregates would lag and the job is a new failure mode.

## Consequences

- The ingest path is the only writer; there is no dual-write problem.
- If a future requirement adds a cross-service notification (e.g.
  "tell billing when a customer exhausts credits"), that is the point
  to add an outbox — and ledgerflow is the in-portfolio reference for
  how it is done. The trigger for that change is a second service
  needing the event, not volume alone.
- Ingest latency includes the aggregate upserts; see the performance
  targets in `load-tests/RESULTS.md`.
