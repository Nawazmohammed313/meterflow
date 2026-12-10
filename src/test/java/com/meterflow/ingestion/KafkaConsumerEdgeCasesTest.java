package com.meterflow.ingestion;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

/**
 * Kafka consumer edges: a duplicate still acks without touching the DLQ, and an invalid event
 * (validation failure in the service) goes to the DLQ and still acks — the partition is never
 * stalled, and a crash before the ack re-delivers the record, which dedup then absorbs.
 */
class KafkaConsumerEdgeCasesTest {

  private static UsageEventRequest event() {
    return new UsageEventRequest(
        "txn-dlq-1",
        "customer-acme",
        "api_calls",
        new BigDecimal("42"),
        Instant.parse("2026-12-09T18:00:00Z"),
        null);
  }

  @Test
  void duplicateResultAcksWithoutDlq() {
    EventIngestionService ingestion = mock(EventIngestionService.class);
    DeadLetterPublisher dlq = mock(DeadLetterPublisher.class);
    Acknowledgment ack = mock(Acknowledgment.class);
    when(ingestion.ingestFromKafka(any()))
        .thenReturn(IngestionResult.duplicate("txn-dlq-1", "customer-acme", "api_calls"));

    new KafkaEventConsumer(ingestion, dlq).onEvent(event(), ack);

    verifyNoInteractions(dlq);
    verify(ack).acknowledge();
  }

  @Test
  void invalidEventGoesToDlqAndAcks() {
    EventIngestionService ingestion = mock(EventIngestionService.class);
    DeadLetterPublisher dlq = mock(DeadLetterPublisher.class);
    Acknowledgment ack = mock(Acknowledgment.class);
    when(ingestion.ingestFromKafka(any()))
        .thenThrow(new IllegalArgumentException("value must be >= 0"));

    new KafkaEventConsumer(ingestion, dlq).onEvent(event(), ack);

    verify(dlq).publish(any(), any());
    verify(ack).acknowledge();
  }
}
