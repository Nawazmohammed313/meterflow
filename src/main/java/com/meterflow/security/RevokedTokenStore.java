package com.meterflow.security;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Access-token denylist (logout for stateless JWTs).
 *
 * <p>Access tokens cannot be individually revoked by a stateless resource server — that is the
 * price of not calling the IdP per request. The mitigation here: logout records the token's {@code
 * jti} in this denylist until the token would have expired anyway (15 minutes), and the {@link
 * SecurityConfig} decoder rejects denylisted {@code jti}s before any handler runs. Short-lived
 * access tokens are what keep this list tiny and the window small. In-memory for the demo;
 * production needs a shared store (Redis) so every replica honours a logout.
 */
@Component
public class RevokedTokenStore {

  private final Map<String, Instant> revoked = new ConcurrentHashMap<>();
  private final Clock clock;

  public RevokedTokenStore() {
    this(Clock.systemUTC());
  }

  public RevokedTokenStore(Clock clock) {
    this.clock = clock;
  }

  public void revoke(String jti, Instant expiresAt) {
    if (jti != null && expiresAt != null) {
      revoked.put(jti, expiresAt);
    }
  }

  public boolean isRevoked(String jti) {
    if (jti == null) {
      return false;
    }
    Instant expiresAt = revoked.get(jti);
    if (expiresAt == null) {
      return false;
    }
    if (clock.instant().isAfter(expiresAt)) {
      revoked.remove(jti);
      return false;
    }
    return true;
  }
}
