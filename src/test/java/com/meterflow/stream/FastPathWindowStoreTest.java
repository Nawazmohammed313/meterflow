package com.meterflow.stream;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.UsageEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Fast path: in-memory 30-second windows. Events fold into the window their occurred_at belongs
 * to; closed windows snapshot and evict; the store never touches Postgres.
 */
class FastPathWindowStoreTest {

  private FastPathWindowStore store() {
    return new FastPathWindowStore(new MeterflowMetrics(new SimpleMeterRegistry()));
  }

  private static UsageEvent event(String txn, BigDecimal value, Instant occurredAt) {
    UsageEvent event =
        new UsageEvent(
            txn, "customer-acme", "api_calls", value, occurredAt, UsageEvent.IngestionSource.REST);
    event.setIngestedAt(Instant.parse("2026-12-09T18:00:00Z"));
    return event;
  }

  @Test
  void eventsFoldIntoTheSameThirtySecondWindow() {
    FastPathWindowStore store = store();
    store.add(event("txn-1", new BigDecimal("42"), Instant.parse("2026-12-09T18:00:05Z")));
    store.add(event("txn-2", new BigDecimal("18"), Instant.parse("2026-12-09T18:00:25Z")));
    store.add(event("txn-3", new BigDecimal("7"), Instant.parse("2026-12-09T18:00:35Z")));

    List<FastPathWindowStore.WindowSnapshot> totals =
        store.currentTotals("customer-acme", "api_calls");
    assertThat(totals).hasSize(2);
    // Newest first.
    assertThat(totals.get(0).windowStart()).isEqualTo(Instant.parse("2026-12-09T18:00:30Z"));
    assertThat(totals.get(0).sum()).isEqualByComparingTo("7");
    assertThat(totals.get(0).count()).isEqualTo(1);
    assertThat(totals.get(1).windowStart()).isEqualTo(Instant.parse("2026-12-09T18:00:00Z"));
    assertThat(totals.get(1).sum()).isEqualByComparingTo("60");
    assertThat(totals.get(1).count()).isEqualTo(2);
    assertThat(totals.get(1).max()).isEqualByComparingTo("42");
    assertThat(totals.get(1).maxIngestedAt()).isEqualTo(Instant.parse("2026-12-09T18:00:00Z"));
  }

  @Test
  void lateEventLandsInItsOccurredWindowNotTheArrivalWindow() {
    FastPathWindowStore store = store();
    // Occurred at 18:00:10, ingested much later: the window is still 18:00:00–18:00:30.
    UsageEvent late = event("txn-late", new BigDecimal("5"), Instant.parse("2026-12-09T18:00:10Z"));
    late.setIngestedAt(Instant.parse("2026-12-09T19:00:00Z"));
    store.add(late);

    List<FastPathWindowStore.WindowSnapshot> totals =
        store.currentTotals("customer-acme", "api_calls");
    assertThat(totals).hasSize(1);
    assertThat(totals.get(0).windowStart()).isEqualTo(Instant.parse("2026-12-09T18:00:00Z"));
    assertThat(totals.get(0).maxIngestedAt()).isEqualTo(Instant.parse("2026-12-09T19:00:00Z"));
  }

  @Test
  void closedWindowsSnapshotAndEvict() {
    FastPathWindowStore store = store();
    store.add(event("txn-1", new BigDecimal("42"), Instant.parse("2026-12-09T18:00:05Z")));
    store.add(event("txn-2", new BigDecimal("7"), Instant.parse("2026-12-09T18:00:35Z")));

    // As of 18:00:45 only the first window ([18:00:00, 18:00:30)) has
    // closed; the second ([18:00:30, 18:01:00)) is still open.
    List<FastPathWindowStore.WindowSnapshot> closed =
        store.snapshotClosedWindows(Instant.parse("2026-12-09T18:00:45Z"));
    assertThat(closed).hasSize(1);
    assertThat(closed.get(0).windowStart()).isEqualTo(Instant.parse("2026-12-09T18:00:00Z"));
    assertThat(closed.get(0).sum()).isEqualByComparingTo("42");
    assertThat(store.liveWindowCount()).isEqualTo(1);
    // A second snapshot at the same instant finds nothing new.
    assertThat(store.snapshotClosedWindows(Instant.parse("2026-12-09T18:00:45Z"))).isEmpty();
    // Evicted windows no longer read back.
    assertThat(store.currentTotals("customer-acme", "api_calls")).hasSize(1);
  }

  @Test
  void otherSubjectsAndMetricsAreIsolated() {
    FastPathWindowStore store = store();
    store.add(event("txn-1", new BigDecimal("42"), Instant.parse("2026-12-09T18:00:05Z")));
    assertThat(store.currentTotals("customer-globex", "api_calls")).isEmpty();
    assertThat(store.currentTotals("customer-acme", "tokens_used")).isEmpty();
  }
}
