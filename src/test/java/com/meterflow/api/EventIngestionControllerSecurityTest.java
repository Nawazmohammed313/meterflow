package com.meterflow.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.meterflow.exception.GlobalExceptionHandler;
import com.meterflow.ingestion.EventIngestionService;
import com.meterflow.ingestion.IngestionResult;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.ratelimit.RateLimitService;
import com.meterflow.security.ApiKeyService;
import com.meterflow.security.Roles;
import com.meterflow.security.TenantAuthorization;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Abuse protection at the ingest edge: an exhausted rate-limit bucket is a 429 with Retry-After
 * (never a silent drop or a 500), a missing API key falls back to the JWT subject as the bucket, a
 * revoked key is 401 (see {@code AuthSecurityTest} for the full matrix), and an oversized batch is
 * rejected before any event is processed.
 *
 * <p>Standalone MockMvc: no filter chain runs here, so the test sets the SecurityContext the way
 * the resource server would (a JWT for demo-owner on demo-tenant) and stubs the API-key service.
 * The {@code @PreAuthorize} expressions are covered by {@code AuthSecurityTest}, which runs the
 * real chain.
 */
class EventIngestionControllerSecurityTest {

  private static final String EVENT_JSON =
      """
      {"transaction_id":"txn-1","subject":"customer-acme","type":"api_calls",\
      "value":42,"occurred_at":"2026-12-09T18:23:45Z"}""";

  private ApiKeyService apiKeyService;

  @BeforeEach
  void setUp() {
    // The token the resource server would have built from the JWT.
    Jwt jwt =
        Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .issuedAt(Instant.now().minusSeconds(60))
            .expiresAt(Instant.now().plusSeconds(900))
            .subject("demo-owner")
            .claim("tenant_id", "demo-tenant")
            .claim("roles", List.of("OWNER"))
            .claim("subjects", List.of("customer-acme"))
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(jwt, Roles.authoritiesFor(List.of("OWNER"))));

    apiKeyService = mock(ApiKeyService.class);
    when(apiKeyService.verify(eq("demo-key"), eq(ApiKeyService.SCOPE_INGEST)))
        .thenReturn(Optional.of(key("demo-key-id")));
    when(apiKeyService.verify(eq("key-a"), eq(ApiKeyService.SCOPE_INGEST)))
        .thenReturn(Optional.of(key("key-a-id")));
    when(apiKeyService.verify(eq("key-b"), eq(ApiKeyService.SCOPE_INGEST)))
        .thenReturn(Optional.of(key("key-b-id")));
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private ApiKeyService.ApiKeyInfo key(String id) {
    return new ApiKeyService.ApiKeyInfo(
        id,
        "mf_abcd",
        "test key",
        "demo-tenant",
        List.of("customer-acme"),
        List.of(ApiKeyService.SCOPE_INGEST),
        600,
        Instant.now(),
        null,
        null,
        false,
        "demo-owner");
  }

  private MockMvc mockMvc(EventIngestionService ingestion, RateLimitService rateLimit) {
    EventIngestionController controller =
        new EventIngestionController(
            ingestion,
            rateLimit,
            mock(MeterflowMetrics.class),
            apiKeyService,
            new TenantAuthorization());
    return MockMvcBuilders.standaloneSetup(controller)
        .setControllerAdvice(new GlobalExceptionHandler())
        .build();
  }

  @Test
  void exhaustedBucketIs429WithRetryAfter() throws Exception {
    RateLimitService rateLimit = mock(RateLimitService.class);
    when(rateLimit.tryAcquire("key:demo-key-id")).thenReturn(false);
    when(rateLimit.retryAfterSeconds()).thenReturn(30L);
    EventIngestionService ingestion = mock(EventIngestionService.class);

    mockMvc(ingestion, rateLimit)
        .perform(
            post("/api/v1/events")
                .header("X-Api-Key", "demo-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content(EVENT_JSON))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string("Retry-After", "30"));

    // The event never reached the ingestion service.
    verify(ingestion, org.mockito.Mockito.never()).ingest(any(), any());
  }

  @Test
  void missingApiKeyIsBucketedByJwtSubject() throws Exception {
    RateLimitService rateLimit = mock(RateLimitService.class);
    when(rateLimit.tryAcquire("jwt:demo-owner")).thenReturn(true);
    EventIngestionService ingestion = mock(EventIngestionService.class);
    when(ingestion.ingest(any(), any()))
        .thenReturn(IngestionResult.accepted("txn-1", "customer-acme", "api_calls"));

    mockMvc(ingestion, rateLimit)
        .perform(post("/api/v1/events").contentType(MediaType.APPLICATION_JSON).content(EVENT_JSON))
        .andExpect(status().isAccepted());

    verify(rateLimit).tryAcquire("jwt:demo-owner");
  }

  @Test
  void perKeyBucketsAreIndependent() throws Exception {
    RateLimitService rateLimit = mock(RateLimitService.class);
    when(rateLimit.tryAcquire("key:key-a-id")).thenReturn(true);
    when(rateLimit.tryAcquire("key:key-b-id")).thenReturn(false);
    when(rateLimit.retryAfterSeconds()).thenReturn(30L);
    EventIngestionService ingestion = mock(EventIngestionService.class);
    when(ingestion.ingest(any(), any()))
        .thenReturn(IngestionResult.accepted("txn-1", "customer-acme", "api_calls"));
    MockMvc mockMvc = mockMvc(ingestion, rateLimit);

    mockMvc
        .perform(
            post("/api/v1/events")
                .header("X-Api-Key", "key-a")
                .contentType(MediaType.APPLICATION_JSON)
                .content(EVENT_JSON))
        .andExpect(status().isAccepted());
    mockMvc
        .perform(
            post("/api/v1/events")
                .header("X-Api-Key", "key-b")
                .contentType(MediaType.APPLICATION_JSON)
                .content(EVENT_JSON))
        .andExpect(status().isTooManyRequests());
  }

  @Test
  void batchOver100IsRejectedBeforeAnyEventIsProcessed() throws Exception {
    RateLimitService rateLimit = mock(RateLimitService.class);
    when(rateLimit.tryAcquire("key:demo-key-id")).thenReturn(true);
    EventIngestionService ingestion = mock(EventIngestionService.class);
    StringBuilder batch = new StringBuilder("[");
    for (int i = 0; i < 101; i++) {
      if (i > 0) {
        batch.append(",");
      }
      batch.append(EVENT_JSON.replace("txn-1", "txn-" + i));
    }
    batch.append("]");

    mockMvc(ingestion, rateLimit)
        .perform(
            post("/api/v1/events/batch")
                .header("X-Api-Key", "demo-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content(batch.toString()))
        .andExpect(status().isBadRequest());

    verify(ingestion, org.mockito.Mockito.never()).ingest(any(), any());
    // The bucket was not consumed either: the size check precedes it.
    verify(rateLimit, org.mockito.Mockito.never()).tryAcquire(any());
  }
}
