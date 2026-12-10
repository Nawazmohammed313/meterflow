package com.meterflow.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Shared token primitives for {@link ApiKeyService} and {@link RefreshTokenStore}.
 *
 * <p>Both stores keep only the SHA-256 hash of a secret — a stolen database reveals no usable token
 * or API key — and both mint 256-bit secrets from {@link SecureRandom}. The two identical {@code
 * hash}/{@code randomToken} copies that used to live in each class were one fix drifting out of
 * sync away from a real bug, so they live here now (Sonar duplication fix, Dec 2026).
 *
 * <p>{@code SHA-256} is guaranteed present on every JDK, so the {@link NoSuchAlgorithmException}
 * branch is defensive only; it is still narrowed to that one checked exception rather than a broad
 * {@code catch (Exception ...)}.
 */
final class TokenGenerator {

  private TokenGenerator() {}

  /** SHA-256 hex of a secret. Only the hash is ever stored. */
  static String hashSha256Hex(String secret) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  /** A fresh 256-bit secret, base64url-encoded (no padding). */
  static String randomToken() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
