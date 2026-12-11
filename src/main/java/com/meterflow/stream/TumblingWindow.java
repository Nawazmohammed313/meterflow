package com.meterflow.stream;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * A tumbling window: fixed-size, non-overlapping, half-open {@code [start, end)}.
 *
 * <p>This is the window math shared by the fast path (in-memory, see {@link FastPathWindowStore})
 * and the slow path (durable Postgres upserts, see {@code AggregationService}). One definition, two
 * runtimes: a window that means one thing in memory and another in Postgres is how aggregates stop
 * reconciling. Windows are always derived from {@code occurred_at} (when the usage happened), never
 * from arrival time, so a late or out-of-order event lands in the window it belongs to.
 *
 * <p>Stripe's usage-based billing runs a 30-second in-memory tumbling window on its fast path and a
 * 5-minute window on its slow path ("How we built it: Usage-based billing", 2025-01-28). meterflow
 * uses the same two sizes: 30 seconds in {@link FastPathWindowStore}, 5 minutes as the durable
 * {@code FIVE_MINUTE} window in Postgres. The class is deliberately pure — no Spring, no I/O — so
 * the boundary arithmetic is unit-testable in isolation.
 */
public final class TumblingWindow {

  /** Fast-path window: 30 seconds, matching Stripe's fast path. */
  public static final Duration FAST_PATH = Duration.ofSeconds(30);

  /** Slow-path window: 5 minutes, matching Stripe's slow path. */
  public static final Duration SLOW_PATH = Duration.ofMinutes(5);

  private final Duration size;

  public TumblingWindow(Duration size) {
    if (size == null || size.isZero() || size.isNegative()) {
      throw new IllegalArgumentException("window size must be a positive duration");
    }
    if (size.getNano() != 0) {
      // Both production sizes are whole seconds; sub-second windows
      // would need nano-aware flooring, which this class does not do.
      throw new IllegalArgumentException("window size must be a whole number of seconds");
    }
    this.size = size;
  }

  public Duration size() {
    return size;
  }

  /**
   * Start of the window containing {@code instant} (floor, never round). An event exactly on a
   * boundary belongs to the window starting at that instant.
   */
  public Instant startFor(Instant instant) {
    long epochSeconds = instant.getEpochSecond();
    long sizeSeconds = size.getSeconds();
    long startSeconds = Math.floorDiv(epochSeconds, sizeSeconds) * sizeSeconds;
    return Instant.ofEpochSecond(startSeconds);
  }

  /** End of the window containing {@code instant} (exclusive). */
  public Instant endFor(Instant instant) {
    return startFor(instant).plus(size);
  }

  /** End of the window starting at {@code windowStart} (exclusive). */
  public Instant endOf(Instant windowStart) {
    return windowStart.plus(size);
  }

  /** True when {@code instant} falls in the window starting at {@code windowStart}. */
  public boolean contains(Instant windowStart, Instant instant) {
    return !instant.isBefore(windowStart) && instant.isBefore(endOf(windowStart));
  }

  /** Truncate to a whole minute, for the legacy hourly/daily rollups. */
  public static Instant truncateToHour(Instant instant) {
    return instant.truncatedTo(ChronoUnit.HOURS);
  }

  /** Truncate to a whole day, for the legacy hourly/daily rollups. */
  public static Instant truncateToDay(Instant instant) {
    return instant.truncatedTo(ChronoUnit.DAYS);
  }
}
