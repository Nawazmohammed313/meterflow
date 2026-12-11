package com.meterflow.stream;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.UsageEvent;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The fast path: near-real-time aggregates in memory, never in Postgres.
 *
 * <p>Modelled on Stripe's fast path in "How we built it: Usage-based billing" (2025-01-28): a
 * 30-second tumbling window, held in memory, whose job is time-sensitive reads — billing alerts
 * and credit-exhaustion checks — not the bill itself. The bill always comes from the slow path
 * (durable Postgres windows), which is the only path that can absorb delayed and out-of-order
 * events and survive a restart.
 *
 * <p>Rules of this store, stated so nobody mistakes it for the record:
 *
 * <ul>
 *   <li>Windows are keyed by {@code occurred_at}, exactly like the slow path, and stamped with the
 *       same pre-ingestion {@code ingested_at} the event carries — the fast and slow paths are two
 *       views of the same event, reconcilable by {@code ingested_at} (see {@code
 *       ReconciliationService}).
 *   <li>Data here is <em>ephemeral</em>: a closed window is evicted once snapshotted, and a process
 *       restart drops every open window. Losing the fast path loses nothing billable — the slow
 *       path re-derives everything from raw events.
 *   <li>SUM / COUNT / MAX are commutative, so arrival order cannot change a window's totals.
 *   <li>The store is per-process. In split mode (ADR-0011) the aggregation worker is a second
 *       process with its own, empty fast path; the ingest process is where fast-path reads are
 *       served. That is a known limit, not a bug — see ADR-0015.
 * </ul>
 */
@Component
public class FastPathWindowStore {

  /** One in-memory window: totals for a single (subject, metric, windowStart). */
  public record WindowSnapshot(
      String subject,
      String metric,
      Instant windowStart,
      Instant windowEnd,
      BigDecimal sum,
      long count,
      BigDecimal max,
      Instant maxIngestedAt) {}

  private record WindowKey(String subject, String metric, Instant windowStart) {}

  /** Mutable per-window state; guarded by synchronising on the instance. */
  private static final class WindowState {
    private BigDecimal sum = BigDecimal.ZERO;
    private long count;
    private BigDecimal max;
    private Instant maxIngestedAt;

    synchronized void add(BigDecimal value, Instant ingestedAt) {
      sum = sum.add(value);
      count++;
      if (max == null || value.compareTo(max) > 0) {
        max = value;
      }
      if (maxIngestedAt == null || ingestedAt.isAfter(maxIngestedAt)) {
        maxIngestedAt = ingestedAt;
      }
    }

    synchronized WindowSnapshot snapshot(WindowKey key, Instant windowEnd) {
      return new WindowSnapshot(
          key.subject(), key.metric(), key.windowStart(), windowEnd, sum, count, max,
          maxIngestedAt);
    }
  }

  private final TumblingWindow window;
  private final MeterflowMetrics metrics;
  private final Map<WindowKey, WindowState> windows = new ConcurrentHashMap<>();

  @Autowired
  public FastPathWindowStore(
      MeterflowMetrics metrics,
      @Value("${meterflow.fast-path.window-seconds:30}") long windowSeconds) {
    this.metrics = metrics;
    this.window = new TumblingWindow(Duration.ofSeconds(windowSeconds));
  }

  /** Test / manual-construction entry point: 30-second windows, the production size. */
  public FastPathWindowStore(MeterflowMetrics metrics) {
    this(metrics, TumblingWindow.FAST_PATH.getSeconds());
  }

  public Duration windowSize() {
    return window.size();
  }

  /** Fold one accepted event into its window. Never touches Postgres. */
  public void add(UsageEvent event) {
    Instant windowStart = window.startFor(event.getOccurredAt());
    WindowKey key = new WindowKey(event.getSubject(), event.getType(), windowStart);
    windows
        .computeIfAbsent(key, k -> new WindowState())
        .add(event.getValue(), event.getIngestedAt());
    metrics.fastPathEvent();
  }

  /**
   * Snapshots of the still-open windows for one subject + metric, newest first. A window is "open"
   * until {@link #snapshotClosedWindows(Instant)} evicts it; reads never evict.
   */
  public List<WindowSnapshot> currentTotals(String subject, String metric) {
    List<WindowSnapshot> out = new ArrayList<>();
    for (Map.Entry<WindowKey, WindowState> e : windows.entrySet()) {
      WindowKey key = e.getKey();
      if (key.subject().equals(subject) && key.metric().equals(metric)) {
        out.add(e.getValue().snapshot(key, window.endOf(key.windowStart())));
      }
    }
    out.sort((a, b) -> b.windowStart().compareTo(a.windowStart()));
    return out;
  }

  /**
   * Snapshot and evict every window whose end is at or before {@code now}. Called by the evictor
   * on a schedule; the returned windows are the fast path's closed output — logged and metered,
   * never billed from. Eviction is what bounds this store's memory: at most one window per
   * (subject, metric) per 30 seconds can be live.
   */
  public List<WindowSnapshot> snapshotClosedWindows(Instant now) {
    List<WindowSnapshot> closed = new ArrayList<>();
    for (Map.Entry<WindowKey, WindowState> e : windows.entrySet()) {
      WindowKey key = e.getKey();
      if (!window.endOf(key.windowStart()).isAfter(now)) {
        WindowState removed = windows.remove(key);
        if (removed != null) {
          closed.add(removed.snapshot(key, window.endOf(key.windowStart())));
          metrics.fastPathWindowClosed();
        }
      }
    }
    closed.sort((a, b) -> a.windowStart().compareTo(b.windowStart()));
    return closed;
  }

  /** Live window count (open windows only). Exposed for tests and the evictor's logging. */
  public int liveWindowCount() {
    return windows.size();
  }
}
