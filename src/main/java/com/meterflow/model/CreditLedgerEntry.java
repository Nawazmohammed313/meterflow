package com.meterflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Append-only ledger row for every prepaid-credit movement.
 *
 * <p>Debits are written in the same transaction as the aggregation update they pay for, so a credit
 * balance can always be reconciled: balance = sum of ledger entries. Rows are never updated or
 * deleted. An {@code OVERAGE_EXCEEDED} entry records usage that arrived after the credits ran out —
 * flagged, never silently dropped.
 */
@Entity
@Table(
    name = "credit_ledger",
    indexes = @Index(name = "idx_credit_ledger_subject_time", columnList = "subject, created_at"))
public class CreditLedgerEntry {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = 128)
  private String subject;

  @Column(name = "metric_name", nullable = false, length = 128)
  private String metricName;

  /** Negative for a debit, positive for a top-up / grant. */
  @Column(nullable = false, precision = 19, scale = 4)
  private BigDecimal amount;

  /** Balance after applying this entry. */
  @Column(name = "balance_after", nullable = false, precision = 19, scale = 4)
  private BigDecimal balanceAfter;

  @Column(nullable = false, length = 32)
  @Enumerated(EnumType.STRING)
  private EntryType type;

  /** The usage event (transaction_id) that caused this entry, if any. */
  @Column(name = "reference_transaction_id", length = 128)
  private String referenceTransactionId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  protected CreditLedgerEntry() {}

  public CreditLedgerEntry(
      String subject,
      String metricName,
      BigDecimal amount,
      BigDecimal balanceAfter,
      EntryType type,
      String referenceTransactionId) {
    this.subject = subject;
    this.metricName = metricName;
    this.amount = amount;
    this.balanceAfter = balanceAfter;
    this.type = type;
    this.referenceTransactionId = referenceTransactionId;
  }

  public enum EntryType {
    DEBIT,
    TOP_UP,
    OVERAGE_EXCEEDED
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

  public BigDecimal getAmount() {
    return amount;
  }

  public BigDecimal getBalanceAfter() {
    return balanceAfter;
  }

  public EntryType getType() {
    return type;
  }

  public String getReferenceTransactionId() {
    return referenceTransactionId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
