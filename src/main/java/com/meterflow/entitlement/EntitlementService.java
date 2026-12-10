package com.meterflow.entitlement;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.CreditLedgerEntry;
import com.meterflow.model.Entitlement;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.AggregatedUsageRepository;
import com.meterflow.repository.CreditLedgerRepository;
import com.meterflow.repository.EntitlementRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Entitlements and prepaid credits.
 *
 * <p>For each accepted event, if the subject has an entitlement for that metric we compare
 * period-to-date usage against the included allowance: usage inside the allowance is free; usage
 * above it is charged at the overage price against the prepaid credit balance. The debit is a
 * ledger row written in the same transaction as the aggregation update, so the balance is always
 * reconcilable (balance = sum of ledger rows).
 *
 * <p>If credits run out, the event is still counted (usage is a fact — dropping it would corrupt
 * billing) and an {@code OVERAGE_EXCEEDED} ledger entry flags it for dunning / invoicing. Never
 * silently drop.
 */
@Service
public class EntitlementService {

  private final EntitlementRepository entitlementRepository;
  private final CreditLedgerRepository ledgerRepository;
  private final AggregatedUsageRepository aggregatedUsageRepository;
  private final MeterflowMetrics metrics;

  public EntitlementService(
      EntitlementRepository entitlementRepository,
      CreditLedgerRepository ledgerRepository,
      AggregatedUsageRepository aggregatedUsageRepository,
      MeterflowMetrics metrics) {
    this.entitlementRepository = entitlementRepository;
    this.ledgerRepository = ledgerRepository;
    this.aggregatedUsageRepository = aggregatedUsageRepository;
    this.metrics = metrics;
  }

  @Transactional
  public void applyUsage(UsageEvent event) {
    Optional<Entitlement> entitlement =
        entitlementRepository.findBySubjectAndMetricName(event.getSubject(), event.getType());
    if (entitlement.isEmpty() || entitlement.get().getOveragePricePerUnit() == null) {
      return; // No entitlement / no overage price: usage is unbilled.
    }
    Entitlement ent = entitlement.get();

    // Usage outside the entitlement's period is still counted (usage
    // is a fact) but is not billed against this period's allowance or
    // credits: it belongs to another period's entitlement, or to none.
    // periodEnd is exclusive: an event exactly at periodEnd is next period's.
    if (event.getOccurredAt().isBefore(ent.getPeriodStart())
        || !event.getOccurredAt().isBefore(ent.getPeriodEnd())) {
      return;
    }

    BigDecimal periodUsage = periodToDateUsage(event);
    BigDecimal alreadyOver = periodUsage.subtract(ent.getIncludedUnits());
    if (alreadyOver.compareTo(BigDecimal.ZERO) <= 0) {
      return; // Still inside the included allowance.
    }
    // Only the part of *this* event that sits above the allowance is charged.
    BigDecimal overageUnits = event.getValue().min(alreadyOver.max(BigDecimal.ZERO));
    if (overageUnits.compareTo(BigDecimal.ZERO) <= 0) {
      return;
    }
    BigDecimal charge = overageUnits.multiply(ent.getOveragePricePerUnit());

    if (ent.getCreditBalance().compareTo(charge) >= 0) {
      BigDecimal newBalance = ent.getCreditBalance().subtract(charge);
      ent.setCreditBalance(newBalance);
      entitlementRepository.save(ent);
      ledgerRepository.save(
          new CreditLedgerEntry(
              event.getSubject(),
              event.getType(),
              charge.negate(),
              newBalance,
              CreditLedgerEntry.EntryType.DEBIT,
              event.getTransactionId()));
      metrics.creditDebited();
    } else {
      ledgerRepository.save(
          new CreditLedgerEntry(
              event.getSubject(),
              event.getType(),
              BigDecimal.ZERO,
              ent.getCreditBalance(),
              CreditLedgerEntry.EntryType.OVERAGE_EXCEEDED,
              event.getTransactionId()));
      metrics.overageExceeded();
    }
  }

  /** Sum of daily aggregates for this subject + metric in the current period. */
  private BigDecimal periodToDateUsage(UsageEvent event) {
    Instant periodStart = event.getOccurredAt().truncatedTo(ChronoUnit.DAYS);
    return aggregatedUsageRepository
        .findBySubjectAndMetricNameAndWindowTypeAndWindowStartBetweenOrderByWindowStartAsc(
            event.getSubject(),
            event.getType(),
            com.meterflow.model.AggregatedUsage.WindowType.DAILY,
            periodStart,
            event.getOccurredAt())
        .stream()
        .map(u -> u.getSumValue() == null ? BigDecimal.ZERO : u.getSumValue())
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  @Transactional
  public Entitlement topUp(String subject, String metricName, BigDecimal amount) {
    if (amount == null || amount.signum() <= 0) {
      // A negative top-up would silently drain credits; a zero
      // top-up is a no-op that would still write a ledger row.
      throw new IllegalArgumentException("top-up amount must be positive");
    }
    Entitlement ent =
        entitlementRepository
            .findBySubjectAndMetricName(subject, metricName)
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        "No entitlement for subject=" + subject + " metric=" + metricName));
    BigDecimal newBalance = ent.getCreditBalance().add(amount);
    ent.setCreditBalance(newBalance);
    entitlementRepository.save(ent);
    ledgerRepository.save(
        new CreditLedgerEntry(
            subject, metricName, amount, newBalance, CreditLedgerEntry.EntryType.TOP_UP, null));
    return ent;
  }

  public List<Entitlement> entitlementsFor(String subject) {
    return entitlementRepository.findBySubject(subject);
  }

  public List<CreditLedgerEntry> ledgerFor(String subject) {
    return ledgerRepository.findBySubjectOrderByCreatedAtDesc(subject);
  }

  /** Bounded ledger read (newest first); the controller caps the limit. */
  public List<CreditLedgerEntry> ledgerFor(String subject, int limit) {
    return ledgerRepository.findBySubjectOrderByCreatedAtDesc(
        subject, org.springframework.data.domain.PageRequest.of(0, limit));
  }
}
