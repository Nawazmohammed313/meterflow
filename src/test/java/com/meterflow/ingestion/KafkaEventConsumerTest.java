package com.meterflow.ingestion;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

/**
 * DLQ contract: a failed Kafka ingest publishes the original event to the dead-letter topic and
 * still acks, so the partition is never stalled by one bad record. A successful ingest never
 * touches the DLQ.
 */
class KafkaEventConsumerTest {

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
  void failedIngestGoesToDlqAndAcks() {
    EventIngestionService ingestion = mock(EventIngestionService.class);
    DeadLetterPublisher dlq = mock(DeadLetterPublisher.class);
    Acknowledgment ack = mock(Acknowledgment.class);
    when(ingestion.ingestFromKafka(any())).thenThrow(new RuntimeException("DB down"));

    new KafkaEventConsumer(ingestion, dlq).onEvent(event(), ack);

    verify(dlq).publish(eq(event()), any());
    verify(ack).acknowledge();
  }

  @Test
  void successfulIngestDoesNotTouchDlq() {
    EventIngestionService ingestion = mock(EventIngestionService.class);
    DeadLetterPublisher dlq = mock(DeadLetterPublisher.class);
    Acknowledgment ack = mock(Acknowledgment.class);
    when(ingestion.ingestFromKafka(any()))
        .thenReturn(IngestionResult.accepted("txn-dlq-1", "customer-acme", "api_calls"));

    new KafkaEventConsumer(ingestion, dlq).onEvent(event(), ack);

    org.mockito.Mockito.verifyNoInteractions(dlq);
    verify(ack).acknowledge();
  }
}
