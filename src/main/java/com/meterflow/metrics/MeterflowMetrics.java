package com.meterflow.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

/**
 * Micrometer meters scraped by Prometheus (see grafana/meterflow-dashboard.json).
 *
 * <p>Counters are deliberately coarse-grained and tagged by outcome, so a dashboard can show ingest
 * rate, duplicate rate, and rate-limit hits without a cardinality explosion (never tag by subject
 * or transaction_id).
 */
@Component
public class MeterflowMetrics {

  private final Counter eventsAccepted;
  private final Counter eventsDuplicate;
  private final Counter eventsRejected;
  private final Counter rateLimited;
  private final Counter creditDebits;
  private final Counter overageExceeded;
  private final Counter dlqRecorded;
  private final Counter dlqReplayed;
  private final Counter cacheHits;
  private final Counter cacheMisses;
  private final Counter aggregationApplied;
  private final Counter aggregationDuplicate;
  private final Counter aggregationPublishFailed;
  private final Timer ingestionTimer;
  private final Timer aggregationTimer;

  public MeterflowMetrics(MeterRegistry registry) {
    this.eventsAccepted =
        Counter.builder("meterflow.events.ingested")
            .description("Usage events accepted (not duplicates)")
            .tag("outcome", "accepted")
            .register(registry);
    this.eventsDuplicate =
        Counter.builder("meterflow.events.ingested")
            .description("Duplicate usage events absorbed by idempotency")
            .tag("outcome", "duplicate")
            .register(registry);
    this.eventsRejected =
        Counter.builder("meterflow.events.ingested")
            .description("Usage events rejected by validation")
            .tag("outcome", "rejected")
            .register(registry);
    this.rateLimited =
        Counter.builder("meterflow.events.rate_limited")
            .description("Ingest requests rejected by the Redis token bucket")
            .register(registry);
    this.creditDebits =
        Counter.builder("meterflow.credits.debited")
            .description("Prepaid credit debits applied")
            .register(registry);
    this.dlqRecorded =
        Counter.builder("meterflow.dlq.recorded")
            .description("Events routed to the durable DLQ")
            .register(registry);
    this.dlqReplayed =
        Counter.builder("meterflow.dlq.replayed")
            .description("DLQ events republished by an operator replay")
            .register(registry);
    this.cacheHits =
        Counter.builder("meterflow.cache")
            .description("Read-cache hits and misses (tag: outcome)")
            .tag("outcome", "hit")
            .register(registry);
    this.cacheMisses =
        Counter.builder("meterflow.cache")
            .description("Read-cache hits and misses (tag: outcome)")
            .tag("outcome", "miss")
            .register(registry);
    this.overageExceeded =
        Counter.builder("meterflow.credits.overage_exceeded")
            .description("Usage that arrived after prepaid credits ran out")
            .register(registry);
    // Async aggregation (ADR-0011). Worker lag is the gap between
    // meterflow.events.ingested and meterflow.aggregation.async
    // (applied): alert on it growing, not on its absolute value.
    this.aggregationApplied =
        Counter.builder("meterflow.aggregation.async")
            .description("Events aggregated by the async worker")
            .tag("outcome", "applied")
            .register(registry);
    this.aggregationDuplicate =
        Counter.builder("meterflow.aggregation.async")
            .description("Worker redeliveries absorbed by the dedup marker")
            .tag("outcome", "duplicate")
            .register(registry);
    this.aggregationPublishFailed =
        Counter.builder("meterflow.aggregation.publish_failed")
            .description("After-commit publishes to usage-events that failed (async mode)")
            .register(registry);
    this.ingestionTimer =
        Timer.builder("meterflow.ingestion.latency")
            .description("Time to ingest one event, end to end")
            .register(registry);
    this.aggregationTimer =
        Timer.builder("meterflow.aggregation.latency")
            .description("Time to update windowed aggregates for one event")
            .register(registry);
  }

  public void accepted() {
    eventsAccepted.increment();
  }

  public void aggregationApplied() {
    aggregationApplied.increment();
  }

  public void aggregationDuplicate() {
    aggregationDuplicate.increment();
  }

  public void aggregationPublishFailed() {
    aggregationPublishFailed.increment();
  }

  public void duplicate() {
    eventsDuplicate.increment();
  }

  public void rejected() {
    eventsRejected.increment();
  }

  public void rateLimited() {
    rateLimited.increment();
  }

  public void creditDebited() {
    creditDebits.increment();
  }

  public void overageExceeded() {
    overageExceeded.increment();
  }

  public void dlqRecorded() {
    dlqRecorded.increment();
  }

  public void dlqReplayed() {
    dlqReplayed.increment();
  }

  public void cacheHit() {
    cacheHits.increment();
  }

  public void cacheMiss() {
    cacheMisses.increment();
  }

  public Timer.Sample ingestionSample() {
    return Timer.start();
  }

  public Timer.Sample aggregationSample() {
    return Timer.start();
  }

  public void stopIngestion(Timer.Sample sample) {
    sample.stop(ingestionTimer);
  }

  public void stopAggregation(Timer.Sample sample) {
    sample.stop(aggregationTimer);
  }
}
