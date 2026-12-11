package com.meterflow.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meterflow.aggregation.AggregationService;
import com.meterflow.config.KafkaConfig;
import com.meterflow.entitlement.EntitlementService;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.UsageEventRepository;
import com.meterflow.stream.EdgeEventEnvelope;
import com.meterflow.stream.FastPathWindowStore;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The single ingestion path used by both REST and Kafka — the edge of the durable path.
 *
 * <p>Flow per event, inside one transaction:
 *
 * <ol>
 *   <li>Edge stamp: {@code ingested_at} is captured once, before validation, before the fast path
 *       and the slow path split (see {@link EdgeEventEnvelope}). Both paths carry the same stamp,
 *       which is what makes them reconcilable.
 *   <li>Fast-path dedup: Redis {@code SETNX} on {@code idem:{subject}:{transaction_id}}. A hit
 *       returns DUPLICATE without touching Postgres.
 *   <li>Persist the raw event. The {@code (transaction_id, subject)} unique constraint is the real
 *       guarantee: if two concurrent requests race past Redis, exactly one insert succeeds and the
 *       other gets a {@link DataIntegrityViolationException}, which we translate to DUPLICATE —
 *       never an error to the caller.
 *   <li>Feed the in-memory fast path (30-second tumbling windows) with the persisted event — the
 *       near-real-time view. The fast path is never the record: it is evicted, never persisted.
 *   <li>Update 5-minute + hourly + daily aggregates incrementally (slow path), or, in async mode,
 *       publish the envelope to {@code usage-events} after commit for the worker.
 *   <li>Apply the entitlement / prepaid-credit check for the event.
 * </ol>
 *
 * <p>Redis is a cache, not the source of truth: if it is flushed, step 3 still dedups correctly
 * (just slower). If the process crashes after step 3 but before the Redis write, the next retry
 * hits step 3 and is still a DUPLICATE. That ordering — Postgres first, Redis second — is what
 * makes retry-after-crash safe. See ADR-0002.
 *
 * <p>Aggregation mode (ADR-0011): in {@code sync} mode (default) steps 5–6 run inline in this
 * transaction. In {@code async} mode they do not — the event is published to {@code usage-events}
 * after this transaction commits, and the aggregation worker applies them. The publish-after-commit
 * ordering and its residual gap are documented in ADR-0011; the sync behaviour is unchanged.
 */
@Service
public class EventIngestionService {

  private static final Logger log = LoggerFactory.getLogger(EventIngestionService.class);
  private static final String IDEMPOTENCY_KEY_PREFIX = "idem:";
  private static final Duration IDEMPOTENCY_TTL = Duration.ofDays(7);

  private final UsageEventRepository eventRepository;
  private final AggregationService aggregationService;
  private final EntitlementService entitlementService;
  private final StringRedisTemplate redisTemplate;
  private final ObjectMapper objectMapper;
  private final MeterflowMetrics metrics;
  private final KafkaTemplate<String, UsageEventRequest> kafkaTemplate;
  private final boolean asyncAggregation;
  /** In-memory fast path; null when constructed by hand in tests that do not need it. */
  private final FastPathWindowStore fastPath;

  public EventIngestionService(
      UsageEventRepository eventRepository,
      AggregationService aggregationService,
      EntitlementService entitlementService,
      StringRedisTemplate redisTemplate,
      ObjectMapper objectMapper,
      MeterflowMetrics metrics) {
    this(
        eventRepository,
        aggregationService,
        entitlementService,
        redisTemplate,
        objectMapper,
        metrics,
        null,
        "sync",
        null);
  }

  /**
   * Spring's constructor: adds the Kafka publisher, the aggregation mode, and the fast-path store.
   * Kept separate from the 6-arg constructor so existing unit tests (which build the service by
   * hand, without Kafka) keep compiling and keep testing the sync path.
   */
  @Autowired
  public EventIngestionService(
      UsageEventRepository eventRepository,
      AggregationService aggregationService,
      EntitlementService entitlementService,
      StringRedisTemplate redisTemplate,
      ObjectMapper objectMapper,
      MeterflowMetrics metrics,
      KafkaTemplate<String, UsageEventRequest> kafkaTemplate,
      @Value("${meterflow.aggregation.mode:sync}") String aggregationMode,
      FastPathWindowStore fastPath) {
    this.eventRepository = eventRepository;
    this.aggregationService = aggregationService;
    this.entitlementService = entitlementService;
    this.redisTemplate = redisTemplate;
    this.objectMapper = objectMapper;
    this.metrics = metrics;
    this.kafkaTemplate = kafkaTemplate;
    this.asyncAggregation = "async".equalsIgnoreCase(aggregationMode);
    this.fastPath = fastPath;
  }

