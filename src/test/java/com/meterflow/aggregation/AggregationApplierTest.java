package com.meterflow.aggregation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.meterflow.entitlement.EntitlementService;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.AggregationProcessed;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.AggregationProcessedRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Async aggregation apply-once semantics, mock-based (no Kafka, no Postgres). Written in a VM
 * without Java/Maven — run {@code mvn test} before claiming a green build.
 */
class AggregationApplierTest {

  private static UsageEvent event(String txn) {
    return new UsageEvent(
        txn,
        "customer-acme",
        "api_calls",
        new BigDecimal("42"),
        Instant.parse("2026-12-09T18:00:00Z"),
        UsageEvent.IngestionSource.KAFKA);
  }

  private AggregationApplier applier(
      AggregationService agg, EntitlementService ent, AggregationProcessedRepository processed) {
    return new AggregationApplier(
        agg, ent, processed, new MeterflowMetrics(new SimpleMeterRegistry()));
  }

  @Test
  void firstApplyAggregatesAndMarksProcessed() {
    AggregationService agg = mock(AggregationService.class);
    EntitlementService ent = mock(EntitlementService.class);
    AggregationProcessedRepository processed = mock(AggregationProcessedRepository.class);
    when(processed.existsById("txn-1")).thenReturn(false);

    AggregationApplier.Outcome outcome = applier(agg, ent, processed).applyOnce(event("txn-1"));

    assertThat(outcome).isEqualTo(AggregationApplier.Outcome.APPLIED);
    verify(agg).apply(any(UsageEvent.class));
    verify(ent).applyUsage(any(UsageEvent.class));
    verify(processed).save(any(AggregationProcessed.class));
  }

  @Test
  void redeliveryIsAbsorbedByTheMarker() {
    AggregationService agg = mock(AggregationService.class);
    EntitlementService ent = mock(EntitlementService.class);
    AggregationProcessedRepository processed = mock(AggregationProcessedRepository.class);
    when(processed.existsById("txn-1")).thenReturn(true);

    AggregationApplier.Outcome outcome = applier(agg, ent, processed).applyOnce(event("txn-1"));

    assertThat(outcome).isEqualTo(AggregationApplier.Outcome.DUPLICATE);
    verify(agg, never()).apply(any(UsageEvent.class));
    verify(ent, never()).applyUsage(any(UsageEvent.class));
    verify(processed, never()).save(any(AggregationProcessed.class));
  }

  @Test
  void aggregationRunsBeforeEntitlement() {
    // Entitlement reads period-to-date aggregates (ADR-0011): the
    // order apply-then-entitlement is the contract, not an accident.
    AggregationService agg = mock(AggregationService.class);
    EntitlementService ent = mock(EntitlementService.class);
    AggregationProcessedRepository processed = mock(AggregationProcessedRepository.class);
    when(processed.existsById("txn-1")).thenReturn(false);
    var order = org.mockito.Mockito.inOrder(agg, ent);
    applier(agg, ent, processed).applyOnce(event("txn-1"));
    order.verify(agg).apply(any(UsageEvent.class));
    order.verify(ent).applyUsage(any(UsageEvent.class));
  }
}
