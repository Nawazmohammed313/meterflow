package com.meterflow.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Refresh tokens: opaque, single-use, rotating, with reuse detection.
 *
 * <p>Lifecycle:
 *
 * <ul>
 *   <li><b>Issue:</b> login creates a refresh token (256-bit random, base64url) in a new
 *       <em>family</em> (one family = one login session / device). Only the SHA-256 hash is stored
 *       — a stolen database/backup reveals no usable token.
 *   <li><b>Rotate:</b> presenting a refresh token issues a new access token <em>and</em> a new
 *       refresh token in the same family, and the presented token is marked rotated+revoked.
 *       Replaying the old token afterwards is therefore detectable.
 *   <li><b>Reuse detection (theft signal):</b> if an already-rotated token is presented again, the
 *       whole family is revoked at once — the legitimate user's next refresh then fails too, which
 *       is the intended alarm: it means the token was copied. The event is audit-logged.
 *   <li><b>Revoke:</b> logout revokes one token; logout-all / session revoke revokes a family / all
 *       families for the user.
 * </ul>
 *
 * Sessions (families) carry the device label (truncated {@code User-Agent}) and IP so {@code GET
 * /auth/sessions} can show the user where they are signed in. In-memory for the demo; production
 * must persist this in Postgres/Redis so a restart or a second replica does not forget revocations.
 */
@Component
public class RefreshTokenStore {

  /** Thrown when a presented refresh token cannot be honoured. */
  public static final class RefreshException extends RuntimeException {
    public enum Reason {
      UNKNOWN,
      EXPIRED,
      REVOKED,
      REUSED
    }

    private final Reason reason;

    public RefreshException(Reason reason) {
      super("refresh token " + reason.name().toLowerCase());
      this.reason = reason;
    }

    public Reason reason() {
      return reason;
    }
  }

  /** A successful rotation: the grant the new tokens carry, plus the new refresh token. */
  public record Rotation(
      String username,
      String tenantId,
      List<String> roles,
      List<String> subjects,
      String familyId,
      String newRefreshToken) {}

  /** One signed-in session (family), for {@code GET /auth/sessions}. No secrets included. */
  public record SessionInfo(
      String familyId,
      String username,
      String deviceLabel,
      String ip,
      Instant createdAt,
      Instant lastUsedAt,
      Instant expiresAt) {}

  private static final class Record {
    String hashedToken;
    String familyId;
    String username;
    String tenantId;
    List<String> roles;
    List<String> subjects;
    String deviceLabel;
    String ip;
    Instant createdAt;
    Instant expiresAt;
    Instant lastUsedAt;
    boolean revoked;
    boolean rotated;
  }

  private final Map<String, Record> byHash = new ConcurrentHashMap<>();
  private final Clock clock;

  public RefreshTokenStore() {
    this(Clock.systemUTC());
  }

  public RefreshTokenStore(Clock clock) {
    this.clock = clock;
  }

  /** Creates the first refresh token of a new family. Returns the plaintext token (shown once). */
  public String create(
      String username,
      String tenantId,
      List<String> roles,
      List<String> subjects,
      String deviceLabel,
      String ip,
      Duration ttl) {
    return createInFamily(
        UUID.randomUUID().toString(), username, tenantId, roles, subjects, deviceLabel, ip, ttl);
  }

  private String createInFamily(
      String familyId,
      String username,
      String tenantId,
      List<String> roles,
      List<String> subjects,
      String deviceLabel,
      String ip,
      Duration ttl) {
    String token = TokenGenerator.randomToken();
    Record record = new Record();
    record.hashedToken = TokenGenerator.hashSha256Hex(token);
    record.familyId = familyId;
    record.username = username;
    record.tenantId = tenantId;
    record.roles = List.copyOf(roles);
    record.subjects = List.copyOf(subjects);
    record.deviceLabel = deviceLabel == null ? "" : deviceLabel;
    record.ip = ip == null ? "" : ip;
    record.createdAt = clock.instant();
    record.expiresAt = clock.instant().plus(ttl);
    record.lastUsedAt = record.createdAt;
    byHash.put(record.hashedToken, record);
    return token;
  }

  /**
   * Rotates a presented refresh token. On success the presented token is dead and the returned
   * rotation carries the replacement.
   */
  public Rotation rotate(String presentedToken, Duration ttl) {
    Record record = byHash.get(TokenGenerator.hashSha256Hex(presentedToken));
    if (record == null) {
      throw new RefreshException(RefreshException.Reason.UNKNOWN);
    }
    synchronized (record) {
      if (record.rotated || record.revoked) {
        // Replayed or revoked token: assume theft, kill the whole family.
        revokeFamily(record.familyId);
        throw new RefreshException(
            record.rotated ? RefreshException.Reason.REUSED : RefreshException.Reason.REVOKED);
      }
      if (clock.instant().isAfter(record.expiresAt)) {
        record.revoked = true;
        throw new RefreshException(RefreshException.Reason.EXPIRED);
      }
      record.rotated = true;
      record.revoked = true;
      record.lastUsedAt = clock.instant();
      String replacement =
          createInFamily(
              record.familyId,
              record.username,
              record.tenantId,
              record.roles,
              record.subjects,
              record.deviceLabel,
              record.ip,
              ttl);
      return new Rotation(
          record.username,
          record.tenantId,
          record.roles,
          record.subjects,
          record.familyId,
          replacement);
    }
  }

  /** Logout of one token. Unknown tokens are a silent no-op (no oracle). */
  public void revoke(String presentedToken) {
    Record record = byHash.get(TokenGenerator.hashSha256Hex(presentedToken));
    if (record != null) {
      record.revoked = true;
    }
  }

  public void revokeFamily(String familyId) {
    byHash.values().stream()
        .filter(r -> r.familyId.equals(familyId))
        .forEach(r -> r.revoked = true);
  }

  public void revokeAllForUser(String username) {
    byHash.values().stream()
        .filter(r -> r.username.equals(username))
        .forEach(r -> r.revoked = true);
  }

  /** Active sessions for a user (one row per family, newest token of the family). */
  public List<SessionInfo> sessionsFor(String username) {
    Instant now = clock.instant();
    return byHash.values().stream()
        .filter(r -> r.username.equals(username) && !r.revoked && now.isBefore(r.expiresAt))
        .map(
            r ->
                new SessionInfo(
                    r.familyId,
                    r.username,
                    r.deviceLabel,
                    r.ip,
                    r.createdAt,
                    r.lastUsedAt,
                    r.expiresAt))
        .sorted((a, b) -> b.createdAt().compareTo(a.createdAt()))
        .toList();
  }

  /** Revokes one family, but only if it belongs to the user (otherwise false — no leak). */
  public boolean revokeSession(String username, String familyId) {
    boolean owned =
        byHash.values().stream()
            .anyMatch(r -> r.familyId.equals(familyId) && r.username.equals(username));
    if (!owned) {
      return false;
    }
    revokeFamily(familyId);
    return true;
  }

  // Token hashing / generation live in TokenGenerator (shared with
  // ApiKeyService); only the SHA-256 hash of a token is stored.
}
