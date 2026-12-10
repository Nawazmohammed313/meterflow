package com.meterflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Durable dead-letter record (ADR-0012, reliability).
 *
 * <p>Kafka's {@code usage-events-dlq} topic is the transport for poison events, but a topic is not
 * an ops work queue: it has no "replay this one" button, no per-event status, and retention can
 * drop the evidence. Every event the {@link com.meterflow.ingestion.DeadLetterPublisher} sends to
 * the DLQ topic is also persisted here, in the same Postgres that holds the usage events, so the
 * DLQ is queryable, countable, and replayable one event at a time via {@code POST
 * /api/v1/dlq/{id}/replay}. The row is written <em>before</em> the Kafka send, so even if the
 * broker is down the failure is recorded. Status is {@code PENDING} until a replay succeeds, then
 * {@code REPLAYED} with a timestamp; rows are never deleted — the DLQ is an audit trail, and replay
 * re-publishes the original payload with the original {@code transaction_id}, so the consumer
 * deduplicates if the event was partially applied before it failed.
 */
@Entity
@Table(name = "dlq_events")
public class DlqEvent {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "transaction_id", nullable = false, length = 128)
  private String transactionId;

  @Column(nullable = false, length = 128)
  private String subject;

  @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
  private String payloadJson;

  @Column(name = "error_message", columnDefinition = "TEXT")
  private String errorMessage;

  @Column(name = "source_topic", nullable = false, length = 128)
  private String sourceTopic;

  @Column(nullable = false, length = 16)
  private String status = "PENDING";

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  @Column(name = "replayed_at")
  private Instant replayedAt;

  protected DlqEvent() {}

  public DlqEvent(
      String transactionId,
      String subject,
      String payloadJson,
      String errorMessage,
      String sourceTopic) {
    this.transactionId = transactionId;
    this.subject = subject;
    this.payloadJson = payloadJson;
    this.errorMessage = errorMessage;
    this.sourceTopic = sourceTopic;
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

  public String getPayloadJson() {
    return payloadJson;
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  public String getSourceTopic() {
    return sourceTopic;
  }

  public String getStatus() {
    return status;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getReplayedAt() {
    return replayedAt;
  }

  public void markReplayed() {
    this.status = "REPLAYED";
    this.replayedAt = Instant.now();
  }
}
