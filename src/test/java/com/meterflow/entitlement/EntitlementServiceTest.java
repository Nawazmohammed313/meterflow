package com.meterflow.entitlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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
 * Entitlements: usage inside the included allowance is free; usage above it debits prepaid credits;
 * usage after credits run out is flagged OVERAGE_EXCEEDED, never dropped.
 */
class EntitlementServiceTest {

  @Test
  void usageInsideAllowanceIsFree() {
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    EntitlementRepository entRepo = mock(EntitlementRepository.class);
    AggregatedUsageRepository aggRepo = mock(AggregatedUsageRepository.class);
    Entitlement ent =
        new Entitlement(
            "customer-acme",
            "api_calls",
            new BigDecimal("1000"),
            new BigDecimal("0.001"),
            Instant.parse("2026-12-01T00:00:00Z"),
            Instant.parse("2027-01-01T00:00:00Z"));
    ent.setCreditBalance(new BigDecimal("50"));
    when(entRepo.findBySubjectAndMetricName(any(), any())).thenReturn(Optional.of(ent));
    when(aggRepo.findBySubjectAndMetricNameAndWindowTypeAndWindowStartBetweenOrderByWindowStartAsc(
            any(), any(), any(), any(), any()))
        .thenReturn(List.of());
    EntitlementService s =
        new EntitlementService(
            entRepo, ledger, aggRepo, new MeterflowMetrics(new SimpleMeterRegistry()));

    s.applyUsage(
        new UsageEvent(
            "txn-1",
            "customer-acme",
            "api_calls",
            new BigDecimal("10"),
            Instant.parse("2026-12-09T10:00:00Z"),
            UsageEvent.IngestionSource.REST));

    org.mockito.Mockito.verifyNoInteractions(ledger);
    assertThat(ent.getCreditBalance()).isEqualByComparingTo("50");
  }

  @Test
  void usageAboveAllowanceDebitsCredits() {
    CreditLedgerRepository ledger = mock(CreditLedgerRepository.class);
    EntitlementRepository entRepo = mock(EntitlementRepository.class);
    AggregatedUsageRepository aggRepo = mock(AggregatedUsageRepository.class);
    Entitlement ent =
        new Entitlement(
            "customer-acme",
            "api_calls",
            new BigDecimal("100"),
            new BigDecimal("0.01"),
            Instant.parse("2026-12-01T00:00:00Z"),
            Instant.parse("2027-01-01T00:00:00Z"));
    ent.setCreditBalance(new BigDecimal("50"));
    when(entRepo.findBySubjectAndMetricName(any(), any())).thenReturn(Optional.of(ent));
    // Period-to-date already 150 (50 over allowance); this 10-unit event
    // is entirely overage: 10 * $0.01 = $0.10 debit.
    AggregatedUsage daily =
        new AggregatedUsage(
            "customer-acme",
            "api_calls",
            AggregatedUsage.WindowType.DAILY,
            Instant.parse("2026-12-09T00:00:00Z"),
            Instant.parse("2026-12-10T00:00:00Z"));
    daily.setSumValue(new BigDecimal("160"));
    when(aggRepo.findBySubjectAndMetricNameAndWindowTypeAndWindowStartBetweenOrderByWindowStartAsc(
            any(), any(), any(), any(), any()))
        .thenReturn(List.of(daily));
    EntitlementService s =
        new EntitlementService(
            entRepo, ledger, aggRepo, new MeterflowMetrics(new SimpleMeterRegistry()));

    s.applyUsage(
        new UsageEvent(
            "txn-2",
            "customer-acme",
            "api_calls",
            new BigDecimal("10"),
            Instant.parse("2026-12-09T10:00:00Z"),
            UsageEvent.IngestionSource.REST));

    ArgumentCaptor<CreditLedgerEntry> captor = ArgumentCaptor.forClass(CreditLedgerEntry.class);
    verify(ledger).save(captor.capture());
    assertThat(captor.getValue().getType()).isEqualTo(CreditLedgerEntry.EntryType.DEBIT);
    assertThat(captor.getValue().getAmount()).isEqualByComparingTo("-0.10");
    assertThat(ent.getCreditBalance()).isEqualByComparingTo("49.90");
  }
}
