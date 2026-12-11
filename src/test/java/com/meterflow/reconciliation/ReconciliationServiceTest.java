package com.meterflow.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.meterflow.ledger.LedgerHashChain;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.AggregatedUsage;
import com.meterflow.model.CreditLedgerEntry;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.AggregatedUsageRepository;
import com.meterflow.repository.CreditLedgerRepository;
import com.meterflow.repository.UsageEventRepository;
import com.meterflow.stream.FastPathWindowStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Reconciliation: raw events are the ground truth; the slow path must match them, the fast path
 * matches while its windows are still open, and late arrivals are counted, not hidden.
 */
class ReconciliationServiceTest {

  private static final String SUBJECT = "customer-acme";
  private static final String METRIC = "api_calls";
  private static final Instant FROM = Instant.parse("2026-12-09T18:00:00Z");
  private static final Instant TO = Instant.parse("2026-12-09T18:05:00Z");

  private ReconciliationService service(
      UsageEventRepository events,
      AggregatedUsageRepository agg,
      CreditLedgerRepository ledger,
      FastPathWindowStore fastPath) {
    return new ReconciliationService(events, agg, ledger, fastPath);
  }

  private static UsageEventRepository.RawWindowTotals rawTotals(
      BigDecimal sum, long count, Instant maxIngestedAt) {
    UsageEventRepository.RawWindowTotals totals = mock(UsageEventRepository.RawWindowTotals.class);
    when(totals.getTotalValue()).thenReturn(sum);
    when(totals.getEventCount()).thenReturn(count);
    when(totals.getMaxIngestedAt()).thenReturn(maxIngestedAt);
    return totals;
  }

  private static AggregatedUsage slowRow(BigDecimal sum, long count) {
    AggregatedUsage row =
        new AggregatedUsage(
            SUBJECT, METRIC, AggregatedUsage.WindowType.FIVE_MINUTE, FROM, TO);
    row.setSumValue(sum);
    row.setEventCount(count);
    return row;
  }

  private static UsageEvent fastEvent(String txn, BigDecimal value, Instant occurredAt) {
    UsageEvent event =
        new UsageEvent(txn, SUBJECT, METRIC, value, occurredAt, UsageEvent.IngestionSource.REST);
    event.setIngestedAt(Instant.parse("2026-12-09T18:00:00Z"));
    return event;
  }

  @Test
  void matchingSlowPathAndFullFastPathCoverage() {
    UsageEventRepository events = mock(UsageEventRepository.class);
    AggregatedUsageRepository agg = mock(AggregatedUsageRepository.class);
    // Build the stubbed return values first: calling a stubbing helper
    // inside a thenReturn() argument is unfinished stubbing.
    UsageEventRepository.RawWindowTotals totals =
        rawTotals(new BigDecimal("10"), 10, Instant.parse("2026-12-09T18:04:35Z"));
    when(events.rederiveWindow(eq(SUBJECT), eq(METRIC), eq(FROM), eq(TO))).thenReturn(totals);
    when(events.countLateArrivals(eq(SUBJECT), eq(METRIC), eq(FROM), eq(TO))).thenReturn(0L);
    when(agg.findSlowPathWindows(
            eq(SUBJECT), eq(METRIC), eq(AggregatedUsage.WindowType.FIVE_MINUTE), eq(FROM), eq(TO)))
        .thenReturn(List.of(slowRow(new BigDecimal("10"), 10)));
    FastPathWindowStore fastPath =
        new FastPathWindowStore(new MeterflowMetrics(new SimpleMeterRegistry()));
    // One event per 30-second window: the fast path covers the whole 5 minutes.
    for (int i = 0; i < 10; i++) {
      fastPath.add(
          fastEvent("txn-" + i, BigDecimal.ONE, FROM.plusSeconds(i * 30L + 5)));
    }

    ReconciliationReport report =
        service(events, agg, mock(CreditLedgerRepository.class), fastPath)
            .reconcileWindow(SUBJECT, METRIC, FROM, TO);

    assertThat(report.rawSum()).isEqualByComparingTo("10");
    assertThat(report.rawCount()).isEqualTo(10);
    assertThat(report.slowPathMatches()).isTrue();
    assertThat(report.fastPathMatches()).isTrue();
    assertThat(report.fastPathSum()).isEqualByComparingTo("10");
    assertThat(report.fastPathCount()).isEqualTo(10L);
    assertThat(report.lateArrivals()).isZero();
    assertThat(report.maxIngestedAt()).isEqualTo(Instant.parse("2026-12-09T18:04:35Z"));
  }

