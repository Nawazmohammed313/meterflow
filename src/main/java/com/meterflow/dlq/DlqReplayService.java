package com.meterflow.dlq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meterflow.config.KafkaConfig;
import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.DlqEvent;
import com.meterflow.repository.DlqEventRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DLQ replay (ADR-0012, reliability; runbook {@code docs/runbooks/dlq-replay.md}).
 *
 * <p>Replay is a deliberate, audited operator action, never automatic: an automatic retry loop on a
 * poison event would either spin forever or silently drop the event after N attempts. Replaying
 * re-publishes the <em>original</em> payload with the <em>original</em> {@code transaction_id} to
 * {@code usage-events}, so the consumer's idempotency check makes a replay after a partial apply a
 * no-op instead of a double count. The row is marked REPLAYED only after the send is accepted; if
 * the send fails the row stays PENDING with its original error, and the operator retries after
 * fixing the cause.
 */
@Service
public class DlqReplayService {

  private static final Logger log = LoggerFactory.getLogger(DlqReplayService.class);

  private final DlqEventRepository repository;
  private final KafkaTemplate<String, UsageEventRequest> kafkaTemplate;
  private final ObjectMapper mapper;
  private final MeterflowMetrics metrics;

  public DlqReplayService(
      DlqEventRepository repository,
      KafkaTemplate<String, UsageEventRequest> kafkaTemplate,
      ObjectMapper mapper,
      MeterflowMetrics metrics) {
    this.repository = repository;
    this.kafkaTemplate = kafkaTemplate;
    this.mapper = mapper;
    this.metrics = metrics;
  }

  public List<DlqEvent> pending(int limit) {
    return repository.findByStatusOrderByCreatedAtAsc(
        "PENDING", PageRequest.of(0, Math.max(1, Math.min(limit, 100))));
  }

  public List<DlqEvent> recent(int limit) {
    return repository.findAllByOrderByCreatedAtDesc(
        PageRequest.of(0, Math.max(1, Math.min(limit, 100))));
  }

  public long pendingCount() {
    return repository.countByStatus("PENDING");
  }

  @Transactional
  public DlqEvent replay(long id) {
    DlqEvent event =
        repository
            .findById(id)
            .orElseThrow(() -> new IllegalArgumentException("unknown dlq event: " + id));
    if ("REPLAYED".equals(event.getStatus())) {
      throw new IllegalStateException(
          "dlq event " + id + " was already replayed at " + event.getReplayedAt());
    }
    try {
      UsageEventRequest request = mapper.readValue(event.getPayloadJson(), UsageEventRequest.class);
      kafkaTemplate.send(KafkaConfig.USAGE_EVENTS_TOPIC, request.subject(), request);
    } catch (Exception e) {
      throw new IllegalStateException("failed to republish dlq event " + id, e);
    }
    event.markReplayed();
    DlqEvent saved = repository.save(event);
    metrics.dlqReplayed();
    log.info(
        "Replayed dlq event {} (transaction_id={}) to {}",
        id,
        event.getTransactionId(),
        KafkaConfig.USAGE_EVENTS_TOPIC);
    return saved;
  }
}
