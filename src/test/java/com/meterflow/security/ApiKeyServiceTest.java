package com.meterflow.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * API-key lifecycle: create (secret shown once, hash stored), verify (revoked/expired/wrong-scope
 * denied), rotate (old key dies), revoke (401 on next use), last-used tracking.
 */
class ApiKeyServiceTest {

  private ApiKeyService keys() {
    AuthProperties properties = new AuthProperties();
    properties.setDemoEnabled(false);
    return new ApiKeyService(properties, Clock.systemUTC());
  }

  @Test
  void createReturnsSecretOnceAndVerifyAcceptsIt() {
    ApiKeyService service = keys();
    ApiKeyService.CreatedKey created =
        service.create(
            "ingest-key",
            "demo-tenant",
            List.of("customer-acme"),
            List.of(ApiKeyService.SCOPE_INGEST),
            600,
            null,
            "demo-owner");
    assertThat(created.secret()).startsWith("mf_live_");
    assertThat(created.info().prefix()).startsWith("mf_");
    Optional<ApiKeyService.ApiKeyInfo> verified =
        service.verify(created.secret(), ApiKeyService.SCOPE_INGEST);
    assertThat(verified).isPresent();
    assertThat(verified.get().tenantId()).isEqualTo("demo-tenant");
    assertThat(verified.get().subjects()).containsExactly("customer-acme");
    assertThat(verified.get().lastUsedAt()).isNotNull();
  }

  @Test
  void verifyRejectsUnknownRevokedExpiredAndWrongScope() {
    ApiKeyService service = keys();
    ApiKeyService.CreatedKey created =
        service.create(
            "ingest-key",
            "demo-tenant",
            List.of("customer-acme"),
            List.of(ApiKeyService.SCOPE_INGEST),
            600,
            null,
            "demo-owner");
    assertThat(service.verify("mf_live_nope", ApiKeyService.SCOPE_INGEST)).isEmpty();
    assertThat(service.verify(created.secret(), "admin")).isEmpty();
    assertThat(service.verify(created.secret(), ApiKeyService.SCOPE_INGEST)).isPresent();

    ApiKeyService.CreatedKey expiring =
        service.create(
            "short-lived",
            "demo-tenant",
            List.of(),
            List.of(ApiKeyService.SCOPE_INGEST),
            600,
            Instant.now().minus(Duration.ofMinutes(1)),
            "demo-owner");
    assertThat(service.verify(expiring.secret(), ApiKeyService.SCOPE_INGEST)).isEmpty();

    assertThat(service.revoke(created.info().id())).isTrue();
    assertThat(service.verify(created.secret(), ApiKeyService.SCOPE_INGEST)).isEmpty();
    assertThat(service.revoke("no-such-id")).isFalse();
  }

  @Test
  void rotateIssuesNewSecretAndKillsTheOldOne() {
    ApiKeyService service = keys();
    ApiKeyService.CreatedKey created =
        service.create(
            "ingest-key",
            "demo-tenant",
            List.of("customer-acme"),
            List.of(ApiKeyService.SCOPE_INGEST),
            600,
            null,
            "demo-owner");
    Optional<ApiKeyService.CreatedKey> rotated = service.rotate(created.info().id(), "demo-admin");
    assertThat(rotated).isPresent();
    assertThat(rotated.get().secret()).isNotEqualTo(created.secret());
    assertThat(service.verify(created.secret(), ApiKeyService.SCOPE_INGEST)).isEmpty();
    assertThat(service.verify(rotated.get().secret(), ApiKeyService.SCOPE_INGEST)).isPresent();
    assertThat(service.rotate("no-such-id", "demo-admin")).isEmpty();
  }

  @Test
  void seededDemoKeyWorksWhenDemoEnabled() {
    AuthProperties properties = new AuthProperties();
    properties.setDemoEnabled(true);
    ApiKeyService service = new ApiKeyService(properties, Clock.systemUTC());
    Optional<ApiKeyService.ApiKeyInfo> verified =
        service.verify(ApiKeyService.DEMO_KEY_VALUE, ApiKeyService.SCOPE_INGEST);
    assertThat(verified).isPresent();
    assertThat(verified.get().tenantId()).isEqualTo("demo-tenant");
    assertThat(verified.get().subjects()).containsExactly("customer-acme");
  }

  @Test
  void listNeverExposesSecrets() {
    ApiKeyService service = keys();
    service.create(
        "ingest-key",
        "demo-tenant",
        List.of("customer-acme"),
        List.of(ApiKeyService.SCOPE_INGEST),
        600,
        null,
        "demo-owner");
    assertThat(service.list()).hasSize(1);
    assertThat(service.list().get(0).id()).isNotBlank();
    // The secret appears nowhere in the listed metadata.
    assertThat(service.list().toString()).doesNotContain("mf_live_");
  }
}
