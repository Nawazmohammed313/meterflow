package com.meterflow.ingestion;

import com.meterflow.config.KafkaConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Kafka ingestion: consumes {@code usage-events} and hands each record to the same {@link
 * EventIngestionService} the REST controller uses, so validation, dedup, aggregation and credit
 * handling are identical.
 *
 * <p>Acknowledgement happens only after {@code ingest} returns, so a crash mid-processing
 * re-delivers the record — and the {@code transaction_id} dedup makes that re-delivery harmless. A
 * record that throws (for example a transient database failure) is published to the dead-letter
 * topic {@code usage-events-dlq} and then acked, so one bad record can never stall the partition;
 * replay is a deliberate, audited operation (see {@code docs/runbooks/dlq-replay.md}), not an
 * automatic retry loop.
 */
@Component
public class KafkaEventConsumer {

  private static final Logger log = LoggerFactory.getLogger(KafkaEventConsumer.class);

  private final EventIngestionService ingestionService;
  private final DeadLetterPublisher deadLetterPublisher;

  public KafkaEventConsumer(
      EventIngestionService ingestionService, DeadLetterPublisher deadLetterPublisher) {
    this.ingestionService = ingestionService;
    this.deadLetterPublisher = deadLetterPublisher;
  }

  @KafkaListener(
      topics = KafkaConfig.USAGE_EVENTS_TOPIC,
      groupId = "meterflow-ingestion",
      containerFactory = "kafkaListenerContainerFactory")
  public void onEvent(UsageEventRequest request, Acknowledgment ack) {
    try {
      IngestionResult result = ingestionService.ingestFromKafka(request);
      log.debug(
          "Kafka event {} for {} -> {}",
          request.transactionId(),
          request.subject(),
          result.status());
    } catch (Exception e) {
      deadLetterPublisher.publish(request, e.getMessage());
    } finally {
      ack.acknowledge();
    }
  }
}
