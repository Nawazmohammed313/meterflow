package com.meterflow.aggregation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.meterflow.ingestion.DeadLetterPublisher;
import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.model.UsageEvent;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.support.Acknowledgment;

/**
 * Aggregation worker listener behaviour, mock-based (no Kafka). The apply-once logic itself is
 * covered by {@link AggregationApplierTest}; this class pins the listener contract: ack always, DLQ
 * on failure, validation before any apply. Written in a VM without Java/Maven — run {@code mvn
 * test} before claiming a green build.
 */
class AggregationWorkerTest {

  private static UsageEventRequest event(String txn) {
    return new UsageEventRequest(
        txn,
        "customer-acme",
        "api_calls",
        new BigDecimal("42"),
        Instant.parse("2026-12-09T18:00:00Z"),
        null);
  }

  @Test
  void validEventIsAppliedAndAcked() {
    AggregationApplier applier = mock(AggregationApplier.class);
    when(applier.applyOnce(any(UsageEvent.class))).thenReturn(AggregationApplier.Outcome.APPLIED);
    DeadLetterPublisher dlq = mock(DeadLetterPublisher.class);
    Acknowledgment ack = mock(Acknowledgment.class);

    new AggregationWorker(applier, dlq).onEvent(event("txn-1"), null, ack);

    verify(applier).applyOnce(any(UsageEvent.class));
    verify(dlq, never()).publish(any(), any());
    verify(ack).acknowledge();
  }

  @Test
  void ingestedAtHeaderIsRestoredOntoTheEvent() {
    // The ingest path stamps ingested_at into a record header so the
    // worker's slow-path copy carries the same stamp as the fast path
    // (ADR-0017). Without the header the event keeps its default stamp.
    AggregationApplier applier = mock(AggregationApplier.class);
    ArgumentCaptor<UsageEvent> eventCaptor = ArgumentCaptor.forClass(UsageEvent.class);
    when(applier.applyOnce(any(UsageEvent.class))).thenReturn(AggregationApplier.Outcome.APPLIED);
    DeadLetterPublisher dlq = mock(DeadLetterPublisher.class);
    Acknowledgment ack = mock(Acknowledgment.class);

    new AggregationWorker(applier, dlq)
        .onEvent(event("txn-1"), "2026-12-09T18:00:00Z", ack);

    verify(applier).applyOnce(eventCaptor.capture());
    assertThat(eventCaptor.getValue().getIngestedAt())
        .isEqualTo(Instant.parse("2026-12-09T18:00:00Z"));
    verify(ack).acknowledge();
  }

  @Test
  void applyFailureGoesToDlqAndStillAcks() {
    // One bad record never stalls the partition (ADR-0011).
    AggregationApplier applier = mock(AggregationApplier.class);
    when(applier.applyOnce(any(UsageEvent.class))).thenThrow(new IllegalStateException("db down"));
    DeadLetterPublisher dlq = mock(DeadLetterPublisher.class);
    Acknowledgment ack = mock(Acknowledgment.class);

    new AggregationWorker(applier, dlq).onEvent(event("txn-1"), null, ack);

    verify(dlq).publish(eq(event("txn-1")), any(String.class));
    verify(ack).acknowledge();
  }

  @Test
  void invalidEventIsDlqedWithoutApplying() {
    // Negative value: validation runs before the applier, so a bad
    // event can never claim an aggregation marker.
    AggregationApplier applier = mock(AggregationApplier.class);
    DeadLetterPublisher dlq = mock(DeadLetterPublisher.class);
    Acknowledgment ack = mock(Acknowledgment.class);
    UsageEventRequest bad =
        new UsageEventRequest(
            "txn-1",
            "customer-acme",
            "api_calls",
            new BigDecimal("-1"),
            Instant.parse("2026-12-09T18:00:00Z"),
            null);

    new AggregationWorker(applier, dlq).onEvent(bad, null, ack);

    verify(applier, never()).applyOnce(any());
    verify(dlq).publish(eq(bad), any(String.class));
    verify(ack).acknowledge();
  }
}
