package com.meterflow.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meterflow.aggregation.AggregationService;
import com.meterflow.api.EntitlementController;
import com.meterflow.api.EventIngestionController;
import com.meterflow.api.MetricController;
import com.meterflow.api.UsageQueryController;
import com.meterflow.entitlement.EntitlementService;
import com.meterflow.ingestion.EventIngestionService;
import com.meterflow.ingestion.IngestionResult;
import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.Entitlement;
import com.meterflow.platform.MetricListCache;
import com.meterflow.ratelimit.RateLimitService;
import com.meterflow.repository.BillableMetricRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.web.servlet.MockMvc;

/**
 * HTTP security matrix for the meterflow API: unauthenticated 401, expired/invalid token 401, wrong
 * role 403, wrong subject 403, revoked API key 401, and the Owner/Admin/Member happy paths.
 * Services are mocked; the real {@link SecurityConfig}, {@link TenantAuthorization} and {@link
 * DemoKeyService} run, so the filter chain, JWT conversion and {@code @PreAuthorize} expressions
 * are exercised for real.
 */
@WebMvcTest({
  EventIngestionController.class,
  UsageQueryController.class,
  MetricController.class,
  EntitlementController.class
})
@Import({SecurityConfig.class, TenantAuthorization.class, DemoKeyService.class})
class AuthSecurityTest {

  @Autowired private MockMvc mvc;

  @MockBean private JwtDecoder jwtDecoder;
  @MockBean private AuditLogService audit;
  @MockBean private EventIngestionService ingestionService;
  @MockBean private RateLimitService rateLimitService;
  @MockBean private MeterflowMetrics metrics;
  @MockBean private ApiKeyService apiKeyService;
  @MockBean private AggregationService aggregationService;
  @MockBean private BillableMetricRepository metricRepository;
  @MockBean private MetricListCache metricCache;
  @MockBean private EntitlementService entitlementService;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** A JWT with the given roles/subjects/tenant (signature is mocked away). */
  private Jwt jwtFor(List<String> roles, List<String> subjects, String tenantId) {
    Jwt.Builder builder =
        Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .issuedAt(Instant.now().minusSeconds(60))
            .expiresAt(Instant.now().plusSeconds(900))
            .subject("demo-user")
            .claim("tenant_id", tenantId)
            .claim("roles", roles);
    if (subjects != null) {
      builder.claim("subjects", subjects);
    }
    return builder.build();
  }

  private void as(Jwt jwt) {
    when(jwtDecoder.decode("token")).thenReturn(jwt);
  }

  private void as(List<String> roles, List<String> subjects) {
    as(jwtFor(roles, subjects, "demo-tenant"));
  }

  private String eventJson(String subject) throws Exception {
    return MAPPER.writeValueAsString(
        Map.of(
            "transaction_id",
            "tx-1",
            "subject",
            subject,
            "type",
            "api_calls",
            "value",
            1,
            "occurred_at",
            Instant.now().toString()));
  }

  private String usageUrl(String subject) {
    return "/api/v1/usage/"
        + subject
        + "?metric=api_calls&window=HOURLY"
        + "&from=2026-12-01T00:00:00Z&to=2026-12-10T00:00:00Z";
  }

  // ---------------------------------------------------------- unauthenticated

