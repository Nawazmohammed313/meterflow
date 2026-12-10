package com.meterflow.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Brute-force protection for demo login: 5 failed attempts for one username lock that username out
 * for 15 minutes. The lock is per-username (an attacker cannot lock out every user by guessing one
 * name, and cannot evade a lock by switching IP), the count resets on a successful login, and the
 * failure message never says whether the username exists — unknown usernames count towards the same
 * generic failure path in {@link AuthController}, so the lockout cannot be used as a
 * user-enumeration oracle either.
 *
 * <p>In-memory for the demo; a distributed lockout store (Redis) is required before this fronts
 * real users across replicas.
 */
@Component
public class LoginAttemptService {

  public static final int MAX_FAILURES = 5;
  public static final Duration LOCKOUT = Duration.ofMinutes(15);

  private static final class State {
    int failures;
    Instant lockedUntil;
  }

  private final Map<String, State> states = new ConcurrentHashMap<>();
  private final Clock clock;

  public LoginAttemptService() {
    this(Clock.systemUTC());
  }

  public LoginAttemptService(Clock clock) {
    this.clock = clock;
  }

  public boolean isLocked(String username) {
    State state = states.get(key(username));
    return state != null
        && state.lockedUntil != null
        && clock.instant().isBefore(state.lockedUntil);
  }

  /** Records a failure; returns true when this failure triggered a lockout. */
  public boolean recordFailure(String username) {
    State state = states.computeIfAbsent(key(username), k -> new State());
    synchronized (state) {
      state.failures++;
      if (state.failures >= MAX_FAILURES) {
        state.lockedUntil = clock.instant().plus(LOCKOUT);
        return true;
      }
      return false;
    }
  }

  public void recordSuccess(String username) {
    states.remove(key(username));
  }

  int failureCount(String username) {
    State state = states.get(key(username));
    return state == null ? 0 : state.failures;
  }

  private static String key(String username) {
    return username == null ? "" : username.toLowerCase();
  }
}
