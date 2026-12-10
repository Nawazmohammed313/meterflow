package com.meterflow.platform;

import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Retry timing for outbound calls (Kafka publish, downstream HTTP).
 *
 * <p>Exponential backoff with <em>full jitter</em>: the delay for attempt {@code n} is drawn
 * uniformly from {@code [0, min(max, base * 2^(n-1))]}. Full jitter (rather than a fixed backoff)
 * stops a fleet of replicas that all failed at the same instant from retrying in lockstep and
 * re-overloading the dependency. Pure static methods so the policy is unit-testable without Spring;
 * the values wired into {@code resilience4j.retry} in {@code application.yml} mirror these
 * defaults. Retries are only for transient failures and only on idempotent operations — every
 * retried call here is an idempotent Kafka publish or a read. See ADR-0012.
 */
public final class RetryPolicies {

  private RetryPolicies() {}

  public static long nextDelayMillis(int attempt, long baseMillis, long maxMillis) {
    return nextDelayMillis(attempt, baseMillis, maxMillis, ThreadLocalRandom.current());
  }

  public static long nextDelayMillis(int attempt, long baseMillis, long maxMillis, Random random) {
    if (attempt < 1) {
      throw new IllegalArgumentException("attempt must be >= 1");
    }
    if (baseMillis < 0 || maxMillis < 0) {
      throw new IllegalArgumentException("baseMillis and maxMillis must be >= 0");
    }
    if (maxMillis == 0) {
      return 0;
    }
    long ceiling = baseMillis;
    for (int i = 1; i < attempt && ceiling < maxMillis; i++) {
      ceiling = ceiling > maxMillis / 2 ? maxMillis : Math.min(maxMillis, ceiling * 2L);
    }
    ceiling = Math.min(ceiling, maxMillis);
    if (ceiling <= 0) {
      return 0;
    }
    return random.nextLong(ceiling + 1);
  }

  /** HTTP statuses worth retrying: rate-limited, or a gateway/upstream failure. Never retry 4xx. */
  public static boolean isRetryableStatus(int status) {
    return status == 429 || status == 502 || status == 503 || status == 504;
  }
}
