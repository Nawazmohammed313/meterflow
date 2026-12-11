package com.meterflow.stream;

import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.model.UsageEvent;
import java.time.Instant;

/**
 * The event-bus envelope: the ingest payload plus the reconciliation metadata Stripe's
 * usage-based-billing design requires.
 *
 * <p>Stripe runs its stream processing active-active in two regions and restores consistency
 * between the two copies with event metadata — "a standardised timestamp generated <em>before</em>
 * the two Flink apps, plus event type/source" ("How we built it: Usage-based billing", 2025-01-28).
 * meterflow has two paths instead of two regions (the in-memory fast path and the durable slow
 * path), and the same rule applies: the timestamp must be stamped once, at the edge, before the
 * paths split, so both copies of an event carry the same value and can be compared.
 *
 * <p>{@code ingestedAt} is that timestamp: captured once in {@code EventIngestionService.ingest}
 * before validation, persisted on the {@code usage_events} row, carried across Kafka in the {@code
 * x-meterflow-ingested-at} record header (the Kafka value stays the plain {@link
 * UsageEventRequest}, so external producers are unaffected), and restored by the aggregation
 * worker. It is <em>not</em> the client's {@code occurred_at} (when the usage happened) and it is
 * <em>not</em> the database {@code received_at} default (when the row was written) — it is when
 * the edge first saw the event, which is the only instant both paths share.
 */
public record EdgeEventEnvelope(
    UsageEventRequest request, Instant ingestedAt, UsageEvent.IngestionSource source) {

  /** Kafka record header carrying {@link #ingestedAt} on the async path. ISO-8601. */
  public static final String INGESTED_AT_HEADER = "x-meterflow-ingested-at";

  /** Build an envelope stamped now — the edge entry point. */
  public static EdgeEventEnvelope stampedNow(
      UsageEventRequest request, UsageEvent.IngestionSource source) {
    return new EdgeEventEnvelope(request, Instant.now(), source);
  }

  /** Parse the header value the edge wrote; empty when the header is absent or malformed. */
  public static java.util.Optional<Instant> parseHeader(String headerValue) {
    if (headerValue == null || headerValue.isBlank()) {
      return java.util.Optional.empty();
    }
    try {
      return java.util.Optional.of(Instant.parse(headerValue.trim()));
    } catch (java.time.format.DateTimeParseException e) {
      return java.util.Optional.empty();
    }
  }
}
