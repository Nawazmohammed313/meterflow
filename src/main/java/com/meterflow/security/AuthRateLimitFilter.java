package com.meterflow.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rate limiting for the auth endpoints (brute-force throttling on top of the per-username lockout
 * in {@link LoginAttemptService}): 30 mutating {@code /auth/**} requests per minute per client IP,
 * then 429 with {@code Retry-After}. GETs (JWKS, OIDC config) are not limited. The client IP is the
 * first {@code X-Forwarded-For} entry when present, else the remote address — correct only behind a
 * trusted proxy that sets that header; behind an untrusted proxy an attacker could spoof it, which
 * is documented in {@code docs/security.md} and is why the per-username lockout (not this filter)
 * is the real brute-force control.
 *
 * <p>No CAPTCHA is implemented: a fake CAPTCHA widget would be security theatre. The docs note
 * where a real CAPTCHA (hCaptcha / reCAPTCHA) belongs — in front of login in production, after this
 * rate limit has already failed to stop abuse.
 */
@Component
@Order(0)
public class AuthRateLimitFilter extends OncePerRequestFilter {

  static final int LIMIT_PER_MINUTE = 30;
  private static final Duration WINDOW = Duration.ofMinutes(1);

  private static final class Bucket {
    int count;
    Instant windowStart;
  }

  private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
  private final Clock clock;

  public AuthRateLimitFilter() {
    this(Clock.systemUTC());
  }

  public AuthRateLimitFilter(Clock clock) {
    this.clock = clock;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String path = request.getRequestURI();
    String method = request.getMethod();
    return !path.startsWith("/auth/")
        || (!"POST".equals(method)
            && !"PUT".equals(method)
            && !"DELETE".equals(method)
            && !"PATCH".equals(method));
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String clientIp = clientIp(request);
    Instant now = clock.instant();
    Bucket bucket = buckets.computeIfAbsent(clientIp, k -> new Bucket());
    boolean limited;
    long retryAfterSeconds;
    synchronized (bucket) {
      if (bucket.windowStart == null || now.isAfter(bucket.windowStart.plus(WINDOW))) {
        bucket.windowStart = now;
        bucket.count = 0;
      }
      bucket.count++;
      limited = bucket.count > LIMIT_PER_MINUTE;
      retryAfterSeconds =
          limited
              ? Math.max(1, WINDOW.minus(Duration.between(bucket.windowStart, now)).getSeconds())
              : 0;
    }
    if (limited) {
      // The Servlet API has no 429 constant (HttpServletResponse has
      // none for SC_TOO_MANY_REQUESTS), so the status comes from Spring.
      response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
      response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
      response.setContentType("application/json");
      response
          .getWriter()
          .write(
              "{\"error\":\"rate_limited\",\"message\":\"Too many auth requests — try again"
                  + " shortly.\"}");
      return;
    }
    chain.doFilter(request, response);
  }

  static String clientIp(HttpServletRequest request) {
    String forwarded = request.getHeader("X-Forwarded-For");
    if (forwarded != null && !forwarded.isBlank()) {
      return forwarded.split(",")[0].trim();
    }
    return request.getRemoteAddr();
  }
}
