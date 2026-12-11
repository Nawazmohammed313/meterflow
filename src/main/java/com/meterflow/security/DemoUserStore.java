package com.meterflow.security;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Demo user store (in-memory only).
 *
 * <p>Users are seeded from {@code app.auth.demo-users} in {@code application.yml}. The tenant and
 * roles of a user come from this store — a login request cannot self-assert a tenant or a role,
 * which is what makes a stolen demo username alone useless. Passwords arrive via the environment
 * variable named by each user's {@code password-env}; they are policy-checked and bcrypt-hashed in
 * memory at startup, and the plaintext is never stored or logged. A user with no password
 * configured can only log in when passwordless demo login is explicitly enabled (see {@link
 * AuthProperties}).
 *
 * <p>Invitation-accepted users are added here too ({@link #createUser}). Nothing here is persisted:
 * a restart resets the store to the seeded users, which is the correct demo behaviour and a named
 * production gap (a real user table with encrypted MFA secrets is required before this serves real
 * users).
 */
@Component
public class DemoUserStore {

  private static final Logger log = LoggerFactory.getLogger(DemoUserStore.class);

  /** Mutable account: password hash and MFA state change after creation. */
  public static final class UserAccount {
    private final String username;
    private final String tenantId;
    private final List<String> roles;
    private final List<String> subjects;
    private volatile String passwordHash;
    private volatile String mfaSecret;
    private volatile boolean mfaEnrolled;

    UserAccount(
        String username,
        String tenantId,
        List<String> roles,
        List<String> subjects,
        String passwordHash) {
      this.username = username;
      this.tenantId = tenantId;
      this.roles = List.copyOf(roles);
      this.subjects = List.copyOf(subjects);
      this.passwordHash = passwordHash;
    }

    public String username() {
      return username;
    }

    public String tenantId() {
      return tenantId;
    }

    public List<String> roles() {
      return roles;
    }

    public List<String> subjects() {
      return subjects;
    }

    public String passwordHash() {
      return passwordHash;
    }

    public String mfaSecret() {
      return mfaSecret;
    }

    public boolean mfaEnrolled() {
      return mfaEnrolled;
    }
  }

  private final Map<String, UserAccount> users = new ConcurrentHashMap<>();
  private final PasswordEncoder passwordEncoder;
  private final PasswordPolicy.BreachedPasswordChecker breachedPasswordChecker;

    @Autowired
  public DemoUserStore(AuthProperties properties, PasswordEncoder passwordEncoder) {
    this(properties, passwordEncoder, new PasswordPolicy.NoOpBreachedPasswordChecker());
  }

  public DemoUserStore(
      AuthProperties properties,
      PasswordEncoder passwordEncoder,
      PasswordPolicy.BreachedPasswordChecker breachedPasswordChecker) {
    this.passwordEncoder = passwordEncoder;
    this.breachedPasswordChecker = breachedPasswordChecker;
    log.warn(
        "Demo user store: breached-password checking is NOT active (demo-only no-op). "
            + "Production must wire a Have I Been Pwned k-anonymity check.");
    for (AuthProperties.DemoUser demo : properties.getDemoUsers()) {
      String passwordHash = null;
      if (demo.getPasswordEnv() != null && !demo.getPasswordEnv().isBlank()) {
        String plaintext = System.getenv(demo.getPasswordEnv());
        if (plaintext != null && !plaintext.isBlank()) {
          PasswordPolicy.validate(plaintext);
          if (breachedPasswordChecker.isBreached(plaintext)) {
            throw new IllegalArgumentException(
                "demo password for user " + demo.getUsername() + " is known-breached");
          }
          passwordHash = passwordEncoder.encode(plaintext);
        } else {
          log.warn(
              "Demo user {} has no password configured (env {} unset): password login is"
                  + " unavailable for this user unless passwordless demo login is enabled.",
              demo.getUsername(),
              demo.getPasswordEnv());
        }
      }
      List<String> roles = demo.getRoles().stream().filter(Roles::isKnown).toList();
      if (roles.isEmpty()) {
        throw new IllegalArgumentException(
            "demo user " + demo.getUsername() + " has no known role configured");
      }
      users.put(
          demo.getUsername(),
          new UserAccount(
              demo.getUsername(), demo.getTenantId(), roles, demo.getSubjects(), passwordHash));
    }
  }

  public Optional<UserAccount> find(String username) {
    return Optional.ofNullable(username == null ? null : users.get(username));
  }

  /** Creates a user (invitation flow). Policy-checked and bcrypt-hashed; plaintext is not kept. */
  public UserAccount createUser(
      String username,
      String tenantId,
      List<String> roles,
      List<String> subjects,
      String plaintextPassword) {
    if (username == null || username.isBlank() || users.containsKey(username)) {
      throw new IllegalArgumentException("username is blank or already exists");
    }
    List<String> knownRoles = roles.stream().filter(Roles::isKnown).toList();
    if (knownRoles.isEmpty()) {
      throw new IllegalArgumentException("no known role supplied");
    }
    PasswordPolicy.validate(plaintextPassword);
    if (breachedPasswordChecker.isBreached(plaintextPassword)) {
      throw new IllegalArgumentException("password is known-breached");
    }
    UserAccount account =
        new UserAccount(
            username, tenantId, knownRoles, subjects, passwordEncoder.encode(plaintextPassword));
    users.put(username, account);
    return account;
  }

  public boolean passwordMatches(UserAccount account, String plaintext) {
    return account.passwordHash() != null
        && plaintext != null
        && passwordEncoder.matches(plaintext, account.passwordHash());
  }

  public void setMfaSecret(UserAccount account, String base32Secret) {
    account.mfaSecret = base32Secret;
    account.mfaEnrolled = false;
  }

  public void confirmMfaEnrolled(UserAccount account) {
    account.mfaEnrolled = true;
  }

  public void disableMfa(UserAccount account) {
    account.mfaSecret = null;
    account.mfaEnrolled = false;
  }
}