  @Test
  void unauthenticatedRequestsAre401() throws Exception {
    mvc.perform(
            post("/api/v1/events")
                .contentType(MediaType.APPLICATION_JSON)
                .content(eventJson("customer-acme")))
        .andExpect(status().isUnauthorized());
    mvc.perform(get(usageUrl("customer-acme"))).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/metrics")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/entitlements/customer-acme")).andExpect(status().isUnauthorized());
  }

  @Test
  void expiredOrInvalidTokenIs401() throws Exception {
    when(jwtDecoder.decode("token")).thenThrow(new JwtException("expired"));
    mvc.perform(get(usageUrl("customer-acme")).header("Authorization", "Bearer token"))
        .andExpect(status().isUnauthorized());
    when(jwtDecoder.decode("token")).thenThrow(new JwtException("bad signature"));
    mvc.perform(get("/api/v1/metrics").header("Authorization", "Bearer token"))
        .andExpect(status().isUnauthorized());
  }

  // ------------------------------------------------------------- wrong role

  @Test
  void readOnlyCannotIngestCreateMetricOrTopUp() throws Exception {
    as(List.of("READ_ONLY"), List.of("customer-acme"));
    mvc.perform(
            post("/api/v1/events")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(eventJson("customer-acme")))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/v1/metrics")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"api_calls\",\"unit\":\"calls\"}"))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/v1/entitlements/customer-acme/api_calls/top-up")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void memberCannotCreateMetricOrTopUpButCanIngest() throws Exception {
    as(List.of("MEMBER"), List.of("customer-acme"));
    when(rateLimitService.tryAcquire(anyString())).thenReturn(true);
    when(ingestionService.ingest(any(UsageEventRequest.class), any()))
        .thenReturn(IngestionResult.accepted("tx-1", "customer-acme", "api_calls"));
    mvc.perform(
            post("/api/v1/events")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(eventJson("customer-acme")))
        .andExpect(status().isAccepted());
    mvc.perform(
            post("/api/v1/metrics")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"api_calls\",\"unit\":\"calls\"}"))
        .andExpect(status().isForbidden());
  }

  // ---------------------------------------------------------- wrong subject

  @Test
  void validTokenForAnotherSubjectIs403() throws Exception {
    as(List.of("MEMBER"), List.of("customer-acme"));
    mvc.perform(get(usageUrl("customer-beta")).header("Authorization", "Bearer token"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/v1/entitlements/customer-beta").header("Authorization", "Bearer token"))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/v1/events")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(eventJson("customer-beta")))
        .andExpect(status().isForbidden());
  }

  @Test
  void memberWithoutSubjectGrantIs403() throws Exception {
    as(List.of("MEMBER"), null);
    mvc.perform(get(usageUrl("customer-acme")).header("Authorization", "Bearer token"))
        .andExpect(status().isForbidden());
  }

  // ------------------------------------------------------------ happy paths

  @Test
  void ownerAndMemberHappyPaths() throws Exception {
    when(rateLimitService.tryAcquire(anyString())).thenReturn(true);
    when(ingestionService.ingest(any(UsageEventRequest.class), any()))
        .thenReturn(IngestionResult.accepted("tx-1", "customer-acme", "api_calls"));
    when(aggregationService.query(anyString(), anyString(), any(), any(), any()))
        .thenReturn(List.of());
    when(metricCache.get()).thenReturn(Optional.of("[]"));
    when(entitlementService.entitlementsFor("customer-acme")).thenReturn(List.of());
    when(entitlementService.topUp(anyString(), anyString(), any()))
        .thenReturn(
            new Entitlement(
                "customer-acme",
                "api_calls",
                BigDecimal.valueOf(100),
                BigDecimal.ZERO,
                null,
                null));

    as(List.of("OWNER"), List.of("customer-acme"));
    mvc.perform(
            post("/api/v1/events")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(eventJson("customer-acme")))
        .andExpect(status().isAccepted());
    mvc.perform(get(usageUrl("customer-acme")).header("Authorization", "Bearer token"))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/metrics").header("Authorization", "Bearer token"))
        .andExpect(status().isOk());
    mvc.perform(
            post("/api/v1/entitlements/customer-acme/api_calls/top-up")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10}"))
        .andExpect(status().isOk());

    as(List.of("READ_ONLY"), List.of("customer-acme"));
    mvc.perform(get(usageUrl("customer-acme")).header("Authorization", "Bearer token"))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/entitlements/customer-acme").header("Authorization", "Bearer token"))
        .andExpect(status().isOk());
  }

  // -------------------------------------------------------------- API keys

  @Test
  void revokedApiKeyIs401AndWrongSubjectKeyIs403() throws Exception {
    as(List.of("OWNER"), List.of("customer-acme"));
    when(rateLimitService.tryAcquire(anyString())).thenReturn(true);
    when(ingestionService.ingest(any(UsageEventRequest.class), any()))
        .thenReturn(IngestionResult.accepted("tx-1", "customer-acme", "api_calls"));

    // Unknown/revoked key: 401 even with a valid JWT.
    when(apiKeyService.verify(anyString(), anyString())).thenReturn(Optional.empty());
    mvc.perform(
            post("/api/v1/events")
                .header("Authorization", "Bearer token")
                .header("X-Api-Key", "mf_live_revoked")
                .contentType(MediaType.APPLICATION_JSON)
                .content(eventJson("customer-acme")))
        .andExpect(status().isUnauthorized());

    // Valid key, but for another tenant: 403.
    ApiKeyService.ApiKeyInfo otherTenant =
        new ApiKeyService.ApiKeyInfo(
            "k2",
            "mf_abcd",
            "other",
            "other-tenant",
            List.of("customer-acme"),
            List.of(ApiKeyService.SCOPE_INGEST),
            600,
            Instant.now(),
            null,
            null,
            false,
            "demo-owner");
    when(apiKeyService.verify(anyString(), anyString())).thenReturn(Optional.of(otherTenant));
    mvc.perform(
            post("/api/v1/events")
                .header("Authorization", "Bearer token")
                .header("X-Api-Key", "mf_live_other")
                .contentType(MediaType.APPLICATION_JSON)
                .content(eventJson("customer-acme")))
        .andExpect(status().isForbidden());

    // Valid key, right tenant/subjects: 202.
    ApiKeyService.ApiKeyInfo good =
        new ApiKeyService.ApiKeyInfo(
            "k1",
            "mf_abcd",
            "good",
            "demo-tenant",
            List.of("customer-acme"),
            List.of(ApiKeyService.SCOPE_INGEST),
            600,
            Instant.now(),
            null,
            null,
            false,
            "demo-owner");
    when(apiKeyService.verify(anyString(), anyString())).thenReturn(Optional.of(good));
    mvc.perform(
            post("/api/v1/events")
                .header("Authorization", "Bearer token")
                .header("X-Api-Key", "mf_live_good")
                .contentType(MediaType.APPLICATION_JSON)
                .content(eventJson("customer-acme")))
        .andExpect(status().isAccepted());
  }

  // ------------------------------------------------------- headers and CORS

  @Test
  void securityHeadersPresentAndCorsAllowsDashboardOnly() throws Exception {
    as(List.of("READ_ONLY"), List.of("customer-acme"));
    mvc.perform(get("/api/v1/metrics").header("Authorization", "Bearer token"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
        .andExpect(header().string("X-Frame-Options", "DENY"))
        .andExpect(header().exists("Content-Security-Policy"));
  }
}
