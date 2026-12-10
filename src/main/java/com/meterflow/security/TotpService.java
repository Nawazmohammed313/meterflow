package com.meterflow.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * TOTP (RFC 6238, SHA-1, 6 digits, 30-second steps) for demo MFA.
 *
 * <p>This is a real implementation, not a stub: secrets are random 160-bit values, codes are
 * HMAC-SHA1 dynamic-truncation OTPs, and verification accepts the previous/current/next step (±30s
 * clock skew) and compares in constant time. Enrolled secrets live in {@link DemoUserStore} in
 * memory for the demo; production must store them encrypted in the database and require MFA for
 * Owner/Admin. MFA is per-user and opt-in in the demo — a user without an enrolled secret logs in
 * with password only, and that is labelled as such in the docs rather than claimed as enforced MFA.
 *
 * <p>Test vector (RFC 6238, secret ASCII {@code "12345678901234567890"}): at 59 seconds after the
 * epoch the 6-digit code is {@code 287082}. See {@code TotpServiceTest}.
 */
@Component
public class TotpService {

  private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  private static final int SECRET_BYTES = 20;
  private static final int DIGITS = 6;
  private static final long STEP_SECONDS = 30;
  private static final int WINDOW = 1;

  private final Clock clock;

  public TotpService() {
    this(Clock.systemUTC());
  }

  public TotpService(Clock clock) {
    this.clock = clock;
  }

  /** New random secret, base32-encoded (what the user stores in their authenticator app). */
  public String generateSecret() {
    byte[] bytes = new byte[SECRET_BYTES];
    new SecureRandom().nextBytes(bytes);
    return base32Encode(bytes);
  }

  /** The {@code otpauth://} URI an authenticator app scans (also shown as text). */
  public String otpauthUri(String issuer, String username, String base32Secret) {
    return "otpauth://totp/"
        + issuer
        + ":"
        + username
        + "?secret="
        + base32Secret
        + "&issuer="
        + issuer
        + "&algorithm=SHA1&digits="
        + DIGITS
        + "&period="
        + STEP_SECONDS;
  }

  /** Code for the current time (used by tests; login uses {@link #verify}). */
  public String generateCode(String base32Secret) {
    return generateCode(base32Decode(base32Secret), clock.instant());
  }

  String generateCode(byte[] secret, Instant time) {
    long counter = time.getEpochSecond() / STEP_SECONDS;
    byte[] counterBytes = new byte[8];
    for (int i = 7; i >= 0; i--) {
      counterBytes[i] = (byte) (counter & 0xff);
      counter >>= 8;
    }
    try {
      Mac mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(secret, "HmacSHA1"));
      byte[] hash = mac.doFinal(counterBytes);
      int offset = hash[hash.length - 1] & 0x0f;
      int binary =
          ((hash[offset] & 0x7f) << 24)
              | ((hash[offset + 1] & 0xff) << 16)
              | ((hash[offset + 2] & 0xff) << 8)
              | (hash[offset + 3] & 0xff);
      int code = binary % (int) Math.pow(10, DIGITS);
      return String.format("%0" + DIGITS + "d", code);
    } catch (Exception e) {
      throw new IllegalStateException("TOTP generation failed", e);
    }
  }

  /**
   * Verifies a 6-digit code against the secret, accepting the previous, current and next 30-second
   * steps. A malformed code or secret is simply {@code false} — never an exception to the caller.
   */
  public boolean verify(String code, String base32Secret) {
    return verify(code, base32Secret, clock.instant());
  }

  boolean verify(String code, String base32Secret, Instant now) {
    if (code == null || !code.matches("\\d{" + DIGITS + "}")) {
      return false;
    }
    byte[] secret;
    try {
      secret = base32Decode(base32Secret);
    } catch (IllegalArgumentException e) {
      return false;
    }
    for (int step = -WINDOW; step <= WINDOW; step++) {
      Instant candidateTime = now.plusSeconds((long) step * STEP_SECONDS);
      String expected = generateCode(secret, candidateTime);
      if (MessageDigest.isEqual(
          expected.getBytes(StandardCharsets.US_ASCII), code.getBytes(StandardCharsets.US_ASCII))) {
        return true;
      }
    }
    return false;
  }

  static String base32Encode(byte[] bytes) {
    StringBuilder out = new StringBuilder();
    int buffer = 0;
    int bitsLeft = 0;
    for (byte b : bytes) {
      buffer = (buffer << 8) | (b & 0xff);
      bitsLeft += 8;
      while (bitsLeft >= 5) {
        out.append(ALPHABET.charAt((buffer >> (bitsLeft - 5)) & 0x1f));
        bitsLeft -= 5;
      }
    }
    if (bitsLeft > 0) {
      out.append(ALPHABET.charAt((buffer << (5 - bitsLeft)) & 0x1f));
    }
    return out.toString();
  }

  static byte[] base32Decode(String encoded) {
    String clean = encoded.replace("=", "").toUpperCase();
    byte[] out = new byte[clean.length() * 5 / 8];
    int buffer = 0;
    int bitsLeft = 0;
    int index = 0;
    for (char c : clean.toCharArray()) {
      int value = ALPHABET.indexOf(c);
      if (value < 0) {
        throw new IllegalArgumentException("invalid base32 character: " + c);
      }
      buffer = (buffer << 5) | value;
      bitsLeft += 5;
      if (bitsLeft >= 8) {
        out[index++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xff);
        bitsLeft -= 8;
      }
    }
    return out;
  }
}
