package com.meterflow.aggregation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.AggregatedUsageRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Aggregation windows: an event lands in exactly one 5-minute, one hour, and one day. */
class AggregationServiceTest {

  @Test
  void eventUpdatesHourlyAndDailyWindows() {
    AggregatedUsageRepository repo = mock(AggregatedUsageRepository.class);
    AggregationService service =
        new AggregationService(repo, new MeterflowMetrics(new SimpleMeterRegistry()));

    UsageEvent event =
        new UsageEvent(
            "txn-1",
            "customer-acme",
            "api_calls",
            new BigDecimal("42"),
            Instant.parse("2026-12-09T18:23:45Z"),
            UsageEvent.IngestionSource.REST);
    service.apply(event);

    ArgumentCaptor<String> windowCaptor = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<Instant> startCaptor = ArgumentCaptor.forClass(Instant.class);
    verify(repo, org.mockito.Mockito.times(3))
        .upsert(
            org.mockito.ArgumentMatchers.eq("customer-acme"),
            org.mockito.ArgumentMatchers.eq("api_calls"),
            windowCaptor.capture(),
            startCaptor.capture(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq(new BigDecimal("42")));

    assertThat(windowCaptor.getAllValues())
        .containsExactlyInAnyOrder("FIVE_MINUTE", "HOURLY", "DAILY");
    assertThat(startCaptor.getAllValues())
        .contains(
            Instant.parse("2026-12-09T18:20:00Z"),
            Instant.parse("2026-12-09T18:00:00Z"),
            Instant.parse("2026-12-09T00:00:00Z"));
  }

  @Test
  void truncateToHourDropsMinutesAndSeconds() {
    assertThat(AggregationService.truncateToHour(Instant.parse("2026-12-09T18:59:59Z")))
        .isEqualTo(Instant.parse("2026-12-09T18:00:00Z"));
  }
}
