package com.meterflow.entitlement;

import com.meterflow.ledger.LedgerHashChain;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.CreditLedgerEntry;
import com.meterflow.model.Entitlement;
import com.meterflow.model.UsageEvent;
import com.meterflow.pricing.PricingService;
import com.meterflow.pricing.RatedUsage;
import com.meterflow.repository.AggregatedUsageRepository;
import com.meterflow.repository.CreditLedgerRepository;
import com.meterflow.repository.EntitlementRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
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
 * <p>Pricing (ADR-0016): the overage price comes from the pricing <em>stream</em> — the price in
 * force at the event's {@code occurred_at} — not from the price in force now. The entitlement's
 * stored price is the fallback when the stream holds no price for the metric. The charge itself is
 * computed in whole cents ({@code long}) and only then converted to the ledger's exact-decimal
 * dollars; no float is involved anywhere.
 *
 * <p>Ledger (ADR-0017): every row is hash-chained to the previous row for the same (subject,
 * metric) — see {@link LedgerHashChain}. A row is never updated or deleted; a correction is a new
 * reversing row, as in Stripe's Ledger.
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
  private final PricingService pricingService;

  public EntitlementService(
      EntitlementRepository entitlementRepository,
      CreditLedgerRepository ledgerRepository,
      AggregatedUsageRepository aggregatedUsageRepository,
      MeterflowMetrics metrics) {
    this(entitlementRepository, ledgerRepository, aggregatedUsageRepository, metrics,
        new PricingService());
  }

  /**
   * Spring's constructor: adds the pricing stream. Kept separate from the 4-arg constructor so
   * existing unit tests (which build the service by hand) keep compiling; the 4-arg form gets an
   * empty price stream and therefore always falls back to the entitlement's stored price.
   */
  @Autowired
  public EntitlementService(
      EntitlementRepository entitlementRepository,
      CreditLedgerRepository ledgerRepository,
      AggregatedUsageRepository aggregatedUsageRepository,
      MeterflowMetrics metrics,
      PricingService pricingService) {
    this.entitlementRepository = entitlementRepository;
    this.ledgerRepository = ledgerRepository;
    this.aggregatedUsageRepository = aggregatedUsageRepository;
    this.metrics = metrics;
    this.pricingService = pricingService;
  }

  @Transactional
  public void applyUsage(UsageEvent event) {
    Optional<Entitlement> entitlement =
        entitlementRepository.findBySubjectAndMetricName(event.getSubject(), event.getType());
    if (entitlement.isEmpty()) {
      return; // No entitlement: usage is unbilled.
    }
    Entitlement ent = entitlement.get();
    // No price anywhere — neither the pricing stream (at the event's
    // occurred_at) nor the entitlement's stored price: unbilled.
    if (ent.getOveragePricePerUnit() == null
        && pricingService
            .priceMilliCentsPerUnitAt(event.getType(), event.getOccurredAt())
            .isEmpty()) {
      return;
    }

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
    // Price from the stream, at the event's occurred_at — not "now".
    // A price change mid-period prices earlier events at the old price
    // and later events at the new one; a delayed event is rated at the
    // price that applied when the usage happened (ADR-0016). The stream
    // has no entry for this metric (or predates it): fall back to the
    // entitlement's stored price, exactly as before this change.
    BigDecimal charge = chargeFor(ent, event, overageUnits);

    if (ent.getCreditBalance().compareTo(charge) >= 0) {
      BigDecimal newBalance = ent.getCreditBalance().subtract(charge);
      ent.setCreditBalance(newBalance);
      entitlementRepository.save(ent);
      appendLedgerEntry(
          event.getSubject(),
          event.getType(),
          charge.negate(),
          newBalance,
          CreditLedgerEntry.EntryType.DEBIT,
          event.getTransactionId());
      metrics.creditDebited();
    } else {
      appendLedgerEntry(
          event.getSubject(),
          event.getType(),
          BigDecimal.ZERO,
          ent.getCreditBalance(),
          CreditLedgerEntry.EntryType.OVERAGE_EXCEEDED,
          event.getTransactionId());
      metrics.overageExceeded();
    }
  }

  /**
   * The charge for {@code overageUnits} of this event, in exact-decimal dollars. Rated in whole
   * cents ({@code long}) from the pricing stream when it holds a price in force at the event's
   * {@code occurred_at}; otherwise the entitlement's stored price, as before.
   */
  private BigDecimal chargeFor(Entitlement ent, UsageEvent event, BigDecimal overageUnits) {
    Optional<RatedUsage> rated =
        pricingService.rate(event.getType(), overageUnits, event.getOccurredAt());
    if (rated.isPresent()) {
      return BigDecimal.valueOf(rated.get().amountCents()).movePointLeft(2);
    }
    return overageUnits.multiply(ent.getOveragePricePerUnit());
  }

  /**
   * Append one ledger row, hash-chained to the previous row for the same (subject, metric)
   * (ADR-0017). The chain link is read inside this transaction; two concurrent writers for the
   * same ledger can fork the chain — verification reports the fork, it does not hide it.
   */
  private CreditLedgerEntry appendLedgerEntry(
      String subject,
      String metricName,
      BigDecimal amount,
      BigDecimal balanceAfter,
      CreditLedgerEntry.EntryType type,
      String referenceTransactionId) {
    String previousHash =
        ledgerRepository
            .findTopBySubjectAndMetricNameOrderByIdDesc(subject, metricName)
            .map(CreditLedgerEntry::getEntryHash)
            .filter(hash -> hash != null)
            .orElse(LedgerHashChain.GENESIS);
    CreditLedgerEntry entry =
        new CreditLedgerEntry(
            subject, metricName, amount, balanceAfter, type, referenceTransactionId);
    entry.setPreviousHash(previousHash);
    entry.setEntryHash(LedgerHashChain.hashEntry(entry));
    return ledgerRepository.save(entry);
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
    appendLedgerEntry(subject, metricName, amount, newBalance,
        CreditLedgerEntry.EntryType.TOP_UP, null);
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
