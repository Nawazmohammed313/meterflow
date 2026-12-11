package com.meterflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * One billable occurrence, stored immutably.
 *
 * <p>Envelope follows the CloudEvents shape (id / type / subject / time / data) without depending
 * on the CloudEvents SDK: {@code transaction_id} is the client-supplied idempotency key, {@code
 * subject} is the billable entity (usually a customer), {@code type} names the billable metric.
 *
 * <p>The {@code (transaction_id, subject)} unique constraint is the correctness guarantee behind
 * idempotent ingestion: a retry can never insert a second row, whatever happens in Redis or in the
 * caller. Raw events are never updated or deleted — they are the audit trail that any aggregate can
 * be reconciled against.
 */
@Entity
@Table(
    name = "usage_events",
    uniqueConstraints =
        @UniqueConstraint(
            name = "uq_usage_events_transaction_subject",
            columnNames = {"transaction_id", "subject"}),
    indexes = {
      @Index(name = "idx_usage_events_subject_time", columnList = "subject, occurred_at"),
      @Index(name = "idx_usage_events_type_time", columnList = "type, occurred_at")
    })
public class UsageEvent {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** Client-supplied idempotency key. A retry reuses the same value. Max 255 chars (Stripe's Idempotency-Key limit). */
  @Column(name = "transaction_id", nullable = false, length = 255)
  private String transactionId;

  /** Billable entity, e.g. {@code customer-acme}. */
  @Column(nullable = false, length = 128)
  private String subject;

  /** Event / metric type, e.g. {@code api_calls}. */
  @Column(nullable = false, length = 128)
  private String type;

  /** Billable quantity for this event. */
  @Column(nullable = false, precision = 19, scale = 4)
  private BigDecimal value = BigDecimal.ZERO;

  @Column(name = "occurred_at", nullable = false)
  private Instant occurredAt;

  @Column(name = "received_at", nullable = false)
  private Instant receivedAt = Instant.now();

  /**
   * Pre-ingestion edge stamp (see {@code EdgeEventEnvelope}): the instant the edge first saw this
   * event, captured once before validation, before the fast path and the slow path split. It is
   * what the two paths are reconciled on — {@code occurred_at} is the client's clock, {@code
   * received_at} is the database default at insert time, and neither is shared by both paths.
   * Persisted (Flyway V4); backfilled from {@code received_at} for pre-V4 rows.
   */
  @Column(name = "ingested_at", nullable = false)
  private Instant ingestedAt = Instant.now();

  /** Ingestion path: REST or KAFKA. */
  @Column(nullable = false, length = 16)
  @Enumerated(EnumType.STRING)
  private IngestionSource source = IngestionSource.REST;

  /** Free-form JSON properties, e.g. endpoint / region. Stored as text. */
  @Column(columnDefinition = "TEXT")
  private String propertiesJson;

  protected UsageEvent() {}

  public UsageEvent(
      String transactionId,
      String subject,
      String type,
      BigDecimal value,
      Instant occurredAt,
      IngestionSource source) {
    this.transactionId = transactionId;
    this.subject = subject;
    this.type = type;
    this.value = value;
    this.occurredAt = occurredAt;
    this.source = source;
  }

  public enum IngestionSource {
    REST,
    KAFKA
  }

  public Long getId() {
    return id;
  }

  public String getTransactionId() {
    return transactionId;
  }

  public String getSubject() {
    return subject;
  }

  public String getType() {
    return type;
  }

  public BigDecimal getValue() {
    return value;
  }

  public Instant getOccurredAt() {
    return occurredAt;
  }

  public Instant getReceivedAt() {
    return receivedAt;
  }

  public Instant getIngestedAt() {
    return ingestedAt;
  }

  public void setIngestedAt(Instant ingestedAt) {
    this.ingestedAt = ingestedAt;
  }

  public IngestionSource getSource() {
    return source;
  }

  public String getPropertiesJson() {
    return propertiesJson;
  }

  public void setPropertiesJson(String propertiesJson) {
    this.propertiesJson = propertiesJson;
  }
}
