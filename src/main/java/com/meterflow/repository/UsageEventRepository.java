package com.meterflow.repository;

import com.meterflow.model.UsageEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UsageEventRepository extends JpaRepository<UsageEvent, Long> {

  Optional<UsageEvent> findByTransactionIdAndSubject(String transactionId, String subject);

  boolean existsByTransactionIdAndSubject(String transactionId, String subject);

  /**
   * Re-derived totals for one window, from raw events only. This is the reconciliation ground
   * truth (ADR-0017): the slow-path aggregate for the same window is compared against these
   * numbers, never the other way round. The window is half-open on {@code occurred_at}; {@code
   * maxIngestedAt} is the newest pre-ingestion edge stamp in the window — the watermark a second
   * pipeline copy compares against.
   */
  interface RawWindowTotals {
    BigDecimal getTotalValue();

    long getEventCount();

    Instant getMaxIngestedAt();
  }

  @Query(
      "select sum(e.value) as totalValue, count(e) as eventCount,"
          + " max(e.ingestedAt) as maxIngestedAt"
          + " from UsageEvent e"
          + " where e.subject = :subject and e.type = :metric"
          + " and e.occurredAt >= :from and e.occurredAt < :to")
  RawWindowTotals rederiveWindow(
      @Param("subject") String subject,
      @Param("metric") String metric,
      @Param("from") Instant from,
      @Param("to") Instant to);

  /**
   * Delayed events in a window: {@code occurred_at} inside the window, but the pre-ingestion edge
   * stamp {@code ingested_at} outside it. These are the events the slow path exists to absorb —
   * the fast path's 30-second window has already closed by the time they arrive.
   */
  @Query(
      "select count(e) from UsageEvent e"
          + " where e.subject = :subject and e.type = :metric"
          + " and e.occurredAt >= :from and e.occurredAt < :to"
          + " and (e.ingestedAt < :from or e.ingestedAt >= :to)")
  long countLateArrivals(
      @Param("subject") String subject,
      @Param("metric") String metric,
      @Param("from") Instant from,
      @Param("to") Instant to);
}
