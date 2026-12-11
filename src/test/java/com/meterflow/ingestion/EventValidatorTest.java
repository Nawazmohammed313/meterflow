package com.meterflow.ingestion;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Event validation edges: blanks, negatives, scale, clock skew, late events. */
class EventValidatorTest {
  private static final Instant NOW = Instant.parse("2026-12-09T18:00:00Z");

  private static UsageEventRequest event(
      String txn, String subject, String type, BigDecimal value, Instant occurredAt) {
    return new UsageEventRequest(txn, subject, type, value, occurredAt, null);
  }

  private static UsageEventRequest valid() {
    return event(
        "txn-1",
        "customer-acme",
        "api_calls",
        new BigDecimal("42"),
        Instant.parse("2026-12-09T17:00:00Z"));
  }

  @Test
  void validEventPasses() {
    EventValidator.validate(valid(), NOW);
  }

  @Test
  void nullRequestIsRejected() {
    assertThatThrownBy(() -> EventValidator.validate(null, NOW))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void blankIdentifiersAreRejected() {
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event(" ", "customer-acme", "api_calls", new BigDecimal("1"), NOW), NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("transaction_id");
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event("txn-1", "", "api_calls", new BigDecimal("1"), NOW), NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("subject");
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event("txn-1", "customer-acme", null, new BigDecimal("1"), NOW), NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("type");
  }

  @Test
  void nullOrNegativeValueIsRejected() {
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event("txn-1", "customer-acme", "api_calls", null, NOW), NOW))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event("txn-1", "customer-acme", "api_calls", new BigDecimal("-1"), NOW), NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(">= 0");
  }

  @Test
  void zeroValueIsAccepted() {
    EventValidator.validate(
        event("txn-1", "customer-acme", "api_calls", BigDecimal.ZERO, NOW), NOW);
  }

  @Test
  void valueWithMoreThanFourDecimalsIsRejected() {
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event("txn-1", "customer-acme", "api_calls", new BigDecimal("1.00001"), NOW),
                    NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("decimal places");
  }

  @Test
  void nullOccurredAtIsRejected() {
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event("txn-1", "customer-acme", "api_calls", new BigDecimal("1"), null), NOW))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void eventWithinClockSkewIsAccepted() {
    // 4 minutes in the future: inside the 5-minute skew tolerance.
    EventValidator.validate(
        event("txn-1", "customer-acme", "api_calls", new BigDecimal("1"), NOW.plusSeconds(4 * 60)),
        NOW);
    // Exactly at the boundary is accepted (only strictly beyond rejects).
    EventValidator.validate(
        event("txn-1", "customer-acme", "api_calls", new BigDecimal("1"), NOW.plusSeconds(5 * 60)),
        NOW);
  }

  @Test
  void eventBeyondClockSkewIsRejected() {
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event(
                        "txn-1",
                        "customer-acme",
                        "api_calls",
                        new BigDecimal("1"),
                        NOW.plusSeconds(5 * 60 + 1)),
                    NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("future");
  }

  @Test
  void lateArrivingEventIsAccepted() {
    // 30 days late: still valid — it lands in its occurred_at window.
    EventValidator.validate(
        event(
            "txn-1",
            "customer-acme",
            "api_calls",
            new BigDecimal("1"),
            NOW.minusSeconds(30L * 86_400)),
        NOW);
  }

  @Test
  void transactionIdUpTo255CharsIsAcceptedAnd256IsRejected() {
    // Stripe's Idempotency-Key limit is 255 chars (ADR-0014).
    EventValidator.validate(
        event(
            "x".repeat(255),
            "customer-acme",
            "api_calls",
            new BigDecimal("1"),
            Instant.parse("2026-12-09T17:00:00Z")),
        NOW);
    assertThatThrownBy(
            () ->
                EventValidator.validate(
                    event(
                        "x".repeat(256),
                        "customer-acme",
                        "api_calls",
                        new BigDecimal("1"),
                        Instant.parse("2026-12-09T17:00:00Z")),
                    NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("255");
  }
}
