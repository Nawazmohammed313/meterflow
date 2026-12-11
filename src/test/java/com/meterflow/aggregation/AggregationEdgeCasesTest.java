package com.meterflow.aggregation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.AggregatedUsage;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.AggregatedUsageRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Aggregation edges: window boundaries, late and out-of-order events, empty windows. */
class AggregationEdgeCasesTest {

  private AggregationService service(AggregatedUsageRepository repo) {
    return new AggregationService(repo, new MeterflowMetrics(new SimpleMeterRegistry()));
  }

  private static UsageEvent event(String txn, Instant occurredAt) {
    return new UsageEvent(
        txn,
        "customer-acme",
        "api_calls",
        new BigDecimal("10"),
        occurredAt,
        UsageEvent.IngestionSource.REST);
  }

  @Test
  void eventExactlyOnHourBoundaryBelongsToThatHour() {
    AggregatedUsageRepository repo = mock(AggregatedUsageRepository.class);
    service(repo).apply(event("txn-boundary", Instant.parse("2026-12-09T18:00:00Z")));
    ArgumentCaptor<Instant> starts = ArgumentCaptor.forClass(Instant.class);
    verify(repo, times(3))
        .upsert(
            eq("customer-acme"),
            eq("api_calls"),
            any(),
            starts.capture(),
            any(),
            eq(new BigDecimal("10")));
    assertThat(starts.getAllValues())
        .contains(
            Instant.parse("2026-12-09T18:00:00Z"),
            Instant.parse("2026-12-09T18:00:00Z"),
            Instant.parse("2026-12-09T00:00:00Z"));
  }

  @Test
  void eventOneMillisecondBeforeBoundaryBelongsToPreviousHour() {
    AggregatedUsageRepository repo = mock(AggregatedUsageRepository.class);
    service(repo).apply(event("txn-before", Instant.parse("2026-12-09T17:59:59.999Z")));
    ArgumentCaptor<Instant> starts = ArgumentCaptor.forClass(Instant.class);
    verify(repo, times(3))
        .upsert(
            eq("customer-acme"),
            eq("api_calls"),
            any(),
            starts.capture(),
            any(),
            eq(new BigDecimal("10")));
    assertThat(starts.getAllValues())
        .contains(
            Instant.parse("2026-12-09T17:55:00Z"),
            Instant.parse("2026-12-09T17:00:00Z"),
            Instant.parse("2026-12-09T00:00:00Z"));
  }

  @Test
  void lateArrivingEventLandsInItsOccurredWindow() {
    AggregatedUsageRepository repo = mock(AggregatedUsageRepository.class);
    // Received in December, occurred 9 November: the daily window is 9 Nov.
    service(repo).apply(event("txn-late", Instant.parse("2026-11-09T10:15:00Z")));
    ArgumentCaptor<Instant> starts = ArgumentCaptor.forClass(Instant.class);
    verify(repo, times(3))
        .upsert(
            eq("customer-acme"),
            eq("api_calls"),
            any(),
            starts.capture(),
            any(),
            eq(new BigDecimal("10")));
    assertThat(starts.getAllValues())
        .contains(
            Instant.parse("2026-11-09T10:15:00Z"),
            Instant.parse("2026-11-09T10:00:00Z"),
            Instant.parse("2026-11-09T00:00:00Z"));
  }

  @Test
  void outOfOrderEventsBothAggregateIntoTheSameWindows() {
    AggregatedUsageRepository repo = mock(AggregatedUsageRepository.class);
    AggregationService svc = service(repo);
    svc.apply(event("txn-later", Instant.parse("2026-12-09T18:30:00Z")));
    svc.apply(event("txn-earlier", Instant.parse("2026-12-09T18:10:00Z")));
    // Six upserts (2 events x 3 windows); both hourly upserts hit 18:00.
    ArgumentCaptor<String> windows = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<Instant> starts = ArgumentCaptor.forClass(Instant.class);
    verify(repo, times(6))
        .upsert(
            eq("customer-acme"),
            eq("api_calls"),
            windows.capture(),
            starts.capture(),
            any(),
            eq(new BigDecimal("10")));
    assertThat(windows.getAllValues())
        .containsExactlyInAnyOrder(
            "FIVE_MINUTE", "HOURLY", "DAILY", "FIVE_MINUTE", "HOURLY", "DAILY");
    assertThat(starts.getAllValues())
        .containsExactlyInAnyOrder(
            Instant.parse("2026-12-09T18:30:00Z"),
            Instant.parse("2026-12-09T18:00:00Z"),
            Instant.parse("2026-12-09T00:00:00Z"),
            Instant.parse("2026-12-09T18:10:00Z"),
            Instant.parse("2026-12-09T18:00:00Z"),
            Instant.parse("2026-12-09T00:00:00Z"));
  }

  @Test
  void emptyWindowQueryReturnsEmptyListNotNull() {
    AggregatedUsageRepository repo = mock(AggregatedUsageRepository.class);
    when(repo.findBySubjectAndMetricNameAndWindowTypeAndWindowStartBetweenOrderByWindowStartAsc(
            any(), any(), any(), any(), any()))
        .thenReturn(List.of());
    List<AggregatedUsage> result =
        service(repo)
            .query(
                "customer-nobody",
                "api_calls",
                AggregatedUsage.WindowType.HOURLY,
                Instant.parse("2026-12-09T00:00:00Z"),
                Instant.parse("2026-12-10T00:00:00Z"));
    assertThat(result).isEmpty();
  }

  @Test
  void windowStartForFloorsToWindowStart() {
    assertThat(
            AggregationService.windowStartFor(
                AggregatedUsage.WindowType.FIVE_MINUTE, Instant.parse("2026-12-09T18:23:45Z")))
        .isEqualTo(Instant.parse("2026-12-09T18:20:00Z"));
    assertThat(
            AggregationService.windowStartFor(
                AggregatedUsage.WindowType.HOURLY, Instant.parse("2026-12-09T18:59:59Z")))
        .isEqualTo(Instant.parse("2026-12-09T18:00:00Z"));
    assertThat(
            AggregationService.windowStartFor(
                AggregatedUsage.WindowType.DAILY, Instant.parse("2026-12-09T18:59:59Z")))
        .isEqualTo(Instant.parse("2026-12-09T00:00:00Z"));
    assertThat(AggregationService.truncateToDay(Instant.parse("2026-12-09T23:59:59Z")))
        .isEqualTo(Instant.parse("2026-12-09T00:00:00Z"));
  }
}
