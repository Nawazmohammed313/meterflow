package com.meterflow.reconciliation;

import com.meterflow.ledger.LedgerHashChain;
import com.meterflow.model.AggregatedUsage;
import com.meterflow.model.CreditLedgerEntry;
import com.meterflow.repository.AggregatedUsageRepository;
import com.meterflow.repository.CreditLedgerRepository;
import com.meterflow.repository.UsageEventRepository;
import com.meterflow.stream.FastPathWindowStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Reconciliation by pre-ingestion timestamp metadata.
 *
 * <p>Modelled on Stripe's usage-based-billing reconciliation ("How we built it: Usage-based
 * billing", 2025-01-28): two copies of a stream are compared using metadata generated <em>before
 * </em> the stream splits — a standardised timestamp, plus event type and source. meterflow's two
 * copies are the in-memory fast path and the durable slow path, and the metadata is {@code
 * ingested_at}, stamped once at the edge before either path sees the event (see {@code
 * EdgeEventEnvelope}).
 *
 * <p>This service never fixes anything: it reports matched / mismatched / missing and leaves the
 * repair to an operator (replay from raw events, or the DLQ runbook). A reconciliation that
 * silently auto-fixed would destroy the audit trail it exists to protect.
 */
@Service
public class ReconciliationService {

  /** Outcome of verifying one (subject, metric) credit-ledger hash chain. */
  public record LedgerVerification(
      String subject, String metric, long entryCount, boolean valid, String detail) {}

  private final UsageEventRepository eventRepository;
  private final AggregatedUsageRepository aggregatedUsageRepository;
  private final CreditLedgerRepository ledgerRepository;
  private final FastPathWindowStore fastPath;

  public ReconciliationService(
      UsageEventRepository eventRepository,
      AggregatedUsageRepository aggregatedUsageRepository,
      CreditLedgerRepository ledgerRepository,
      FastPathWindowStore fastPath) {
    this.eventRepository = eventRepository;
    this.aggregatedUsageRepository = aggregatedUsageRepository;
    this.ledgerRepository = ledgerRepository;
    this.fastPath = fastPath;
  }

  /**
   * Re-derive a window from raw events and compare it with the slow-path and fast-path aggregates.
   * The window is half-open {@code [windowStart, windowEnd)} and is expected to align to
   * 5-minute boundaries (the slow-path window size); unaligned windows still reconcile, but the
   * slow-path comparison then covers only the 5-minute rows fully inside the range.
   */
  public ReconciliationReport reconcileWindow(
      String subject, String metric, Instant windowStart, Instant windowEnd) {
    List<String> notes = new ArrayList<>();

    UsageEventRepository.RawWindowTotals raw =
        eventRepository.rederiveWindow(subject, metric, windowStart, windowEnd);
    BigDecimal rawSum =
        raw == null || raw.getTotalValue() == null ? BigDecimal.ZERO : raw.getTotalValue();
    long rawCount = raw == null ? 0 : raw.getEventCount();
    Instant maxIngestedAt = raw == null ? null : raw.getMaxIngestedAt();
    long lateArrivals =
        eventRepository.countLateArrivals(subject, metric, windowStart, windowEnd);

    List<AggregatedUsage> slowRows =
        aggregatedUsageRepository.findSlowPathWindows(
            subject, metric, AggregatedUsage.WindowType.FIVE_MINUTE, windowStart, windowEnd);
    BigDecimal slowSum =
        slowRows.stream()
            .map(r -> r.getSumValue() == null ? BigDecimal.ZERO : r.getSumValue())
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    long slowCount = slowRows.stream().mapToLong(AggregatedUsage::getEventCount).sum();
    boolean slowMatches =
        slowSum.compareTo(rawSum) == 0 && slowCount == rawCount;
    if (!slowMatches) {
      notes.add(
          "Slow path disagrees with raw events: check for events persisted but never aggregated"
              + " (async publish gap, ADR-0011) or a corrupted aggregate row.");
    }
    if (slowRows.isEmpty() && rawCount > 0) {
      notes.add("No 5-minute slow-path rows overlap this window although raw events exist.");
    }

    // Fast path: only still-open windows can be compared. Evicted
    // windows are gone by design — that is a null, not a zero.
    List<FastPathWindowStore.WindowSnapshot> open =
        fastPath.currentTotals(subject, metric).stream()
            .filter(
                w ->
                    !w.windowStart().isBefore(windowStart)
                        && w.windowStart().isBefore(windowEnd))
            .toList();
    BigDecimal fastSum = null;
    Long fastCount = null;
    Boolean fastMatches = null;
    if (!open.isEmpty()) {
      fastSum =
          open.stream()
              .map(w -> w.sum() == null ? BigDecimal.ZERO : w.sum())
              .reduce(BigDecimal.ZERO, BigDecimal::add);
      fastCount = open.stream().mapToLong(FastPathWindowStore.WindowSnapshot::count).sum();
      // The fast path only covers the open slice of the window, so a
      // strict equality check is only meaningful when the open windows
      // cover the whole requested range.
      Instant openStart =
          open.stream()
              .map(FastPathWindowStore.WindowSnapshot::windowStart)
              .min(Instant::compareTo)
              .orElse(windowStart);
      Instant openEnd =
          open.stream()
              .map(FastPathWindowStore.WindowSnapshot::windowEnd)
              .max(Instant::compareTo)
              .orElse(windowStart);
      if (openStart.equals(windowStart) && !openEnd.isBefore(windowEnd)) {
        fastMatches = fastSum.compareTo(rawSum) == 0 && fastCount == rawCount;
        if (!fastMatches) {
          notes.add("Fast path disagrees with raw events for the covered range.");
        }
      } else {
        notes.add(
            "Fast path only covers part of this window ("
                + openStart
                + " — "
                + openEnd
                + "); the rest was already evicted and is not comparable.");
      }
    } else {
      notes.add("Fast path has no open windows in this range (already evicted or never fed).");
    }

    if (lateArrivals > 0) {
      notes.add(
          lateArrivals
              + " event(s) arrived late (occurred_at inside the window, ingested_at outside"
              + " it); the slow path absorbed them by occurred_at.");
    }

    return new ReconciliationReport(
        subject,
        metric,
        windowStart,
        windowEnd,
        rawSum,
        rawCount,
        maxIngestedAt,
        lateArrivals,
        slowSum,
        slowCount,
        slowMatches,
        fastSum,
        fastCount,
        fastMatches,
        List.copyOf(notes));
  }

  /** Verify the hash chain of one (subject, metric) credit ledger, oldest entry first. */
  public LedgerVerification verifyLedgerChain(String subject, String metric) {
    List<CreditLedgerEntry> entries =
        ledgerRepository.findBySubjectAndMetricNameOrderByIdAsc(subject, metric);
    Optional<String> breakage = LedgerHashChain.verify(entries);
    return new LedgerVerification(
        subject,
        metric,
        entries.size(),
        breakage.isEmpty(),
        breakage.orElse("chain holds for " + entries.size() + " entr"
            + (entries.size() == 1 ? "y" : "ies")));
  }
}
