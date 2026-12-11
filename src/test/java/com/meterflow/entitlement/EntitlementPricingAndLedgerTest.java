package com.meterflow.entitlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.meterflow.ledger.LedgerHashChain;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.AggregatedUsage;
import com.meterflow.model.CreditLedgerEntry;
import com.meterflow.model.Entitlement;
import com.meterflow.model.UsageEvent;
import com.meterflow.pricing.PriceChange;
import com.meterflow.pricing.PricingService;
import com.meterflow.repository.AggregatedUsageRepository;
import com.meterflow.repository.CreditLedgerRepository;
import com.meterflow.repository.EntitlementRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Pricing stream + hash-chained ledger, as used by EntitlementService: a price change mid-period
 * prices earlier events at the old price and later events at the new one, and every ledger row is
 * chained to the previous row for the same (subject, metric).
 */
class EntitlementPricingAndLedgerTest {

  private static final Instant PERIOD_START = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant PERIOD_END = Instant.parse("2027-01-01T00:00:00Z");

  private EntitlementService service(
      Entitlement ent, PricingService pricing, CreditLedgerRepository ledger) {
    EntitlementRepository entRepo = mock(EntitlementRepository.class);
    AggregatedUsageRepository aggRepo = mock(AggregatedUsageRepository.class);
    when(entRepo.findBySubjectAndMetricName(any(), any())).thenReturn(Optional.of(ent));
    when(aggRepo.findBySubjectAndMetricNameAndWindowTypeAndWindowStartBetweenOrderByWindowStartAsc(
            any(), any(), any(), any(), any()))
        .thenAnswer(
            invocation -> {
              // Period-to-date usage is stubbed per test via the
              // entitlement's included units: the daily row sums to the
              // event under test, so the whole event is overage.
              AggregatedUsage daily =
                  new AggregatedUsage(
                      "customer-acme",
                      "api_calls",
                      AggregatedUsage.WindowType.DAILY,
                      Instant.parse("2026-12-09T00:00:00Z"),
                      Instant.parse("2026-12-10T00:00:00Z"));
              daily.setSumValue(new BigDecimal("10"));
              return List.of(daily);
            });
    when(ledger.findTopBySubjectAndMetricNameOrderByIdDesc(any(), any()))
        .thenReturn(Optional.empty());
    return new EntitlementService(
        entRepo, ledger, aggRepo, new MeterflowMetrics(new SimpleMeterRegistry()), pricing);
  }

  private static Entitlement entitlement(BigDecimal included, BigDecimal storedPrice) {
    Entitlement ent =
        new Entitlement(
            "customer-acme", "api_calls", included, storedPrice, PERIOD_START, PERIOD_END);
    ent.setCreditBalance(new BigDecimal("50"));
    return ent;
  }

  private static UsageEvent event(String txn, BigDecimal value, Instant occurredAt) {
    return new UsageEvent(
        txn, "customer-acme", "api_calls", value, occurredAt, UsageEvent.IngestionSource.REST);
  }

  @Test
  void priceChangeMidPeriodPricesEachEventAtItsOwnTime() {
    PricingService pricing = new PricingService();
    // $0.002/unit from Dec 15; nothing before that, so earlier events
    // fall back to the entitlement's stored $0.01/unit.
    pricing.publish(new PriceChange("api_calls", 200L, Instant.parse("2026-12-15T00:00:00Z")));
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    EntitlementService svc =
        service(entitlement(BigDecimal.ZERO, new BigDecimal("0.01")), pricing, ledger);

    svc.applyUsage(
        event("txn-before", new BigDecimal("10"), Instant.parse("2026-12-10T10:00:00Z")));
    svc.applyUsage(
        event("txn-after", new BigDecimal("10"), Instant.parse("2026-12-20T10:00:00Z")));

    ArgumentCaptor<CreditLedgerEntry> captor = ArgumentCaptor.forClass(CreditLedgerEntry.class);
    org.mockito.Mockito.verify(ledger, org.mockito.Mockito.times(2)).save(captor.capture());
    // Before the change: 10 units * $0.01 = $0.10 (fallback price).
    assertThat(captor.getAllValues().get(0).getAmount()).isEqualByComparingTo("-0.10");
    // After the change: 10 units * $0.002 = $0.02 (stream price).
    assertThat(captor.getAllValues().get(1).getAmount()).isEqualByComparingTo("-0.02");
  }

  @Test
  void entitlementWithoutStoredPriceStillRatesFromTheStream() {
    PricingService pricing = new PricingService();
    pricing.publish(new PriceChange("api_calls", 100L, PERIOD_START)); // $0.001/unit
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    EntitlementService svc =
        service(entitlement(BigDecimal.ZERO, null), pricing, ledger);

    svc.applyUsage(
        event("txn-stream-only", new BigDecimal("10"), Instant.parse("2026-12-10T10:00:00Z")));

    ArgumentCaptor<CreditLedgerEntry> captor = ArgumentCaptor.forClass(CreditLedgerEntry.class);
    org.mockito.Mockito.verify(ledger).save(captor.capture());
    // 10 units * $0.001 = $0.01.
    assertThat(captor.getValue().getAmount()).isEqualByComparingTo("-0.01");
    assertThat(captor.getValue().getType()).isEqualTo(CreditLedgerEntry.EntryType.DEBIT);
  }

  @Test
  void ledgerRowsChainToThePreviousRow() {
    PricingService pricing = new PricingService();
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    List<CreditLedgerEntry> saved = new ArrayList<>();
    when(ledger.save(any(CreditLedgerEntry.class)))
        .thenAnswer(
            invocation -> {
              CreditLedgerEntry entry = invocation.getArgument(0);
              saved.add(entry);
              return entry;
            });
    EntitlementService svc =
        service(entitlement(BigDecimal.ZERO, new BigDecimal("0.01")), pricing, ledger);
    // Registered after service(): the helper defaults the "previous
    // entry" lookup to empty, and a later stubbing wins in Mockito.
    // The second write sees the first write as the previous link.
    when(ledger.findTopBySubjectAndMetricNameOrderByIdDesc(any(), any()))
        .thenAnswer(
            invocation ->
                saved.isEmpty()
                    ? Optional.empty()
                    : Optional.of(saved.get(saved.size() - 1)));

    svc.applyUsage(
        event("txn-1", new BigDecimal("10"), Instant.parse("2026-12-10T10:00:00Z")));
    svc.applyUsage(
        event("txn-2", new BigDecimal("10"), Instant.parse("2026-12-10T11:00:00Z")));

    assertThat(saved).hasSize(2);
    assertThat(saved.get(0).getPreviousHash()).isEqualTo(LedgerHashChain.GENESIS);
    assertThat(saved.get(0).getEntryHash()).isNotNull();
    assertThat(saved.get(1).getPreviousHash()).isEqualTo(saved.get(0).getEntryHash());
    assertThat(saved.get(1).getEntryHash()).isNotNull();
    assertThat(LedgerHashChain.verify(saved)).isEmpty();
  }
}
