package com.meterflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * A named, typed meter: how raw event values roll up into billable usage.
 *
 * <p>Examples: {@code api_calls} rolls up with SUM, {@code active_seats} with MAX (a gauge — the
 * peak seats in the window is what is billed), {@code tokens_used} with SUM. The aggregation type
 * lives here, not in code, so a new meter does not need a deploy.
 */
@Entity
@Table(
    name = "billable_metrics",
    uniqueConstraints =
        @UniqueConstraint(
            name = "uq_billable_metrics_name",
            columnNames = {"name"}))
public class BillableMetric {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = 128)
  private String name;

  @Column(length = 512)
  private String description;

  @Column(name = "aggregation_type", nullable = false, length = 16)
  @Enumerated(EnumType.STRING)
  private AggregationType aggregationType = AggregationType.SUM;

  /** Unit shown on invoices / dashboards, e.g. "calls", "tokens", "seats". */
  @Column(length = 64)
  private String unit;

  @Column(nullable = false)
  private boolean active = true;

  protected BillableMetric() {}

  public BillableMetric(String name, AggregationType aggregationType, String unit) {
    this.name = name;
    this.aggregationType = aggregationType;
    this.unit = unit;
  }

  public enum AggregationType {
    SUM,
    COUNT,
    MAX
  }

  public Long getId() {
    return id;
  }

  public String getName() {
    return name;
  }

  public AggregationType getAggregationType() {
    return aggregationType;
  }

  public String getUnit() {
    return unit;
  }

  public boolean isActive() {
    return active;
  }

  public String getDescription() {
    return description;
  }

  public void setDescription(String description) {
    this.description = description;
  }

  public void setActive(boolean active) {
    this.active = active;
  }
}
