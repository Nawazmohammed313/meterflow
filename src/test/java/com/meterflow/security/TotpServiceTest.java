package com.meterflow.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/**
 * TOTP against the RFC 6238 test vector: secret ASCII "12345678901234567890" (base32
 * GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ) gives 6-digit code 287082 at 59 seconds after the epoch.
 */
class TotpServiceTest {

  private static final String RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

  @Test
  void rfc6238TestVector() {
    TotpService totp = new TotpService(Clock.fixed(Instant.ofEpochSecond(59), ZoneOffset.UTC));
    assertThat(totp.generateCode(RFC_SECRET)).isEqualTo("287082");
  }

  @Test
  void verifyAcceptsCurrentAndAdjacentStepsOnly() {
    TotpService totp = new TotpService();
    Instant now = Instant.ofEpochSecond(59);
    assertThat(totp.verify("287082", RFC_SECRET, now)).isTrue();
    // Previous step's code (t=29 -> counter 0 -> 755224) is accepted (skew window).
    assertThat(totp.verify("755224", RFC_SECRET, now)).isTrue();
    // Next step's code (t=89 -> counter 2 -> 359152) is accepted.
    assertThat(totp.verify("359152", RFC_SECRET, now)).isTrue();
    // Two steps away is rejected.
    assertThat(totp.verify("287082", RFC_SECRET, Instant.ofEpochSecond(119))).isFalse();
  }

  @Test
  void wrongOrMalformedCodesAreRejected() {
    TotpService totp = new TotpService(Clock.fixed(Instant.ofEpochSecond(59), ZoneOffset.UTC));
    assertThat(totp.verify("000000", RFC_SECRET)).isFalse();
    assertThat(totp.verify("not-a-code", RFC_SECRET)).isFalse();
    assertThat(totp.verify(null, RFC_SECRET)).isFalse();
    assertThat(totp.verify("287082", "!!!not-base32!!!")).isFalse();
  }

  @Test
  void generatedSecretRoundTrips() {
    TotpService totp = new TotpService();
    String secret = totp.generateSecret();
    assertThat(secret).hasSize(32);
    assertThat(totp.verify(totp.generateCode(secret), secret)).isTrue();
    assertThat(totp.otpauthUri("MeterFlow", "demo-owner", secret))
        .startsWith("otpauth://totp/MeterFlow:demo-owner?secret=" + secret);
  }

  @Test
  void base32RoundTrip() {
    byte[] bytes = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    assertThat(TotpService.base32Encode(bytes)).isEqualTo(RFC_SECRET);
    assertThat(TotpService.base32Decode(RFC_SECRET)).isEqualTo(bytes);
  }
}
