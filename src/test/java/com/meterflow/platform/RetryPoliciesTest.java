package com.meterflow.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Retry timing: jitter bounds, attempt-1 delay, invalid arguments, retryable statuses. Written in a
 * VM without Java/Maven — run {@code mvn test} before claiming a green build.
 */
class RetryPoliciesTest {

  @Test
  void delayIsWithinFullJitterBoundsForEveryAttempt() {
    Random seeded = new Random(42L);
    for (int attempt = 1; attempt <= 8; attempt++) {
      long ceiling = Math.min(10_000L, 100L << (attempt - 1));
      long delay = RetryPolicies.nextDelayMillis(attempt, 100L, 10_000L, seeded);
      assertTrue(
          delay >= 0 && delay <= ceiling,
          "attempt " + attempt + " delay " + delay + " outside [0, " + ceiling + "]");
    }
  }

  @Test
  void attemptOneDelayIsBoundedByBase() {
    Random seeded = new Random(7L);
    for (int i = 0; i < 50; i++) {
      long delay = RetryPolicies.nextDelayMillis(1, 100L, 10_000L, seeded);
      assertTrue(delay >= 0 && delay <= 100L, "attempt-1 delay " + delay);
    }
  }

  @Test
  void ceilingIsCappedAtMax() {
    Random seeded = new Random(1L);
    for (int i = 0; i < 50; i++) {
      long delay = RetryPolicies.nextDelayMillis(20, 100L, 500L, seeded);
      assertTrue(delay >= 0 && delay <= 500L, "delay " + delay + " exceeded max 500");
    }
  }

  @Test
  void seededRandomIsDeterministic() {
    long first = RetryPolicies.nextDelayMillis(3, 100L, 10_000L, new Random(123L));
    long second = RetryPolicies.nextDelayMillis(3, 100L, 10_000L, new Random(123L));
    assertEquals(first, second, "same seed must give the same delay");
  }

  @Test
  void zeroMaxMeansNoDelay() {
    assertEquals(0, RetryPolicies.nextDelayMillis(1, 100L, 0L, new Random(1L)));
  }

  @Test
  void invalidArgumentsAreRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> RetryPolicies.nextDelayMillis(0, 100L, 10_000L));
    assertThrows(
        IllegalArgumentException.class, () -> RetryPolicies.nextDelayMillis(1, -1L, 10_000L));
    assertThrows(IllegalArgumentException.class, () -> RetryPolicies.nextDelayMillis(1, 100L, -1L));
  }

  @Test
  void retryableStatusesAreTransientOnly() {
    assertTrue(RetryPolicies.isRetryableStatus(429));
    assertTrue(RetryPolicies.isRetryableStatus(502));
    assertTrue(RetryPolicies.isRetryableStatus(503));
    assertTrue(RetryPolicies.isRetryableStatus(504));
    assertFalse(RetryPolicies.isRetryableStatus(200));
    assertFalse(RetryPolicies.isRetryableStatus(400));
    assertFalse(RetryPolicies.isRetryableStatus(404));
    assertFalse(RetryPolicies.isRetryableStatus(409));
    assertFalse(RetryPolicies.isRetryableStatus(500));
  }
}
