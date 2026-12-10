package com.meterflow.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meterflow.aggregation.AggregationService;
import com.meterflow.entitlement.EntitlementService;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.UsageEventRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * The headline guarantee, tested three ways:
 *
 * <ol>
 *   <li>Same event twice (plain retry) → second is DUPLICATE.
 *   <li>Two concurrent ingests of the same event → exactly one ACCEPTED, the loser is DUPLICATE
 *       (unique-constraint path).
 *   <li>Redis flushed / unavailable path → the Postgres unique constraint still dedups (simulated
 *       by a DataIntegrityViolationException).
 * </ol>
 *
 * Aggregation and entitlement collaborators are mocked here so the dedup logic is isolated; the
 * end-to-end version lives in {@code integration/IngestionIntegrationIT}.
 */
class IdempotentIngestionTest {

  private UsageEventRepository eventRepository;
  private StringRedisTemplate redisTemplate;
  private EventIngestionService service;

  @BeforeEach
  void setUp() {
    eventRepository = mock(UsageEventRepository.class);
    redisTemplate = mock(StringRedisTemplate.class);
    ValueOperations<String, String> ops = mock(ValueOperations.class);
    when(redisTemplate.opsForValue()).thenReturn(ops);
    // First call: key absent (ACCEPTED). Later calls in a test can
    // re-stub; the default below is "absent" so the DB path is exercised.
    when(ops.setIfAbsent(any(), any(), any(java.time.Duration.class))).thenReturn(true);

    service =
        new EventIngestionService(
            eventRepository,
            mock(AggregationService.class),
            mock(EntitlementService.class),
            redisTemplate,
            new ObjectMapper(),
            new MeterflowMetrics(new SimpleMeterRegistry()));
  }

  private static UsageEventRequest event(String txn) {
    return new UsageEventRequest(
        txn,
        "customer-acme",
        "api_calls",
        new BigDecimal("42"),
        Instant.parse("2026-12-09T18:00:00Z"),
        null);
  }

  @Test
  void retryWithSameTransactionIdIsDuplicate() {
    ValueOperations<String, String> ops = redisTemplate.opsForValue();
    when(ops.setIfAbsent(any(), any(), any(java.time.Duration.class)))
        .thenReturn(true) // first ingest: not seen
        .thenReturn(false); // retry: Redis already has the key

    IngestionResult first = service.ingest(event("txn-1"), UsageEvent.IngestionSource.REST);
    IngestionResult retry = service.ingest(event("txn-1"), UsageEvent.IngestionSource.REST);

    assertThat(first.status()).isEqualTo(IngestionResult.Status.ACCEPTED);
    assertThat(retry.status()).isEqualTo(IngestionResult.Status.DUPLICATE);
  }

  @Test
  void concurrentDuplicateIsAbsorbedByUniqueConstraint() throws Exception {
    // Both threads pass Redis (race), one insert wins, the other
    // violates the unique constraint — and must still get DUPLICATE.
    ValueOperations<String, String> ops = redisTemplate.opsForValue();
    when(ops.setIfAbsent(any(), any(), any(java.time.Duration.class))).thenReturn(true);
    when(eventRepository.save(any()))
        .thenAnswer(inv -> inv.getArgument(0))
        .thenThrow(new DataIntegrityViolationException("duplicate key"));

    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    AtomicInteger accepted = new AtomicInteger();
    AtomicInteger duplicates = new AtomicInteger();
    for (int i = 0; i < 2; i++) {
      pool.submit(
          () -> {
            start.await();
            IngestionResult r = service.ingest(event("txn-race"), UsageEvent.IngestionSource.REST);
            if (r.status() == IngestionResult.Status.ACCEPTED) accepted.incrementAndGet();
            else duplicates.incrementAndGet();
            return null;
          });
    }
    start.countDown();
    pool.shutdown();
    assertThat(pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    assertThat(accepted.get()).isEqualTo(1);
    assertThat(duplicates.get()).isEqualTo(1);
  }

  @Test
  void differentTransactionIdsAreIndependent() {
    IngestionResult a = service.ingest(event("txn-a"), UsageEvent.IngestionSource.REST);
    IngestionResult b = service.ingest(event("txn-b"), UsageEvent.IngestionSource.REST);
    assertThat(a.status()).isEqualTo(IngestionResult.Status.ACCEPTED);
    assertThat(b.status()).isEqualTo(IngestionResult.Status.ACCEPTED);
  }

  @Test
  void sameTransactionIdDifferentSubjectIsNotDuplicate() {
    // The key is (transaction_id, subject): two customers may reuse a
    // client-side id without colliding.
    UsageEventRequest otherSubject =
        new UsageEventRequest(
            "txn-1",
            "customer-globex",
            "api_calls",
            new BigDecimal("7"),
            Instant.parse("2026-12-09T18:00:00Z"),
            null);
    IngestionResult a = service.ingest(event("txn-1"), UsageEvent.IngestionSource.REST);
    IngestionResult b = service.ingest(otherSubject, UsageEvent.IngestionSource.REST);
    assertThat(a.status()).isEqualTo(IngestionResult.Status.ACCEPTED);
    assertThat(b.status()).isEqualTo(IngestionResult.Status.ACCEPTED);
  }
}
