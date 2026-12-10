package com.meterflow.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Subject allow-list: the token's {@code subjects} claim is the meterflow tenant boundary. A valid
 * token for another tenant (or a token whose subjects do not include the subject) is denied — the
 * token itself being valid is not enough.
 */
class TenantAuthorizationTest {

  private final TenantAuthorization authz = new TenantAuthorization();

  private void as(String subject, String tenantId, List<String> roles, List<String> subjects) {
    Jwt.Builder builder =
        Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .issuedAt(Instant.now().minusSeconds(60))
            .expiresAt(Instant.now().plusSeconds(900))
            .subject(subject)
            .claim("tenant_id", tenantId)
            .claim("roles", roles);
    if (subjects != null) {
      builder.claim("subjects", subjects);
    }
    Jwt jwt = builder.build();
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(jwt, Roles.authoritiesFor(roles)));
  }

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void subjectInAllowListIsAllowed() {
    as("demo-member", "demo-tenant", List.of("MEMBER"), List.of("customer-acme"));
    assertThat(authz.canAccessSubject("customer-acme")).isTrue();
    assertThat(authz.currentSubjects()).containsExactly("customer-acme");
  }

  @Test
  void subjectOutsideAllowListIsDenied() {
    as("demo-member", "demo-tenant", List.of("MEMBER"), List.of("customer-acme"));
    assertThat(authz.canAccessSubject("customer-beta")).isFalse();
  }

  @Test
  void ownerWithoutAllowListMayProceedButMemberMayNot() {
    as("demo-owner", "demo-tenant", List.of("OWNER"), null);
    assertThat(authz.canAccessSubject("customer-acme")).isTrue();
    as("demo-admin", "demo-tenant", List.of("ADMIN"), null);
    assertThat(authz.canAccessSubject("customer-acme")).isTrue();
    as("demo-member", "demo-tenant", List.of("MEMBER"), null);
    assertThat(authz.canAccessSubject("customer-acme")).isFalse();
    as("demo-reader", "demo-tenant", List.of("READ_ONLY"), null);
    assertThat(authz.canAccessSubject("customer-acme")).isFalse();
  }

  @Test
  void noAuthenticationIsDeniedAndBlankSubjectIsDenied() {
    assertThat(authz.canAccessSubject("customer-acme")).isFalse();
    as("demo-owner", "demo-tenant", List.of("OWNER"), List.of("customer-acme"));
    assertThat(authz.canAccessSubject(null)).isFalse();
    assertThat(authz.canAccessSubject("  ")).isFalse();
  }

  @Test
  void batchRequiresEverySubject() {
    as("demo-member", "demo-tenant", List.of("MEMBER"), List.of("customer-acme"));
    assertThat(
            authz.canAccessSubjects(
                List.of(
                    new com.meterflow.ingestion.UsageEventRequest(
                        "t1", "customer-acme", "api_calls", java.math.BigDecimal.ONE, null, null),
                    new com.meterflow.ingestion.UsageEventRequest(
                        "t2", "customer-beta", "api_calls", java.math.BigDecimal.ONE, null, null))))
        .isFalse();
  }
}
