package com.meterflow.entitlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.AggregatedUsage;
import com.meterflow.model.CreditLedgerEntry;
import com.meterflow.model.Entitlement;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.AggregatedUsageRepository;
import com.meterflow.repository.CreditLedgerRepository;
import com.meterflow.repository.EntitlementRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Entitlement edges: straddling the allowance boundary, exact-allowance, exact-balance, usage
 * outside the entitlement period, exhausted credits, and top-up validation.
 */
class EntitlementEdgeCasesTest {

  private static final Instant PERIOD_START = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant PERIOD_END = Instant.parse("2027-01-01T00:00:00Z");

  private Entitlement entitlement(BigDecimal included, BigDecimal price, BigDecimal balance) {
    Entitlement ent =
        new Entitlement("customer-acme", "api_calls", included, price, PERIOD_START, PERIOD_END);
    ent.setCreditBalance(balance);
    return ent;
  }

  private EntitlementService service(
      Entitlement ent, BigDecimal periodToDateSum, CreditLedgerRepository ledger) {
    EntitlementRepository entRepo = mock(EntitlementRepository.class);
    AggregatedUsageRepository aggRepo = mock(AggregatedUsageRepository.class);
    when(entRepo.findBySubjectAndMetricName(any(), any())).thenReturn(Optional.of(ent));
    AggregatedUsage daily =
        new AggregatedUsage(
            "customer-acme",
            "api_calls",
            AggregatedUsage.WindowType.DAILY,
            Instant.parse("2026-12-09T00:00:00Z"),
            Instant.parse("2026-12-10T00:00:00Z"));
    daily.setSumValue(periodToDateSum);
    when(aggRepo.findBySubjectAndMetricNameAndWindowTypeAndWindowStartBetweenOrderByWindowStartAsc(
            any(), any(), any(), any(), any()))
        .thenReturn(List.of(daily));
    return new EntitlementService(
        entRepo, ledger, aggRepo, new MeterflowMetrics(new SimpleMeterRegistry()));
  }

  private static UsageEvent event(String txn, BigDecimal value, Instant occurredAt) {
    return new UsageEvent(
        txn, "customer-acme", "api_calls", value, occurredAt, UsageEvent.IngestionSource.REST);
  }

  @Test
  void eventStraddlingAllowanceChargesOnlyTheOveragePart() {
    // Included 100, prior usage 95, this event 10 -> period total 105:
    // only 5 units are overage: 5 * $0.01 = $0.05.
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    Entitlement ent =
        entitlement(new BigDecimal("100"), new BigDecimal("0.01"), new BigDecimal("50"));
    service(ent, new BigDecimal("105"), ledger)
        .applyUsage(
            event("txn-straddle", new BigDecimal("10"), Instant.parse("2026-12-09T10:00:00Z")));
    ArgumentCaptor<CreditLedgerEntry> captor = ArgumentCaptor.forClass(CreditLedgerEntry.class);
    verify(ledger).save(captor.capture());
    assertThat(captor.getValue().getType()).isEqualTo(CreditLedgerEntry.EntryType.DEBIT);
    assertThat(captor.getValue().getAmount()).isEqualByComparingTo("-0.05");
    assertThat(ent.getCreditBalance()).isEqualByComparingTo("49.95");
  }

  @Test
  void usageExactlyAtAllowanceIsFree() {
    // Prior 90 + this event 10 = 100 = included exactly: no charge.
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    Entitlement ent =
        entitlement(new BigDecimal("100"), new BigDecimal("0.01"), new BigDecimal("50"));
    service(ent, new BigDecimal("100"), ledger)
        .applyUsage(
            event("txn-exact", new BigDecimal("10"), Instant.parse("2026-12-09T10:00:00Z")));
    verifyNoInteractions(ledger);
    assertThat(ent.getCreditBalance()).isEqualByComparingTo("50");
  }

