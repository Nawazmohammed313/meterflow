package com.meterflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * What a subject is allowed to consume in a period, and at what overage price.
 *
 * <p>Example: {@code customer-acme} is entitled to 1,000,000 {@code api_calls} per month included,
 * then $0.001 per extra call. The entitlement is the policy; the {@link CreditLedgerEntry} is the
 * money movement. Keeping them separate means a price change never rewrites history.
 */
@Entity
@Table(
    name = "entitlements",
    uniqueConstraints =
        @UniqueConstraint(
            name = "uq_entitlements_subject_metric",
            columnNames = {"subject", "metric_name"}),
    indexes = @Index(name = "idx_entitlements_subject", columnList = "subject"))
public class Entitlement {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = 128)
  private String subject;

  @Column(name = "metric_name", nullable = false, length = 128)
  private String metricName;

  /** Units included in the current period, before overage applies. */
  @Column(name = "included_units", nullable = false, precision = 19, scale = 4)
  private BigDecimal includedUnits = BigDecimal.ZERO;

  /** Price per unit over the included allowance, in the account currency. */
  @Column(name = "overage_price_per_unit", precision = 19, scale = 6)
  private BigDecimal overagePricePerUnit;

  /** Prepaid credit balance available to spend on overage. */
  @Column(name = "credit_balance", nullable = false, precision = 19, scale = 4)
  private BigDecimal creditBalance = BigDecimal.ZERO;

  @Column(name = "period_start", nullable = false)
  private Instant periodStart;

  @Column(name = "period_end", nullable = false)
  private Instant periodEnd;

  protected Entitlement() {}

  public Entitlement(
      String subject,
      String metricName,
      BigDecimal includedUnits,
      BigDecimal overagePricePerUnit,
      Instant periodStart,
      Instant periodEnd) {
    this.subject = subject;
    this.metricName = metricName;
    this.includedUnits = includedUnits;
    this.overagePricePerUnit = overagePricePerUnit;
    this.periodStart = periodStart;
    this.periodEnd = periodEnd;
  }

  public Long getId() {
    return id;
  }

  public String getSubject() {
    return subject;
  }

  public String getMetricName() {
    return metricName;
  }

  public BigDecimal getIncludedUnits() {
    return includedUnits;
  }

  public BigDecimal getOveragePricePerUnit() {
    return overagePricePerUnit;
  }

  public BigDecimal getCreditBalance() {
    return creditBalance;
  }

  public void setCreditBalance(BigDecimal creditBalance) {
    this.creditBalance = creditBalance;
  }

  public Instant getPeriodStart() {
    return periodStart;
  }

  public Instant getPeriodEnd() {
    return periodEnd;
  }
}
