package com.meterflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * The billing read model: one row per (subject, metric, window, window start).
 *
 * <p>Rollups are updated incrementally on ingest — {@code sum_value}, {@code event_count} and
 * {@code max_value} are maintained with an {@code ON CONFLICT … DO UPDATE} upsert — so a billing
 * query is a single indexed lookup over a small table, never a scan of raw events. The unique
 * constraint on (subject, metric, window, window_start) is what makes the upsert (and a replay)
 * safe.
 */
@Entity
@Table(
    name = "aggregated_usage",
    uniqueConstraints =
        @UniqueConstraint(
            name = "uq_aggregated_usage_window",
            columnNames = {"subject", "metric_name", "window_type", "window_start"}),
    indexes =
        @Index(name = "idx_aggregated_usage_subject_window", columnList = "subject, window_start"))
public class AggregatedUsage {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = 128)
  private String subject;

  @Column(name = "metric_name", nullable = false, length = 128)
  private String metricName;

  @Column(name = "window_type", nullable = false, length = 16)
  @Enumerated(EnumType.STRING)
  private WindowType windowType;

  @Column(name = "window_start", nullable = false)
  private Instant windowStart;

  @Column(name = "window_end", nullable = false)
  private Instant windowEnd;

  @Column(name = "sum_value", nullable = false, precision = 19, scale = 4)
  private BigDecimal sumValue = BigDecimal.ZERO;

  @Column(name = "event_count", nullable = false)
  private long eventCount;

  @Column(name = "max_value", precision = 19, scale = 4)
  private BigDecimal maxValue;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt = Instant.now();

  protected AggregatedUsage() {}

  public AggregatedUsage(
      String subject,
      String metricName,
      WindowType windowType,
      Instant windowStart,
      Instant windowEnd) {
    this.subject = subject;
    this.metricName = metricName;
    this.windowType = windowType;
    this.windowStart = windowStart;
    this.windowEnd = windowEnd;
  }

  public enum WindowType {
    HOURLY,
    DAILY,
    /**
     * The durable slow-path window (Stripe model: 5-minute window to the transactional ledger).
     * HOURLY/DAILY remain the billing read-model windows; FIVE_MINUTE is the window
     * reconciliation compares raw events against.
     */
    FIVE_MINUTE
  }

  public Long getId() {
    return id;
  }

  public String getSubject() {
    return subject;
  }

  public String getMetricName() {
    return metricName;
  }

  public WindowType getWindowType() {
    return windowType;
  }

  public Instant getWindowStart() {
    return windowStart;
  }

  public Instant getWindowEnd() {
    return windowEnd;
  }

  public BigDecimal getSumValue() {
    return sumValue;
  }

  public void setSumValue(BigDecimal sumValue) {
    this.sumValue = sumValue;
  }

  public long getEventCount() {
    return eventCount;
  }

  public void setEventCount(long eventCount) {
    this.eventCount = eventCount;
  }

  public BigDecimal getMaxValue() {
    return maxValue;
  }

  public void setMaxValue(BigDecimal maxValue) {
    this.maxValue = maxValue;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
