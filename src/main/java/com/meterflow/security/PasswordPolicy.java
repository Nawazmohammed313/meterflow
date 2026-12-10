package com.meterflow.security;

/**
 * Password policy for demo accounts, enforced at startup (when a demo password is supplied via
 * environment) and when a user is created by invitation. The policy is deliberately boring and
 * standard: at least 12 characters, with upper-case, lower-case, a digit and a non-alphanumeric
 * character. Passwords are never stored or logged in plaintext — {@link DemoUserStore}
 * bcrypt-hashes them in memory at startup and keeps only the hash.
 *
 * <p>Breached-password checking: this demo does <em>not</em> call the Have I Been Pwned API (no
 * network dependency, no password material leaving the process). Production must wire a k-anonymity
 * HIBP check — the interface is in place ({@link BreachedPasswordChecker}) and the no-op
 * implementation below is labelled as demo-only, so the gap is a named next step rather than a
 * silent absence.
 */
public final class PasswordPolicy {

  public static final int MIN_LENGTH = 12;

  private PasswordPolicy() {}

  /** Throws {@link IllegalArgumentException} naming the first rule violated. */
  public static void validate(String password) {
    if (password == null || password.length() < MIN_LENGTH) {
      throw new IllegalArgumentException("password must be at least " + MIN_LENGTH + " characters");
    }
    if (password.chars().noneMatch(Character::isUpperCase)) {
      throw new IllegalArgumentException("password must contain an upper-case letter");
    }
    if (password.chars().noneMatch(Character::isLowerCase)) {
      throw new IllegalArgumentException("password must contain a lower-case letter");
    }
    if (password.chars().noneMatch(Character::isDigit)) {
      throw new IllegalArgumentException("password must contain a digit");
    }
    if (password.chars().noneMatch(c -> !Character.isLetterOrDigit(c))) {
      throw new IllegalArgumentException("password must contain a non-alphanumeric character");
    }
  }

  /** Breached-password check. Production: HIBP k-anonymity (range API). */
  public interface BreachedPasswordChecker {
    /** True when the password is known to have appeared in a breach. */
    boolean isBreached(String password);
  }

  /**
   * Demo implementation: performs no check and always returns {@code false}. This is the honest gap
   * — it is a named bean, not a hidden absence, and {@link DemoUserStore} logs a warning that no
   * breached-password check is active. Do not mistake it for a check.
   */
  public static final class NoOpBreachedPasswordChecker implements BreachedPasswordChecker {
    @Override
    public boolean isBreached(String password) {
      return false;
    }
  }
}
