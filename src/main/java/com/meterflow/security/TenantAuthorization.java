package com.meterflow.security;

import com.meterflow.ingestion.UsageEventRequest;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Tenant / identity helpers for {@code @PreAuthorize} expressions and controllers. The tenant
 * always comes from the JWT's {@code tenant_id} claim — never from a request parameter, header or
 * body — so a caller cannot ask for another tenant's data by changing the URL. {@link
 * #isTenant(String)} is the resource-ownership check used where an endpoint takes a tenant in the
 * path.
 *
 * <p>Subject scoping (the meterflow tenant boundary): a token may carry a {@code subjects} claim
 * listing the subjects it may touch. When the claim is present and non-empty, the subject must be
 * in it; when it is absent, only OWNER/ADMIN may proceed (a MEMBER or READ_ONLY token without a
 * subject grant is denied). This is the allow-list that makes "a token for another tenant" fail: a
 * token for tenant B with subjects {@code [customer-beta]} gets 403 on {@code customer-acme}, even
 * though the token itself is valid. Full Postgres RLS on a {@code tenant_id} column is the roadmap
 * item (see SECURITY.md) — the allow-list is the implemented boundary, not a claim of RLS.
 */
@Component("tenantAuthorization")
public class TenantAuthorization {

  public Jwt currentJwt() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.getPrincipal() instanceof Jwt jwt ? jwt : null;
  }

  public String currentUsername() {
    Jwt jwt = currentJwt();
    return jwt == null ? null : jwt.getSubject();
  }

  public String currentTenantId() {
    Jwt jwt = currentJwt();
    return jwt == null ? null : jwt.getClaimAsString("tenant_id");
  }

  /** Subjects the caller's token may access (empty = no allow-list in the token). */
  public List<String> currentSubjects() {
    Jwt jwt = currentJwt();
    if (jwt == null) {
      return List.of();
    }
    List<String> subjects = jwt.getClaimAsStringList("subjects");
    return subjects == null ? List.of() : List.copyOf(subjects);
  }

  /** True when the caller's token belongs to the given tenant. */
  public boolean isTenant(String tenantId) {
    String current = currentTenantId();
    return tenantId != null && tenantId.equals(current);
  }

  /** True when the caller's token may access this subject. */
  public boolean canAccessSubject(String subject) {
    if (subject == null || subject.isBlank()) {
      return false;
    }
    List<String> allowed = currentSubjects();
    if (!allowed.isEmpty()) {
      return allowed.contains(subject);
    }
    Jwt jwt = currentJwt();
    if (jwt == null) {
      return false;
    }
    List<String> roles = jwt.getClaimAsStringList("roles");
    return roles != null && (roles.contains("OWNER") || roles.contains("ADMIN"));
  }

  /** True when the caller's token may access every subject in a batch. */
  public boolean canAccessSubjects(List<UsageEventRequest> requests) {
    if (requests == null) {
      return false;
    }
    return requests.stream().allMatch(r -> r != null && canAccessSubject(r.subject()));
  }
}
