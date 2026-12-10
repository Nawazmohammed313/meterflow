package com.meterflow.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Roles, least privilege by default.
 *
 * <p>Hierarchy (each role includes the permissions of the ones below it — enforced by the
 * {@code @PreAuthorize} expressions on the controllers, which list every role allowed, never by a
 * hierarchy bean that could silently widen access):
 *
 * <ul>
 *   <li>{@code OWNER} — everything, including destructive actions (void invoice).
 *   <li>{@code ADMIN} — all writes except Owner-only destructive ones.
 *   <li>{@code MEMBER} — reads plus operational writes (ingest usage events, run reconciliation).
 *   <li>{@code READ_ONLY} — reads only; any write is 403.
 * </ul>
 *
 * A token with no recognised role can authenticate but is authorised for nothing: deny by default.
 */
public final class Roles {
  public static final String OWNER = "OWNER";
  public static final String ADMIN = "ADMIN";
  public static final String MEMBER = "MEMBER";
  public static final String READ_ONLY = "READ_ONLY";

  /** Every role the demo login and invitations accept. */
  public static final List<String> ALL = List.of(OWNER, ADMIN, MEMBER, READ_ONLY);

  private Roles() {}

  public static boolean isKnown(String role) {
    return role != null && ALL.contains(role);
  }

  /**
   * Maps the JWT {@code roles} claim to Spring Security authorities. Unknown entries are dropped
   * (never trusted blindly); a token with no known roles gets no authorities and therefore passes
   * no {@code @PreAuthorize} check.
   */
  public static List<GrantedAuthority> authoritiesFor(Collection<String> roles) {
    if (roles == null) {
      return List.of();
    }
    LinkedHashSet<GrantedAuthority> authorities = new LinkedHashSet<>();
    for (String role : roles) {
      if (isKnown(role)) {
        authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
      }
    }
    return new ArrayList<>(authorities);
  }
}
