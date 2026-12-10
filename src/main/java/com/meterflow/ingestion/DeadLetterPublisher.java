package com.meterflow.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meterflow.config.KafkaConfig;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.DlqEvent;
import com.meterflow.repository.DlqEventRepository;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes events that could not be ingested to the dead-letter topic ({@code usage-events-dlq}),
 * keyed by subject so DLQ records for one customer stay ordered — and persists a durable copy in
 * Postgres first (ADR-0010).
 *
 * <p>Order inside {@link #publish}: persist the {@link DlqEvent} row, then send to Kafka.
 * Persisting first means the failure is recorded even if the broker is down; the Kafka topic
 * remains the transport, the Postgres row is the ops work queue (queryable, countable, replayable
 * via {@code POST /api/v1/dlq/{id}/replay}). Nothing here ever throws to the caller: the consumer
 * has already decided this record cannot be processed, and a DLQ failure must not turn into a
 * consumer crash loop. Every failure path logs with the {@code transaction_id} so the event can be
 * found again.
 *
 * <p>The Kafka send runs behind the {@code kafka-dlq} circuit breaker (Resilience4j, see {@code
 * application.yml}): when the broker is down the breaker fails fast and the durable row is still
 * the record of the failure. The fallback only re-persists when no row exists yet, so a breaker
 * trip can never create a duplicate DLQ row.
 */
@Component
public class DeadLetterPublisher {

  private static final Logger log = LoggerFactory.getLogger(DeadLetterPublisher.class);

  private final KafkaTemplate<String, UsageEventRequest> kafkaTemplate;
  private final DlqEventRepository dlqEvents;
  private final ObjectMapper mapper;
  private final MeterflowMetrics metrics;

  public DeadLetterPublisher(
      KafkaTemplate<String, UsageEventRequest> kafkaTemplate,
      DlqEventRepository dlqEvents,
      ObjectMapper mapper,
      MeterflowMetrics metrics) {
    this.kafkaTemplate = kafkaTemplate;
    this.dlqEvents = dlqEvents;
    this.mapper = mapper;
    this.metrics = metrics;
  }

  @CircuitBreaker(name = "kafka-dlq", fallbackMethod = "publishFallback")
  @Retry(name = "kafka-dlq")
  public void publish(UsageEventRequest request, String reason) {
    persist(request, reason);
    log.warn(
        "Sending event {} for {} to DLQ: {}", request.transactionId(), request.subject(), reason);
    kafkaTemplate.send(KafkaConfig.USAGE_EVENTS_DLQ_TOPIC, request.subject(), request);
  }

  @SuppressWarnings("unused")
  void publishFallback(UsageEventRequest request, String reason, Throwable t) {
    log.warn(
        "DLQ Kafka publish unavailable for event {} ({}); durable row is the record",
        request.transactionId(),
        t.toString());
    if (!dlqEvents.existsByTransactionIdAndSubject(request.transactionId(), request.subject())) {
      persist(request, reason + " (kafka-dlq breaker open: " + t.getMessage() + ")");
    }
  }

  /** Persists the DLQ row. Never throws: a persistence failure is logged, not fatal. */
  private void persist(UsageEventRequest request, String reason) {
    try {
      String payload = mapper.writeValueAsString(request);
      dlqEvents.save(
          new DlqEvent(
              request.transactionId(),
              request.subject(),
              payload,
              reason,
              KafkaConfig.USAGE_EVENTS_DLQ_TOPIC));
      metrics.dlqRecorded();
    } catch (Exception e) {
      log.error(
          "Failed to persist DLQ record for event {} ({}); Kafka DLQ send continues",
          request.transactionId(),
          request.subject(),
          e);
    }
  }
}
