package com.meterflow.repository;

import com.meterflow.model.AggregatedUsage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * The upsert is the heart of incremental aggregation: re-applying the same event must not create a
 * second row, and a concurrent ingest of two events for the same window must not lose one. Postgres
 * resolves both with a single atomic statement.
 */
public interface AggregatedUsageRepository extends JpaRepository<AggregatedUsage, Long> {

  Optional<AggregatedUsage> findBySubjectAndMetricNameAndWindowTypeAndWindowStart(
      String subject,
      String metricName,
      AggregatedUsage.WindowType windowType,
      Instant windowStart);

  List<AggregatedUsage>
      findBySubjectAndMetricNameAndWindowTypeAndWindowStartBetweenOrderByWindowStartAsc(
          String subject,
          String metricName,
          AggregatedUsage.WindowType windowType,
          Instant from,
          Instant to);

  /**
   * Slow-path rows overlapping a half-open window: window starts in {@code [from, to)}. Used by
   * reconciliation (ADR-0017) to compare the durable 5-minute aggregates against the raw-event
   * re-derivation for the same range. The end is exclusive — a row starting exactly at {@code to}
   * belongs to the next window.
   */
  @Query(
      "select a from AggregatedUsage a where a.subject = :subject"
          + " and a.metricName = :metricName and a.windowType = :windowType"
          + " and a.windowStart >= :from and a.windowStart < :to"
          + " order by a.windowStart asc")
  List<AggregatedUsage> findSlowPathWindows(
      @Param("subject") String subject,
      @Param("metricName") String metricName,
      @Param("windowType") AggregatedUsage.WindowType windowType,
      @Param("from") Instant from,
      @Param("to") Instant to);
  @Query(
      "select a from AggregatedUsage a where a.subject = :subject"
          + " and a.metricName = :metricName and a.windowType = :windowType"
          + " and a.windowStart between :from and :to and a.windowStart > :after"
          + " order by a.windowStart asc")
  List<AggregatedUsage> findPage(
      @Param("subject") String subject,
      @Param("metricName") String metricName,
      @Param("windowType") AggregatedUsage.WindowType windowType,
      @Param("from") Instant from,
      @Param("to") Instant to,
      @Param("after") Instant after,
      org.springframework.data.domain.Pageable pageable);

  @Modifying
  @Query(
      value =
          """
          INSERT INTO aggregated_usage
            (subject, metric_name, window_type, window_start, window_end,
             sum_value, event_count, max_value, updated_at)
          VALUES (:subject, :metricName, :windowType, :windowStart, :windowEnd,
                  :value, 1, :value, NOW())
          ON CONFLICT (subject, metric_name, window_type, window_start)
          DO UPDATE SET
            sum_value   = aggregated_usage.sum_value + EXCLUDED.sum_value,
            event_count = aggregated_usage.event_count + 1,
            max_value   = GREATEST(aggregated_usage.max_value, EXCLUDED.max_value),
            updated_at  = NOW()
          """,
      nativeQuery = true)
  void upsert(
      @Param("subject") String subject,
      @Param("metricName") String metricName,
      @Param("windowType") String windowType,
      @Param("windowStart") Instant windowStart,
      @Param("windowEnd") Instant windowEnd,
      @Param("value") java.math.BigDecimal value);
}
