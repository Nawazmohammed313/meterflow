package com.meterflow.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.meterflow.ingestion.EventIngestionService;
import com.meterflow.ingestion.IngestionResult;
import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.UsageEvent;
import com.meterflow.ratelimit.RateLimitService;
import com.meterflow.security.ApiKeyService;
import com.meterflow.security.TenantAuthorization;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** Batch edges: one bad event must not lose the rest of the batch. */
class EventIngestionControllerBatchTest {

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
  void oneBadEventBecomesFailedResultNotBatchFailure() {
    EventIngestionService ingestion = mock(EventIngestionService.class);
    RateLimitService rateLimit = mock(RateLimitService.class);
    when(rateLimit.tryAcquire(anyString())).thenReturn(true);
    UsageEventRequest good = event("txn-good");
    UsageEventRequest bad = event("txn-bad");
    when(ingestion.ingest(good, UsageEvent.IngestionSource.REST))
        .thenReturn(IngestionResult.accepted("txn-good", "customer-acme", "api_calls"));
    when(ingestion.ingest(bad, UsageEvent.IngestionSource.REST))
        .thenThrow(new IllegalArgumentException("value must be >= 0"));

    EventIngestionController controller =
        new EventIngestionController(
            ingestion,
            rateLimit,
            new MeterflowMetrics(new SimpleMeterRegistry()),
            mock(ApiKeyService.class),
            new TenantAuthorization());
    ResponseEntity<?> response = controller.ingestBatch(List.of(good, bad), null);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    @SuppressWarnings("unchecked")
    List<IngestionResult> body = (List<IngestionResult>) response.getBody();
    assertThat(body).hasSize(2);
    assertThat(body.get(0).status()).isEqualTo(IngestionResult.Status.ACCEPTED);
    assertThat(body.get(1).status()).isEqualTo(IngestionResult.Status.FAILED);
    assertThat(body.get(1).transactionId()).isEqualTo("txn-bad");
  }

  @Test
  void batchOver100IsRejectedWhole() {
    EventIngestionService ingestion = mock(EventIngestionService.class);
    RateLimitService rateLimit = mock(RateLimitService.class);
    when(rateLimit.tryAcquire(anyString())).thenReturn(true);
    List<UsageEventRequest> tooMany =
        IntStream.range(0, 101).mapToObj(i -> event("txn-" + i)).toList();
    EventIngestionController controller =
        new EventIngestionController(
            ingestion,
            rateLimit,
            new MeterflowMetrics(new SimpleMeterRegistry()),
            mock(ApiKeyService.class),
            new TenantAuthorization());
    ResponseEntity<?> response = controller.ingestBatch(tooMany, null);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void batchOfExactly100IsAccepted() {
    EventIngestionService ingestion = mock(EventIngestionService.class);
    RateLimitService rateLimit = mock(RateLimitService.class);
    when(rateLimit.tryAcquire(anyString())).thenReturn(true);
    when(ingestion.ingest(any(), any()))
        .thenAnswer(
            inv ->
                IngestionResult.accepted(
                    ((UsageEventRequest) inv.getArgument(0)).transactionId(),
                    "customer-acme",
                    "api_calls"));
    List<UsageEventRequest> hundred =
        IntStream.range(0, 100).mapToObj(i -> event("txn-" + i)).toList();
    EventIngestionController controller =
        new EventIngestionController(
            ingestion,
            rateLimit,
            new MeterflowMetrics(new SimpleMeterRegistry()),
            mock(ApiKeyService.class),
            new TenantAuthorization());
    ResponseEntity<?> response = controller.ingestBatch(hundred, null);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    @SuppressWarnings("unchecked")
    List<IngestionResult> body = (List<IngestionResult>) response.getBody();
    assertThat(body).hasSize(100);
  }
}
