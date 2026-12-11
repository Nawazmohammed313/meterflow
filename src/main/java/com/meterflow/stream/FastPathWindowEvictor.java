package com.meterflow.stream;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drains closed fast-path windows on a schedule.
 *
 * <p>Closing a window here means only: the window's 30 seconds are over, so its in-memory totals
 * are snapshotted (logged + metered) and evicted. Nothing is billed from this output and nothing
 * is written to Postgres — the slow path owns durability. If this evictor stops running, the only
 * consequence is unbounded growth of the in-memory map (bounded in practice by the 30-second
 * window: one entry per (subject, metric) per window) and stale fast-path reads; the bill is
 * unaffected, because it never reads this store.
 *
 * <p>The schedule is a fixed delay, not a cron: eviction is best-effort housekeeping, and a
 * delayed run just evicts a little late. Interval defaults to 30 seconds (one window length).
 */
@Component
public class FastPathWindowEvictor {

  private static final Logger log = LoggerFactory.getLogger(FastPathWindowEvictor.class);

  private final FastPathWindowStore store;

  public FastPathWindowEvictor(FastPathWindowStore store) {
    this.store = store;
  }

  @Scheduled(fixedDelayString = "${meterflow.fast-path.evict-interval-ms:30000}")
  public void evictClosedWindows() {
    var closed = store.snapshotClosedWindows(Instant.now());
    if (!closed.isEmpty()) {
      log.info(
          "Fast path closed {} window(s); {} live window(s) remain",
          closed.size(),
          store.liveWindowCount());
      for (FastPathWindowStore.WindowSnapshot w : closed) {
        log.debug(
            "Fast-path window closed: {} {} [{} — {}) sum={} count={} max={} maxIngestedAt={}",
            w.subject(),
            w.metric(),
            w.windowStart(),
            w.windowEnd(),
            w.sum(),
            w.count(),
            w.max(),
            w.maxIngestedAt());
      }
    }
  }

  /** Test seam: evict as-of a fixed instant instead of now. */
  public void evictClosedWindowsAsOf(Instant now) {
    store.snapshotClosedWindows(now);
  }
}