  @Transactional
  public IngestionResult ingest(UsageEventRequest request, UsageEvent.IngestionSource source) {
    Timer.Sample sample = metrics.ingestionSample();
    try {
      // Edge stamp (ADR-0014/0017): captured once, before validation
      // and before the fast/slow paths split, so both copies of this
      // event carry the same ingested_at and can be reconciled.
      Instant ingestedAt = Instant.now();
      // Validate before touching Redis or Postgres: a malformed event
      // must never claim an idempotency key (a later, fixed retry
      // with the same transaction_id would then look like a duplicate).
      EventValidator.validate(request);
      String redisKey = idempotencyKey(request.subject(), request.transactionId());
      Boolean firstSeen;
      try {
        firstSeen = redisTemplate.opsForValue().setIfAbsent(redisKey, "1", IDEMPOTENCY_TTL);
      } catch (Exception e) {
        // Redis is a cache, not the source of truth: fall through
        // to the Postgres unique constraint instead of failing
        // an otherwise valid event (fail open, loudly logged).
        log.warn(
            "Redis dedup unavailable for {} — falling back to Postgres unique constraint",
            redisKey,
            e);
        firstSeen = null;
      }
      if (Boolean.FALSE.equals(firstSeen)) {
        metrics.duplicate();
        return IngestionResult.duplicate(
            request.transactionId(), request.subject(), request.type());
      }

      UsageEvent event =
          new UsageEvent(
              request.transactionId(),
              request.subject(),
              request.type(),
              request.value(),
              request.occurredAtInstant(),
              source);
      event.setIngestedAt(ingestedAt);
      event.setPropertiesJson(toJson(request.properties()));
      try {
        eventRepository.save(event);
      } catch (DataIntegrityViolationException e) {
        // Lost the race (or Redis was flushed): the unique constraint
        // says this transaction already exists. Not an error — a duplicate.
        metrics.duplicate();
        return IngestionResult.duplicate(
            request.transactionId(), request.subject(), request.type());
      }

      // Fast path (ADR-0015): fold the persisted event into the
      // in-memory 30-second windows. Only accepted events are fed —
      // a duplicate never reaches this line — and the feed happens
      // after the persist, so the fast path can never show an event
      // the durable record does not have.
      if (fastPath != null) {
        fastPath.add(event);
      }

      if (asyncAggregation) {
        // ADR-0011: aggregation + entitlement leave the ingest
        // path. The event is published after commit; the worker
        // applies it. Entitlement is not applied here because it
        // reads period-to-date aggregates, which do not exist yet.
        publishForAggregation(request, event);
      } else {
        aggregationService.apply(event);
        entitlementService.applyUsage(event);
      }
      metrics.accepted();
      return IngestionResult.accepted(request.transactionId(), request.subject(), request.type());
    } finally {
      metrics.stopIngestion(sample);
    }
  }

  /** Used by the Kafka consumer and by tests: same path, no HTTP involved. */
  public IngestionResult ingestFromKafka(UsageEventRequest request) {
    return ingest(request, UsageEvent.IngestionSource.KAFKA);
  }

  /**
   * Async mode (ADR-0011): hand the accepted event to the aggregation worker via {@code
   * usage-events}. Published only after this transaction commits, so the worker can never aggregate
   * an event whose raw row does not exist. Residual gap, stated plainly: if the process crashes
   * between commit and publish, the event is persisted but never aggregated — detectable by {@code
   * scripts/reconcile.sql} and counted in {@code meterflow.aggregation.publish_failed} on a failed
   * send. The fix is the transactional outbox (ADR-0011 follow-up).
   */
  private void publishForAggregation(UsageEventRequest request, UsageEvent event) {
    if (kafkaTemplate == null) {
      // Manually constructed without Kafka (unit tests): fall back
      // to the sync path so the event is still aggregated rather
      // than silently never aggregated.
      log.warn(
          "Async aggregation requested but no KafkaTemplate available — "
              + "applying aggregation synchronously for {}",
          request.transactionId());
      aggregationService.apply(event);
      entitlementService.applyUsage(event);
      return;
    }
    Runnable publish =
        () -> {
          try {
            // The edge stamp travels in a record header, not in the
            // value: the Kafka value stays the plain UsageEventRequest
            // (external producers are unaffected), and the worker
            // restores the stamp so its slow-path copy carries the
            // same ingested_at as the fast-path copy (ADR-0017).
            ProducerRecord<String, UsageEventRequest> record =
                new ProducerRecord<>(KafkaConfig.USAGE_EVENTS_TOPIC, request.subject(), request);
            record
                .headers()
                .add(
                    EdgeEventEnvelope.INGESTED_AT_HEADER,
                    event.getIngestedAt().toString().getBytes(StandardCharsets.UTF_8));
            kafkaTemplate.send(record);
          } catch (Exception e) {
            log.error(
                "Failed to publish {} for async aggregation after commit",
                request.transactionId(),
                e);
            metrics.aggregationPublishFailed();
          }
        };
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              publish.run();
            }
          });
    } else {
      // No transaction active (ingest is @Transactional, so this
      // should not happen): publish immediately rather than lose it.
      publish.run();
    }
  }

  public Optional<UsageEvent> findExisting(String transactionId, String subject) {
    return eventRepository.findByTransactionIdAndSubject(transactionId, subject);
  }

  private static String idempotencyKey(String subject, String transactionId) {
    return IDEMPOTENCY_KEY_PREFIX + subject + ":" + transactionId;
  }

  private String toJson(Object value) {
    if (value == null) {
      return null;
    }
    try {
      return objectMapper.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      return null;
    }
  }
}
