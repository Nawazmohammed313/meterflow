package com.meterflow.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meterflow.aggregation.AggregationService;
import com.meterflow.entitlement.EntitlementService;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.UsageEventRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * Ingestion edges at the service layer: validation happens before any key is claimed, Redis outages
 * fail open to Postgres, and a replay never re-aggregates.
 */
class IngestionEdgeCasesTest {

  private UsageEventRepository eventRepository;
  private AggregationService aggregation;
  private StringRedisTemplate redisTemplate;
  private ValueOperations<String, String> ops;
  private EventIngestionService service;

  @BeforeEach
  void setUp() {
    eventRepository = mock(UsageEventRepository.class);
    redisTemplate = mock(StringRedisTemplate.class);
    ops = mock(ValueOperations.class);
    when(redisTemplate.opsForValue()).thenReturn(ops);
    when(ops.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(true);
    when(eventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    aggregation = mock(AggregationService.class);

    service =
        new EventIngestionService(
            eventRepository,
            aggregation,
            mock(EntitlementService.class),
            redisTemplate,
            new ObjectMapper(),
            new MeterflowMetrics(new SimpleMeterRegistry()));
  }

  private static UsageEventRequest event(String txn, BigDecimal value, Instant occurredAt) {
    return new UsageEventRequest(txn, "customer-acme", "api_calls", value, occurredAt, null);
  }

  @Test
  void malformedEventIsRejectedBeforeClaimingAnIdempotencyKey() {
    UsageEventRequest bad =
        event("txn-bad", new BigDecimal("-5"), Instant.parse("2026-12-09T18:00:00Z"));
    assertThatThrownBy(() -> service.ingest(bad, UsageEvent.IngestionSource.KAFKA))
        .isInstanceOf(IllegalArgumentException.class);
    // No Redis key claimed (a fixed retry must not look like a duplicate)
    // and nothing persisted or aggregated.
    verify(ops, never()).setIfAbsent(any(), any(), any(Duration.class));
    verify(eventRepository, never()).save(any());
    verify(aggregation, never()).apply(any());
  }

  @Test
  void futureEventBeyondSkewIsRejected() {
    UsageEventRequest future =
        event("txn-future", new BigDecimal("1"), Instant.now().plusSeconds(3600));
    assertThatThrownBy(() -> service.ingest(future, UsageEvent.IngestionSource.REST))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("future");
  }

  @Test
  void redisOutageStillIngestsViaPostgres() {
    when(ops.setIfAbsent(any(), any(), any(Duration.class)))
        .thenThrow(new RuntimeException("Redis down"));
    IngestionResult result =
        service.ingest(
            event("txn-redis-down", new BigDecimal("42"), Instant.parse("2026-12-09T18:00:00Z")),
            UsageEvent.IngestionSource.REST);
    assertThat(result.status()).isEqualTo(IngestionResult.Status.ACCEPTED);
    verify(eventRepository).save(any());
  }

  @Test
  void duplicateReplayDoesNotReAggregate() {
    when(ops.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(true).thenReturn(false);
    UsageEventRequest req =
        event("txn-replay", new BigDecimal("42"), Instant.parse("2026-12-09T18:00:00Z"));
    assertThat(service.ingest(req, UsageEvent.IngestionSource.REST).status())
        .isEqualTo(IngestionResult.Status.ACCEPTED);
    assertThat(service.ingest(req, UsageEvent.IngestionSource.REST).status())
        .isEqualTo(IngestionResult.Status.DUPLICATE);
    // Aggregation ran exactly once: a replay (backfill / crash retry)
    // must never double-count.
    verify(aggregation, times(1)).apply(any());
  }

  @Test
  void nullRequestIsRejected() {
    assertThatThrownBy(() -> service.ingest(null, UsageEvent.IngestionSource.REST))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
