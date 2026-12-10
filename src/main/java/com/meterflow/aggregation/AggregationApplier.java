package com.meterflow.aggregation;

import com.meterflow.entitlement.EntitlementService;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.AggregationProcessed;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.AggregationProcessedRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies aggregation + entitlement for one event, exactly once, in the async path (ADR-0011).
 *
 * <p>The dedup marker ({@code aggregation_processed}, PK on {@code transaction_id}) is checked,
 * then aggregation and entitlement run, then the marker is saved — all in one transaction, so a
 * crash or redelivery cannot half-apply an event. A redelivery finds the marker and is a no-op.
 *
 * <p>Concurrency note: same-subject events serialize on one Kafka partition (the topic is keyed by
 * subject), so two worker threads cannot apply the same transaction concurrently in normal
 * operation. Across a rebalance it is still possible; then the marker insert conflicts ({@link
 * DataIntegrityViolationException}) and the transaction rolls back — including the upserts it just
 * made — so nothing is half-applied. If the conflict surfaces at save time it is reported as
 * DUPLICATE below; if it surfaces at commit time the record goes to the DLQ for manual replay.
 * Either way the event is never double-counted, which is the property that matters.
 */
@Service
public class AggregationApplier {

  public enum Outcome {
    APPLIED,
    DUPLICATE
  }

  private final AggregationService aggregationService;
  private final EntitlementService entitlementService;
  private final AggregationProcessedRepository processedRepository;
  private final MeterflowMetrics metrics;

  public AggregationApplier(
      AggregationService aggregationService,
      EntitlementService entitlementService,
      AggregationProcessedRepository processedRepository,
      MeterflowMetrics metrics) {
    this.aggregationService = aggregationService;
    this.entitlementService = entitlementService;
    this.processedRepository = processedRepository;
    this.metrics = metrics;
  }

  @Transactional
  public Outcome applyOnce(UsageEvent event) {
    if (processedRepository.existsById(event.getTransactionId())) {
      metrics.aggregationDuplicate();
      return Outcome.DUPLICATE;
    }
    try {
      aggregationService.apply(event);
      entitlementService.applyUsage(event);
      processedRepository.save(
          new AggregationProcessed(event.getTransactionId(), event.getSubject()));
    } catch (DataIntegrityViolationException e) {
      // Lost a rebalance race on the marker: the other worker
      // applied this transaction; this transaction rolls back
      // (nothing half-applied) and the event counts as duplicate.
      metrics.aggregationDuplicate();
      return Outcome.DUPLICATE;
    }
    metrics.aggregationApplied();
    return Outcome.APPLIED;
  }
}
