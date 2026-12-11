package com.meterflow.aggregation;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.AggregatedUsage;
import com.meterflow.model.UsageEvent;
import com.meterflow.platform.CursorPage;
import com.meterflow.repository.AggregatedUsageRepository;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Incremental windowed aggregation — the durable slow path.
 *
 * <p>Each accepted event updates three rollup rows — the 5-minute, hour, and day containing {@code
 * occurred_at} — via a single atomic Postgres upsert ({@code ON CONFLICT … DO UPDATE}). The
 * 5-minute window is the Stripe-modelled slow path ("How we built it: Usage-based billing":
 * 5-minute window, events written to disk in a transactional ledger, accommodating delayed /
 * out-of-order events); HOURLY/DAILY remain the billing read-model windows. There is no batch job
 * and no on-read scan: the aggregates are always current, and a replay of an already-accepted
 * event never reaches this code because ingestion dedups first. The {@code MAX} rollup (for gauge
 * metrics such as {@code active_seats}) keeps the peak value in the window.
 *
 * <p>At very high volume this synchronous step would move to a stream processor (Kafka Streams /
 * Flink); see ADR-0003 for that trade-off. The upsert contract (one row per window, atomic
 * increment) is what a future stream job would have to preserve.
 */
@Service
public class AggregationService {

  private final AggregatedUsageRepository aggregatedUsageRepository;
  private final MeterflowMetrics metrics;

  public AggregationService(
      AggregatedUsageRepository aggregatedUsageRepository, MeterflowMetrics metrics) {
    this.aggregatedUsageRepository = aggregatedUsageRepository;
    this.metrics = metrics;
  }

  @Transactional
  public void apply(UsageEvent event) {
    Timer.Sample sample = metrics.aggregationSample();
    try {
      // The upsert maintains SUM, COUNT and MAX for every metric, so
      // a billing query can use whichever rollup its metric defines
      // (see BillableMetric.AggregationType). An event for an
      // as-yet-undefined metric type is still aggregated — ingestion
      // never blocks on a missing metric definition.
      //
      // Windows are keyed by occurred_at, never received_at: a
      // late-arriving or out-of-order event lands in the window it
      // belongs to, and because SUM/COUNT/MAX are commutative the
      // order events arrive in cannot change the result. An event
      // exactly on a window boundary belongs to the window starting
      // at that instant (truncation is a floor, not a round).
      applyWindow(
          event,
          AggregatedUsage.WindowType.FIVE_MINUTE,
          truncateToFiveMinutes(event.getOccurredAt()));
      applyWindow(event, AggregatedUsage.WindowType.HOURLY, truncateToHour(event.getOccurredAt()));
      applyWindow(event, AggregatedUsage.WindowType.DAILY, truncateToDay(event.getOccurredAt()));
    } finally {
      metrics.stopAggregation(sample);
    }
  }

  private void applyWindow(
      UsageEvent event, AggregatedUsage.WindowType windowType, Instant windowStart) {
    Instant windowEnd =
        switch (windowType) {
          case FIVE_MINUTE -> windowStart.plus(5, ChronoUnit.MINUTES);
          case HOURLY -> windowStart.plus(1, ChronoUnit.HOURS);
          case DAILY -> windowStart.plus(1, ChronoUnit.DAYS);
        };
    aggregatedUsageRepository.upsert(
        event.getSubject(),
        event.getType(),
        windowType.name(),
        windowStart,
        windowEnd,
        event.getValue());
  }

  public List<AggregatedUsage> query(
      String subject, String metric, AggregatedUsage.WindowType window, Instant from, Instant to) {
    return aggregatedUsageRepository
        .findBySubjectAndMetricNameAndWindowTypeAndWindowStartBetweenOrderByWindowStartAsc(
            subject, metric, window, from, to);
  }

  /**
   * Cursor-paginated usage query (ADR-0010). A missing cursor starts at {@code from}; a malformed
   * cursor is a 400. The cursor carries the last window start seen; the id component echoes the
   * subject.
   */
  public CursorPage.Page<AggregatedUsage> queryPage(
      String subject,
      String metric,
      AggregatedUsage.WindowType window,
      Instant from,
      Instant to,
      int limit,
      String cursor) {
    int pageSize = CursorPage.limit(limit, 50, 100);
    Instant after = from;
    if (cursor != null && !cursor.isBlank()) {
      after =
          CursorPage.decode(cursor)
              .orElseThrow(() -> new IllegalArgumentException("invalid cursor"))
              .timestamp();
    }
    java.util.List<AggregatedUsage> fetched =
        aggregatedUsageRepository.findPage(
            subject, metric, window, from, to, after, PageRequest.of(0, pageSize + 1));
    return CursorPage.of(
        fetched, pageSize, row -> new CursorPage.Cursor(row.getWindowStart(), subject));
  }

  static Instant truncateToHour(Instant instant) {
    return instant.truncatedTo(ChronoUnit.HOURS);
  }

  static Instant truncateToDay(Instant instant) {
    return instant.truncatedTo(ChronoUnit.DAYS);
  }

  /** Start of the 5-minute slow-path window containing {@code instant} (floor, never round). */
  static Instant truncateToFiveMinutes(Instant instant) {
    long epochSeconds = instant.getEpochSecond();
    long startSeconds = Math.floorDiv(epochSeconds, 5 * 60) * (5 * 60);
    return Instant.ofEpochSecond(startSeconds);
  }

  /** Start of the window containing {@code occurredAt} (floor, never round). */
  static Instant windowStartFor(AggregatedUsage.WindowType window, Instant occurredAt) {
    return switch (window) {
      case FIVE_MINUTE -> truncateToFiveMinutes(occurredAt);
      case HOURLY -> truncateToHour(occurredAt);
      case DAILY -> truncateToDay(occurredAt);
    };
  }
}
