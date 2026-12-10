package com.meterflow.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Resilience4j circuit breaker behaviour (ADR-0012): opens after failures, fails fast while open,
 * half-opens and closes again on success. Written in a VM without Java/Maven — run {@code mvn test}
 * before claiming a green build.
 */
class CircuitBreakerTest {

  private CircuitBreaker breaker() {
    CircuitBreakerConfig config =
        CircuitBreakerConfig.custom()
            .failureRateThreshold(50)
            .minimumNumberOfCalls(2)
            .slidingWindowSize(2)
            .waitDurationInOpenState(Duration.ofMillis(50))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
    return CircuitBreaker.of("test-breaker", config);
  }

  @Test
  void opensAfterFailuresAndFailsFast() {
    CircuitBreaker breaker = breaker();

    for (int i = 0; i < 2; i++) {
      assertThrows(
          RuntimeException.class,
          () ->
              breaker.executeSupplier(
                  () -> {
                    throw new RuntimeException("down");
                  }));
    }

    assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
    assertThrows(
        CallNotPermittedException.class, () -> breaker.executeSupplier(() -> "never reached"));
  }

  @Test
  void successDoesNotOpenTheBreaker() {
    CircuitBreaker breaker = breaker();

    assertEquals("ok", breaker.executeSupplier(() -> "ok"));
    assertEquals("ok", breaker.executeSupplier(() -> "ok"));
    assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
  }

  @Test
  void halfOpenProbeSuccessClosesTheBreaker() throws Exception {
    CircuitBreaker breaker = breaker();

    for (int i = 0; i < 2; i++) {
      assertThrows(
          RuntimeException.class,
          () ->
              breaker.executeSupplier(
                  () -> {
                    throw new RuntimeException("down");
                  }));
    }
    assertEquals(CircuitBreaker.State.OPEN, breaker.getState());

    Thread.sleep(80); // past the 50 ms open duration
    assertTrue(
        breaker.getState() == CircuitBreaker.State.HALF_OPEN
            || breaker.getState() == CircuitBreaker.State.OPEN,
        "breaker must be transitioning, was: " + breaker.getState());

    assertEquals("ok", breaker.executeSupplier(() -> "ok"));
    assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
  }

  @Test
  void halfOpenProbeFailureReopensTheBreaker() throws Exception {
    CircuitBreaker breaker = breaker();

    for (int i = 0; i < 2; i++) {
      assertThrows(
          RuntimeException.class,
          () ->
              breaker.executeSupplier(
                  () -> {
                    throw new RuntimeException("down");
                  }));
    }

    Thread.sleep(80);
    assertThrows(
        RuntimeException.class,
        () ->
            breaker.executeSupplier(
                () -> {
                  throw new RuntimeException("still down");
                }));
    assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
  }
}
