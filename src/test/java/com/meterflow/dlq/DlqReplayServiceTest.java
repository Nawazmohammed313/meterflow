package com.meterflow.dlq;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.DlqEvent;
import com.meterflow.repository.DlqEventRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Durable DLQ replay (ADR-0012): replay re-publishes the original payload with the original
 * transaction_id, marks the row REPLAYED, refuses a second replay, and leaves the row PENDING when
 * the send fails. Written in a VM without Java/Maven — run {@code mvn test} before claiming a green
 * build.
 */
@ExtendWith(MockitoExtension.class)
class DlqReplayServiceTest {

  private static final String PAYLOAD =
      """
      {"transaction_id":"txn-1","subject":"customer-acme","type":"api_calls",\
      "value":42,"occurred_at":"2026-12-09T18:00:00Z","properties":null}""";

  @Mock DlqEventRepository repository;

  @Mock KafkaTemplate<String, UsageEventRequest> kafka;

  private final ObjectMapper mapper = new ObjectMapper();

  private DlqReplayService service() {
    return new DlqReplayService(
        repository, kafka, mapper, new MeterflowMetrics(new SimpleMeterRegistry()));
  }

  private DlqEvent pendingEvent() {
    return new DlqEvent("txn-1", "customer-acme", PAYLOAD, "ingest failed", "usage-events");
  }

  @Test
  void replayRepublishesOriginalPayloadWithOriginalTransactionId() {
    DlqEvent event = pendingEvent();
    when(repository.findById(1L)).thenReturn(Optional.of(event));
    when(repository.save(any(DlqEvent.class))).thenAnswer(inv -> inv.getArgument(0));
    when(kafka.send(anyString(), anyString(), any(UsageEventRequest.class)))
        .thenReturn(CompletableFuture.completedFuture(null));

    DlqEvent saved = service().replay(1L);

    ArgumentCaptor<UsageEventRequest> request = ArgumentCaptor.forClass(UsageEventRequest.class);
    verify(kafka, times(1)).send(anyString(), anyString(), request.capture());
    assertEquals(
        "txn-1",
        request.getValue().transactionId(),
        "replay must reuse the original transaction_id, never a new one");
    assertEquals("customer-acme", request.getValue().subject());
    assertEquals("REPLAYED", saved.getStatus());
    assertNotNull(saved.getReplayedAt());
  }

  @Test
  void alreadyReplayedRowIsRefused() {
    DlqEvent event = pendingEvent();
    event.markReplayed();
    when(repository.findById(1L)).thenReturn(Optional.of(event));

    IllegalStateException thrown =
        assertThrows(IllegalStateException.class, () -> service().replay(1L));
    assertTrue(thrown.getMessage().contains("already replayed"));
    verify(kafka, times(0)).send(anyString(), anyString(), any(UsageEventRequest.class));
  }

  @Test
  void unknownIdThrowsIllegalArgument() {
    when(repository.findById(99L)).thenReturn(Optional.empty());

    assertThrows(IllegalArgumentException.class, () -> service().replay(99L));
  }

  @Test
  void failedSendLeavesTheRowPending() {
    DlqEvent event = pendingEvent();
    when(repository.findById(1L)).thenReturn(Optional.of(event));
    when(kafka.send(anyString(), anyString(), any(UsageEventRequest.class)))
        .thenThrow(new RuntimeException("broker down"));

    assertThrows(IllegalStateException.class, () -> service().replay(1L));

    assertEquals("PENDING", event.getStatus(), "a failed replay must not mark the row");
    verify(repository, times(0)).save(any(DlqEvent.class));
  }
}