  @Test
  void creditBalanceExactlyCoveringChargeIsFullySpent() {
    // Included 0, 10 units * $0.10 = $1.00, balance exactly $1.00 -> $0.00 left.
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    Entitlement ent = entitlement(BigDecimal.ZERO, new BigDecimal("0.10"), new BigDecimal("1.00"));
    service(ent, new BigDecimal("10"), ledger)
        .applyUsage(
            event(
                "txn-exact-balance", new BigDecimal("10"), Instant.parse("2026-12-09T10:00:00Z")));
    ArgumentCaptor<CreditLedgerEntry> captor = ArgumentCaptor.forClass(CreditLedgerEntry.class);
    verify(ledger).save(captor.capture());
    assertThat(captor.getValue().getType()).isEqualTo(CreditLedgerEntry.EntryType.DEBIT);
    assertThat(ent.getCreditBalance()).isEqualByComparingTo("0");
  }

  @Test
  void usageOutsideEntitlementPeriodIsCountedNotBilled() {
    // Event in February, entitlement period ended 1 Jan: counted by
    // ingestion, but no debit against December's credits.
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    Entitlement ent =
        entitlement(new BigDecimal("100"), new BigDecimal("0.01"), new BigDecimal("50"));
    service(ent, new BigDecimal("1000"), ledger)
        .applyUsage(
            event("txn-next-period", new BigDecimal("10"), Instant.parse("2027-02-01T10:00:00Z")));
    verifyNoInteractions(ledger);
    assertThat(ent.getCreditBalance()).isEqualByComparingTo("50");
  }

  @Test
  void eventExactlyAtPeriodEndBelongsToNextPeriod() {
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    Entitlement ent =
        entitlement(new BigDecimal("100"), new BigDecimal("0.01"), new BigDecimal("50"));
    service(ent, new BigDecimal("1000"), ledger)
        .applyUsage(event("txn-period-end", new BigDecimal("10"), PERIOD_END));
    verifyNoInteractions(ledger);
  }

  @Test
  void overageBeyondBalanceIsFlaggedNeverDropped() {
    // 10 units * $0.10 = $1.00 charge, only $0.05 credit: the usage
    // still counts and an OVERAGE_EXCEEDED entry flags it for invoicing.
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    Entitlement ent = entitlement(BigDecimal.ZERO, new BigDecimal("0.10"), new BigDecimal("0.05"));
    service(ent, new BigDecimal("10"), ledger)
        .applyUsage(
            event("txn-broke", new BigDecimal("10"), Instant.parse("2026-12-09T10:00:00Z")));
    ArgumentCaptor<CreditLedgerEntry> captor = ArgumentCaptor.forClass(CreditLedgerEntry.class);
    verify(ledger).save(captor.capture());
    assertThat(captor.getValue().getType()).isEqualTo(CreditLedgerEntry.EntryType.OVERAGE_EXCEEDED);
    assertThat(ent.getCreditBalance()).isEqualByComparingTo("0.05");
  }

  @Test
  void negativeOrZeroTopUpIsRejected() {
    EntitlementRepository entRepo = mock(EntitlementRepository.class);
    EntitlementService svc =
        new EntitlementService(
            entRepo,
            mock(CreditLedgerRepository.class),
            mock(AggregatedUsageRepository.class),
            new MeterflowMetrics(new SimpleMeterRegistry()));
    assertThatThrownBy(() -> svc.topUp("customer-acme", "api_calls", new BigDecimal("-5")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> svc.topUp("customer-acme", "api_calls", BigDecimal.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void topUpOnMissingEntitlementThrows() {
    EntitlementRepository entRepo = mock(EntitlementRepository.class);
    when(entRepo.findBySubjectAndMetricName(any(), any())).thenReturn(Optional.empty());
    EntitlementService svc =
        new EntitlementService(
            entRepo,
            mock(CreditLedgerRepository.class),
            mock(AggregatedUsageRepository.class),
            new MeterflowMetrics(new SimpleMeterRegistry()));
    assertThatThrownBy(() -> svc.topUp("customer-ghost", "api_calls", new BigDecimal("10")))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
