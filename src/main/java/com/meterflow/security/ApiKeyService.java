package com.meterflow.security;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Scoped API keys for ingestion (the {@code X-Api-Key} header).
 *
 * <p>Lifecycle:
 *
 * <ul>
 *   <li><b>Create:</b> an OWNER/ADMIN mints a key ({@code POST /auth/api-keys}) with a name,
 *       scopes, tenant, subjects and an optional expiry. The secret ({@code mf_live_…}, 256-bit
 *       random) is returned <em>once</em>; only its SHA-256 hash is stored, plus a public prefix
 *       for identification. A stolen database reveals no usable key.
 *   <li><b>Verify:</b> {@link #verify} hashes the presented key and checks
 *       revoked/expired/scope/subject. Every successful verification updates {@code lastUsedAt}
 *       (best-effort, in memory) so stale keys are visible.
 *   <li><b>Rotate:</b> issues a replacement with the same metadata and revokes the old key
 *       immediately. There is no grace period — rotate, then update the caller.
 *   <li><b>Revoke:</b> immediate; a revoked key is 401 on next use.
 *   <li><b>Rate limits:</b> each key carries its own {@code rateLimitPerMinute} (default 600); the
 *       ingestion controller buckets by key id, so one key cannot starve the others.
 * </ul>
 *
 * The well-known demo key {@code demo-key-001} (already documented in this repo's README/demo
 * script) is seeded at startup when demo login is enabled: scope {@code ingest}, tenant {@code
 * demo-tenant}, subjects {@code [customer-acme]}. It is a demo credential like the demo passwords —
 * change it by revoking it and minting a real key. In-memory for the demo; production must persist
 * keys (hashed) in Postgres with the same fields.
 */
@Component
public class ApiKeyService {

  /** Metadata for one key. The secret itself is never stored or returned after creation. */
  public record ApiKeyInfo(
      String id,
      String prefix,
      String name,
      String tenantId,
      List<String> subjects,
      List<String> scopes,
      int rateLimitPerMinute,
      Instant createdAt,
      Instant expiresAt,
      Instant lastUsedAt,
      boolean revoked,
      String createdBy) {}

  /** Result of creating or rotating a key: metadata + the secret (shown once). */
  public record CreatedKey(ApiKeyInfo info, String secret) {}

  public static final String SCOPE_INGEST = "ingest";
  public static final String DEMO_KEY_VALUE = "demo-key-001";

  private static final class Record {
    String id;
    String prefix;
    String hashedSecret;
    String name;
    String tenantId;
    List<String> subjects;
    List<String> scopes;
    int rateLimitPerMinute;
    Instant createdAt;
    Instant expiresAt;
    Instant lastUsedAt;
    boolean revoked;
    String createdBy;
  }

  private final Map<String, Record> byHash = new ConcurrentHashMap<>();
  private final Map<String, Record> byId = new ConcurrentHashMap<>();
  private final Clock clock;

    @Autowired
  public ApiKeyService(AuthProperties properties) {
    this(properties, Clock.systemUTC());
  }

  public ApiKeyService(AuthProperties properties, Clock clock) {
    this.clock = clock;
    if (properties.isDemoEnabled()) {
      // Seeded demo key (documented demo credential, local only).
      // Stored hashed like every other key; the plaintext is the
      // value already published in README.md / scripts/demo.sh.
      seedDemoKey();
    }
  }

  private void seedDemoKey() {
    Record record = new Record();
    record.id = "demo-key";
    record.prefix = "mf_demo";
    record.hashedSecret = TokenGenerator.hashSha256Hex(DEMO_KEY_VALUE);
    record.name = "demo key (seeded, local demo only)";
    record.tenantId = "demo-tenant";
    record.subjects = List.of("customer-acme");
    record.scopes = List.of(SCOPE_INGEST);
    record.rateLimitPerMinute = 600;
    record.createdAt = clock.instant();
    record.expiresAt = null;
    record.createdBy = "seed";
    byHash.put(record.hashedSecret, record);
    byId.put(record.id, record);
  }

  /** Creates a key. The returned secret is shown once and never stored. */
  public CreatedKey create(
      String name,
      String tenantId,
      List<String> subjects,
      List<String> scopes,
      Integer rateLimitPerMinute,
      Instant expiresAt,
      String createdBy) {
    if (name == null || name.isBlank() || tenantId == null || tenantId.isBlank()) {
      throw new IllegalArgumentException("an API key needs a name and a tenant");
    }
    List<String> effectiveScopes =
        (scopes == null || scopes.isEmpty()) ? List.of(SCOPE_INGEST) : List.copyOf(scopes);
    String secret = "mf_live_" + TokenGenerator.randomToken();
    Record record = new Record();
    record.id = UUID.randomUUID().toString();
    record.prefix = "mf_" + secret.substring(8, 16);
    record.hashedSecret = TokenGenerator.hashSha256Hex(secret);
    record.name = name;
    record.tenantId = tenantId;
    record.subjects = subjects == null ? List.of() : List.copyOf(subjects);
    record.scopes = effectiveScopes;
    record.rateLimitPerMinute = rateLimitPerMinute == null ? 600 : rateLimitPerMinute;
    record.createdAt = clock.instant();
    record.expiresAt = expiresAt;
    record.createdBy = createdBy == null ? "" : createdBy;
    byHash.put(record.hashedSecret, record);
    byId.put(record.id, record);
    return new CreatedKey(toInfo(record), secret);
  }

  /**
   * Verifies a presented key for a scope. Empty when the key is unknown, revoked, expired, or lacks
   * the scope. Updates {@code lastUsedAt} on success.
   */
  public Optional<ApiKeyInfo> verify(String presentedKey, String requiredScope) {
    if (presentedKey == null || presentedKey.isBlank()) {
      return Optional.empty();
    }
    Record record = byHash.get(TokenGenerator.hashSha256Hex(presentedKey));
    if (record == null || record.revoked) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    if (record.expiresAt != null && now.isAfter(record.expiresAt)) {
      return Optional.empty();
    }
    if (requiredScope != null && !record.scopes.contains(requiredScope)) {
      return Optional.empty();
    }
    record.lastUsedAt = now;
    return Optional.of(toInfo(record));
  }

  /** Rotates a key: the old secret dies immediately, a new one is issued with the same metadata. */
  public Optional<CreatedKey> rotate(String id, String rotatedBy) {
    Record old = byId.get(id);
    if (old == null || old.revoked) {
      return Optional.empty();
    }
    old.revoked = true;
    byHash.remove(old.hashedSecret);
    CreatedKey created =
        create(
            old.name,
            old.tenantId,
            old.subjects,
            old.scopes,
            old.rateLimitPerMinute,
            old.expiresAt,
            rotatedBy);
    return Optional.of(created);
  }

  /** Revokes a key immediately. Returns false when the id is unknown (no oracle either way). */
  public boolean revoke(String id) {
    Record record = byId.get(id);
    if (record == null) {
      return false;
    }
    record.revoked = true;
    byHash.remove(record.hashedSecret);
    return true;
  }

  /** Metadata for all keys (never secrets), newest first. */
  public List<ApiKeyInfo> list() {
    return byId.values().stream()
        .map(this::toInfo)
        .sorted((a, b) -> b.createdAt().compareTo(a.createdAt()))
        .toList();
  }

  private ApiKeyInfo toInfo(Record record) {
    return new ApiKeyInfo(
        record.id,
        record.prefix,
        record.name,
        record.tenantId,
        record.subjects,
        record.scopes,
        record.rateLimitPerMinute,
        record.createdAt,
        record.expiresAt,
        record.lastUsedAt,
        record.revoked,
        record.createdBy);
  }

  // Token hashing / generation live in TokenGenerator (shared with
  // RefreshTokenStore); only the SHA-256 hash of a secret is stored.
}
