package com.meterflow.ingestion;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/**
 * Edge validation for usage events, applied in {@link EventIngestionService} so the REST and Kafka
 * paths enforce exactly the same rules. Bean validation ({@code @Valid}) only runs on the REST
 * path; a Kafka record bypasses it entirely, so this is the real gate.
 *
 * <p>Rules:
 *
 * <ul>
 *   <li>Blank {@code transaction_id} / {@code subject} / {@code type} are rejected — an event
 *       without an idempotency key cannot be deduped, and one without a subject cannot be billed.
 *   <li>{@code value} must be present, {@code >= 0}, and have at most 4 decimal places (the
 *       Postgres column is {@code NUMERIC(19,4)}; a 5-decimal value would fail at insert time,
 *       after the Redis key was already claimed). Negative usage is not a refund — refunds are
 *       credit-ledger operations.
 *   <li>{@code occurred_at} must be present. Events up to {@link #MAX_FUTURE_SKEW} in the future
 *       are accepted (producer clock skew); anything further ahead is rejected so a skewed producer
 *       cannot create aggregates in a future window that billing then has to explain. Late-arriving
 *       events (any age in the past) are accepted: they land in their {@code occurred_at} window,
 *       not the received window.
 * </ul>
 */
public final class EventValidator {

  /** Producer clocks may run this far ahead; beyond it, reject. */
  public static final Duration MAX_FUTURE_SKEW = Duration.ofMinutes(5);

  /** Idempotency keys are at most 255 chars (Stripe's Idempotency-Key limit; see ADR-0014). */
  public static final int MAX_TRANSACTION_ID_LENGTH = 255;

  /** Postgres NUMERIC(19,4) for the value column. */
  public static final int MAX_VALUE_SCALE = 4;

  private EventValidator() {}

  public static void validate(UsageEventRequest request) {
    validate(request, Instant.now());
  }

  public static void validate(UsageEventRequest request, Instant now) {
    if (request == null) {
      throw new IllegalArgumentException("event must not be null");
    }
    if (request.transactionId() == null || request.transactionId().isBlank()) {
      throw new IllegalArgumentException("transaction_id must not be blank");
    }
    if (request.transactionId().length() > MAX_TRANSACTION_ID_LENGTH) {
      throw new IllegalArgumentException(
          "transaction_id must be at most " + MAX_TRANSACTION_ID_LENGTH + " characters");
    }
    if (request.subject() == null || request.subject().isBlank()) {
      throw new IllegalArgumentException("subject must not be blank");
    }
    if (request.type() == null || request.type().isBlank()) {
      throw new IllegalArgumentException("type must not be blank");
    }
    BigDecimal value = request.value();
    if (value == null) {
      throw new IllegalArgumentException("value must not be null");
    }
    if (value.signum() < 0) {
      throw new IllegalArgumentException("value must be >= 0 (negative usage is not a refund)");
    }
    if (value.scale() > MAX_VALUE_SCALE) {
      throw new IllegalArgumentException(
          "value has more than " + MAX_VALUE_SCALE + " decimal places");
    }
    if (request.occurred_at() == null) {
      throw new IllegalArgumentException("occurred_at must not be null");
    }
    if (request.occurredAtInstant().isAfter(now.plus(MAX_FUTURE_SKEW))) {
      throw new IllegalArgumentException(
          "occurred_at "
              + request.occurredAtInstant()
              + " is more than "
              + MAX_FUTURE_SKEW.toMinutes()
              + " minutes in the future; check the producer clock");
    }
  }
}
