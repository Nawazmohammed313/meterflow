# ADR-0006: Kafka vs synchronous ingestion — both, one service

- Status: Accepted
- Date: 2026-12-09

## Context

Producers differ: some clients can only call REST, others already
publish to Kafka. We need one metering behaviour, not two systems
that drift apart.

## Decision

Both paths exist and converge on `EventIngestionService`:

- **REST** (`POST /api/v1/events`): synchronous, immediate response
  (202 ACCEPTED / 200 DUPLICATE). The caller learns the outcome now.
  Best for interactive clients and for retries, which need a clear
  duplicate signal.
- **Kafka** (`usage-events` topic): asynchronous, decoupled, buffered.
  Best for high-volume producers and for replay. The consumer acks
  only after the ingest transaction commits; failures go to the DLQ
  (`usage-events-dlq`), never into a retry loop.

## Alternatives considered

- **Kafka only:** cleaner internally, but forces every client onto
  Kafka and gives no synchronous duplicate signal.
- **REST only:** simpler, but no buffering — a burst or a downstream
  outage becomes client-visible immediately, and there is no replayable
  log.
- **Two separate ingest implementations:** rejected — duplicate logic
  in two places is how double-counting bugs are born.

## Consequences

- Behaviour (validation, dedup, aggregation, credits) is identical
  regardless of path, because there is one service to test.
- REST latency includes the full transaction; Kafka latency is
  decoupled from the producer. Both are measured separately
  (`meterflow.ingestion.latency`).
- A future Kafka Streams aggregation job (ADR-0003) would consume the
  same topic without changing producers.