  @Test
  void slowPathMismatchIsReportedNotFixed() {
    UsageEventRepository events = mock(UsageEventRepository.class);
    AggregatedUsageRepository agg = mock(AggregatedUsageRepository.class);
    UsageEventRepository.RawWindowTotals totals =
        rawTotals(new BigDecimal("10"), 10, Instant.parse("2026-12-09T18:04:35Z"));
    when(events.rederiveWindow(eq(SUBJECT), eq(METRIC), eq(FROM), eq(TO))).thenReturn(totals);
    when(events.countLateArrivals(eq(SUBJECT), eq(METRIC), eq(FROM), eq(TO))).thenReturn(2L);
    when(agg.findSlowPathWindows(
            eq(SUBJECT), eq(METRIC), eq(AggregatedUsage.WindowType.FIVE_MINUTE), eq(FROM), eq(TO)))
        .thenReturn(List.of(slowRow(new BigDecimal("9"), 9)));
    FastPathWindowStore fastPath =
        new FastPathWindowStore(new MeterflowMetrics(new SimpleMeterRegistry()));

    ReconciliationReport report =
        service(events, agg, mock(CreditLedgerRepository.class), fastPath)
            .reconcileWindow(SUBJECT, METRIC, FROM, TO);

    assertThat(report.slowPathMatches()).isFalse();
    assertThat(report.slowPathSum()).isEqualByComparingTo("9");
    assertThat(report.lateArrivals()).isEqualTo(2L);
    assertThat(report.fastPathSum()).isNull();
    assertThat(report.fastPathMatches()).isNull();
    assertThat(report.notes()).anyMatch(n -> n.contains("Slow path disagrees"));
    assertThat(report.notes()).anyMatch(n -> n.contains("arrived late"));
  }

  @Test
  void ledgerChainVerificationDelegatesToTheHashChain() {
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    CreditLedgerEntry first =
        new CreditLedgerEntry(
            SUBJECT,
            METRIC,
            new BigDecimal("50.00"),
            new BigDecimal("50.00"),
            CreditLedgerEntry.EntryType.TOP_UP,
            null);
    first.setPreviousHash(LedgerHashChain.GENESIS);
    first.setEntryHash(LedgerHashChain.hashEntry(first));
    CreditLedgerEntry second =
        new CreditLedgerEntry(
            SUBJECT,
            METRIC,
            new BigDecimal("-0.05"),
            new BigDecimal("49.95"),
            CreditLedgerEntry.EntryType.DEBIT,
            "txn-1");
    second.setPreviousHash(first.getEntryHash());
    second.setEntryHash(LedgerHashChain.hashEntry(second));
    when(ledger.findBySubjectAndMetricNameOrderByIdAsc(eq(SUBJECT), eq(METRIC)))
        .thenReturn(List.of(first, second));

    ReconciliationService.LedgerVerification verification =
        service(
                mock(UsageEventRepository.class),
                mock(AggregatedUsageRepository.class),
                ledger,
                new FastPathWindowStore(new MeterflowMetrics(new SimpleMeterRegistry())))
            .verifyLedgerChain(SUBJECT, METRIC);

    assertThat(verification.valid()).isTrue();
    assertThat(verification.entryCount()).isEqualTo(2);
  }

  @Test
  void ledgerChainVerificationReportsABreak() {
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    CreditLedgerEntry first =
        new CreditLedgerEntry(
            SUBJECT,
            METRIC,
            new BigDecimal("50.00"),
            new BigDecimal("50.00"),
            CreditLedgerEntry.EntryType.TOP_UP,
            null);
    first.setPreviousHash(LedgerHashChain.GENESIS);
    first.setEntryHash("not-a-real-hash");
    when(ledger.findBySubjectAndMetricNameOrderByIdAsc(eq(SUBJECT), eq(METRIC)))
        .thenReturn(List.of(first));

    ReconciliationService.LedgerVerification verification =
        service(
                mock(UsageEventRepository.class),
                mock(AggregatedUsageRepository.class),
                ledger,
                new FastPathWindowStore(new MeterflowMetrics(new SimpleMeterRegistry())))
            .verifyLedgerChain(SUBJECT, METRIC);

    assertThat(verification.valid()).isFalse();
    assertThat(verification.detail()).contains("recomputes");
  }
}
