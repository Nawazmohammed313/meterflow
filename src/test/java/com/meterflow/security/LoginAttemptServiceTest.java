package com.meterflow.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Brute-force lockout: 5 failures lock for 15 minutes; a success clears the count. */
class LoginAttemptServiceTest {

  private final Clock fixed = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC);

  @Test
  void fourFailuresDoNotLockFifthDoes() {
    LoginAttemptService attempts = new LoginAttemptService(fixed);
    for (int i = 0; i < 4; i++) {
      assertThat(attempts.recordFailure("demo-owner")).isFalse();
      assertThat(attempts.isLocked("demo-owner")).isFalse();
    }
    assertThat(attempts.recordFailure("demo-owner")).isTrue();
    assertThat(attempts.isLocked("demo-owner")).isTrue();
  }

  @Test
  void lockoutIsPerUsernameAndCaseInsensitive() {
    LoginAttemptService attempts = new LoginAttemptService(fixed);
    for (int i = 0; i < 5; i++) {
      attempts.recordFailure("Demo-Owner");
    }
    assertThat(attempts.isLocked("demo-owner")).isTrue();
    assertThat(attempts.isLocked("demo-admin")).isFalse();
  }

  @Test
  void lockExpiresAfterFifteenMinutes() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-09T12:00:00Z"));
    LoginAttemptService attempts = new LoginAttemptService(clock);
    for (int i = 0; i < 5; i++) {
      attempts.recordFailure("demo-owner");
    }
    assertThat(attempts.isLocked("demo-owner")).isTrue();
    clock.advance(Duration.ofMinutes(15).plusSeconds(1));
    assertThat(attempts.isLocked("demo-owner")).isFalse();
  }

  @Test
  void successClearsTheCount() {
    LoginAttemptService attempts = new LoginAttemptService(fixed);
    for (int i = 0; i < 4; i++) {
      attempts.recordFailure("demo-owner");
    }
    attempts.recordSuccess("demo-owner");
    assertThat(attempts.failureCount("demo-owner")).isZero();
    assertThat(attempts.isLocked("demo-owner")).isFalse();
  }

  /** Minimal mutable clock for lockout-expiry tests. */
  private static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneOffset getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}

/** Password policy + bcrypt hashing in the demo user store. */
class DemoUserStoreTest {

  private DemoUserStore storeWithNoSeededUsers() {
    AuthProperties properties = new AuthProperties();
    properties.setDemoUsers(List.of());
    return new DemoUserStore(properties, new BCryptPasswordEncoder());
  }

  @Test
  void weakPasswordsAreRejectedAtCreation() {
    DemoUserStore store = storeWithNoSeededUsers();
    assertThatThrownBy(
            () -> store.createUser("u1", "demo-tenant", List.of("MEMBER"), List.of(), "short"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("at least 12");
    assertThatThrownBy(
            () ->
                store.createUser(
                    "u1", "demo-tenant", List.of("MEMBER"), List.of(), "alllowercase123!"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("upper-case");
    assertThatThrownBy(
            () ->
                store.createUser(
                    "u1", "demo-tenant", List.of("MEMBER"), List.of(), "NoDigitsHere!!"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("digit");
  }

  @Test
  void passwordIsHashedNeverStoredPlaintext() {
    DemoUserStore store = storeWithNoSeededUsers();
    DemoUserStore.UserAccount user =
        store.createUser("u1", "demo-tenant", List.of("MEMBER"), List.of(), "Demo-Pass-2026!");
    assertThat(user.passwordHash()).isNotEqualTo("Demo-Pass-2026!");
    assertThat(user.passwordHash()).startsWith("$2a$");
    assertThat(store.passwordMatches(user, "Demo-Pass-2026!")).isTrue();
    assertThat(store.passwordMatches(user, "Demo-Pass-2026?")).isFalse();
    assertThat(store.passwordMatches(user, null)).isFalse();
  }

  @Test
  void unknownRolesAreDroppedAndEmptyRolesRejected() {
    DemoUserStore store = storeWithNoSeededUsers();
    assertThatThrownBy(
            () ->
                store.createUser(
                    "u1", "demo-tenant", List.of("SUPERUSER"), List.of(), "Demo-Pass-2026!"))
        .isInstanceOf(IllegalArgumentException.class);
    DemoUserStore.UserAccount user =
        store.createUser(
            "u2", "demo-tenant", List.of("MEMBER", "SUPERUSER"), List.of(), "Demo-Pass-2026!");
    assertThat(user.roles()).containsExactly("MEMBER");
  }

  @Test
  void duplicateUsernameIsRejected() {
    DemoUserStore store = storeWithNoSeededUsers();
    store.createUser("u1", "demo-tenant", List.of("MEMBER"), List.of(), "Demo-Pass-2026!");
    assertThatThrownBy(
            () ->
                store.createUser(
                    "u1", "demo-tenant", List.of("ADMIN"), List.of(), "Demo-Pass-2026!"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
