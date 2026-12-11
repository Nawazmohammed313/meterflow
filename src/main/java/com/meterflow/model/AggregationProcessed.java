package com.meterflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Dedup marker for the async aggregation worker (ADR-0011).
 *
 * <p>One row per {@code transaction_id} the worker has applied. The marker is written in the same
 * transaction as the aggregation upserts and the entitlement application, so a Kafka redelivery
 * finds the marker and applies nothing. Without it, the SUM upsert would double-count on redelivery
 * — SUM is commutative, not idempotent. Raw events remain the audit trail in {@code usage_events};
 * this table records only that the worker processed a given transaction.
 */
@Entity
@Table(name = "aggregation_processed")
public class AggregationProcessed {

  @Id
  @Column(name = "transaction_id", nullable = false, length = 255)
  private String transactionId;

  @Column(nullable = false, length = 128)
  private String subject;

  @Column(name = "processed_at", nullable = false)
  private Instant processedAt = Instant.now();

  protected AggregationProcessed() {}

  public AggregationProcessed(String transactionId, String subject) {
    this.transactionId = transactionId;
    this.subject = subject;
  }

  public String getTransactionId() {
    return transactionId;
  }

  public String getSubject() {
    return subject;
  }

  public Instant getProcessedAt() {
    return processedAt;
  }
}
