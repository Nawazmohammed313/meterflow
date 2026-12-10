package com.meterflow.ingestion;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * Ingest payload. CloudEvents-style: {@code transaction_id} is the idempotency key, {@code subject}
 * the billable entity, {@code type} the metric name, {@code value} the billable quantity.
 *
 * <p>Validation is deliberately strict at the edge: a bad event is a 400 with a clear message,
 * never a row that later breaks aggregation.
 */
public record UsageEventRequest(
    @NotBlank @Size(max = 128) String transaction_id,
    @NotBlank @Size(max = 128) String subject,
    @NotBlank @Size(max = 128) String type,
    @NotNull @DecimalMin(value = "0.0", inclusive = true) BigDecimal value,
    @NotNull Instant occurred_at,
    Map<String, Object> properties) {

  /** Jackson-friendly accessors (records serialise snake_case as declared). */
  public String transactionId() {
    return transaction_id;
  }

  public String occurredAt() {
    return occurred_at.toString();
  }

  public Instant occurredAtInstant() {
    return occurred_at;
  }
}
