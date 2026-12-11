package com.meterflow.aggregation;

import com.meterflow.config.KafkaConfig;
import com.meterflow.ingestion.DeadLetterPublisher;
import com.meterflow.ingestion.EventValidator;
import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.model.UsageEvent;
import com.meterflow.stream.EdgeEventEnvelope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/**
 * Async aggregation worker (ADR-0011). Only active when {@code meterflow.aggregation.mode=async}.
 *
 * <p>Consumes {@code usage-events} in its own group ({@code meterflow-aggregation}) and its own
 * listener container factory — a separate thread pool from the ingest consumer, which is the
 * bulkhead between ingest and aggregation. Each record is validated (defence in depth: the ingest
 * path already validated it), then handed to {@link AggregationApplier}, which applies aggregation
 * + entitlement exactly once via the {@code aggregation_processed} marker.
 *
 * <p>Acknowledgement happens only after the apply returns, so a crash mid-processing re-delivers —
 * and the marker absorbs the duplicate. A record that throws (for example a transient database
 * failure) is published to the dead-letter topic and then acked, so one bad record can never stall
 * the partition; replay is a deliberate, audited operation (see {@code
 * docs/runbooks/dlq-replay.md}).
 */
@Component
@ConditionalOnProperty(name = "meterflow.aggregation.mode", havingValue = "async")
public class AggregationWorker {

  private static final Logger log = LoggerFactory.getLogger(AggregationWorker.class);

  private final AggregationApplier applier;
  private final DeadLetterPublisher deadLetterPublisher;

  public AggregationWorker(AggregationApplier applier, DeadLetterPublisher deadLetterPublisher) {
    this.applier = applier;
    this.deadLetterPublisher = deadLetterPublisher;
  }

  @KafkaListener(
      topics = KafkaConfig.USAGE_EVENTS_TOPIC,
      groupId = KafkaConfig.AGGREGATION_GROUP_ID,
      containerFactory = "aggregationKafkaListenerContainerFactory")
  public void onEvent(
      UsageEventRequest request,
      @Header(name = EdgeEventEnvelope.INGESTED_AT_HEADER, required = false)
          String ingestedAtHeader,
      Acknowledgment ack) {
    try {
      EventValidator.validate(request);
      UsageEvent event =
          new UsageEvent(
              request.transactionId(),
              request.subject(),
              request.type(),
              request.value(),
              request.occurredAtInstant(),
              UsageEvent.IngestionSource.KAFKA);
      // Restore the edge stamp the ingest path wrote into the record
      // header (ADR-0017): the worker's slow-path copy must carry the
      // same ingested_at as the fast-path copy, or the two cannot be
      // reconciled. Absent or malformed header (records published by
      // anything other than this service's ingest path): fall back to
      // now — the event is still aggregated; only its stamp is weaker.
      EdgeEventEnvelope.parseHeader(ingestedAtHeader).ifPresent(event::setIngestedAt);
      AggregationApplier.Outcome outcome = applier.applyOnce(event);
      log.debug(
          "Aggregation worker {} for {} -> {}",
          request.transactionId(),
          request.subject(),
          outcome);
    } catch (Exception e) {
      deadLetterPublisher.publish(request, e.getMessage());
    } finally {
      ack.acknowledge();
    }
  }
}
