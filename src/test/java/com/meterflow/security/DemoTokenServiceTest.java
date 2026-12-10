package com.meterflow.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.meterflow.security.RefreshTokenStore.RefreshException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;

/**
 * Token lifecycle, tested with the real encoder/decoder (real RS256 signatures, real JWKS-backed
 * validation): issue/verify, issuer + audience + expiry enforcement, refresh rotation,
 * replayed-refresh family revocation, and logout denylisting of access tokens.
 */
class DemoTokenServiceTest {

  private DemoKeyService keys;
  private AuthProperties properties;
  private RevokedTokenStore revoked;
  private RefreshTokenStore refreshTokens;
  private DemoTokenService tokens;
  private JwtDecoder decoder;

  @BeforeEach
  void setUp() {
    keys = new DemoKeyService();
    properties = new AuthProperties();
    properties.setIssuer("https://demo.meterflow.local");
    properties.setAudience("meterflow-api");
    properties.setAccessTokenTtl(Duration.ofMinutes(15));
    properties.setRefreshTokenTtl(Duration.ofDays(7));
    revoked = new RevokedTokenStore(Clock.systemUTC());
    refreshTokens = new RefreshTokenStore(Clock.systemUTC());
    SecurityConfig config = new SecurityConfig();
    JwtEncoder encoder = config.jwtEncoder(keys);
    decoder = config.jwtDecoder(keys, properties, revoked);
    tokens =
        new DemoTokenService(encoder, decoder, keys, refreshTokens, properties, Clock.systemUTC());
  }

  private DemoUserStore.UserAccount owner() {
    return new DemoUserStore.UserAccount(
        "demo-owner", "demo-tenant", List.of("OWNER"), List.of(), null);
  }

  @Test
  void issuedTokenValidatesWithExpectedClaims() {
    DemoTokenService.TokenPair pair = tokens.issuePair(owner(), "test-agent", "127.0.0.1");
    Jwt jwt = decoder.decode(pair.accessToken());
    assertThat(jwt.getIssuer().toString()).isEqualTo("https://demo.meterflow.local");
    assertThat(jwt.getAudience()).contains("meterflow-api");
    assertThat(jwt.getSubject()).isEqualTo("demo-owner");
    assertThat(jwt.getClaimAsString("tenant_id")).isEqualTo("demo-tenant");
    assertThat(jwt.getClaimAsStringList("roles")).containsExactly("OWNER");
    assertThat(jwt.getId()).isNotBlank();
    assertThat(pair.expiresInSeconds()).isEqualTo(900);
    assertThat(pair.refreshToken()).isNotBlank();
  }

  @Test
  void expiredTokenIsRejected() {
    properties.setAccessTokenTtl(Duration.ofSeconds(-60));
    String token =
        tokens.issueAccessToken("demo-owner", "demo-tenant", List.of("OWNER"), List.of());
    assertThatThrownBy(() -> decoder.decode(token)).hasMessageContaining("expired");
  }

  @Test
  void wrongAudienceIsRejected() {
    String token =
        tokens.issueAccessToken("demo-owner", "demo-tenant", List.of("OWNER"), List.of());
    AuthProperties otherAudience = new AuthProperties();
    otherAudience.setIssuer("https://demo.meterflow.local");
    otherAudience.setAudience("someone-else-api");
    JwtDecoder strictDecoder = new SecurityConfig().jwtDecoder(keys, otherAudience, revoked);
    assertThatThrownBy(() -> strictDecoder.decode(token)).hasMessageContaining("aud");
  }

  @Test
  void wrongIssuerIsRejected() {
    String token =
        tokens.issueAccessToken("demo-owner", "demo-tenant", List.of("OWNER"), List.of());
    AuthProperties otherIssuer = new AuthProperties();
    otherIssuer.setIssuer("https://evil.example.invalid");
    otherIssuer.setAudience("meterflow-api");
    JwtDecoder strictDecoder = new SecurityConfig().jwtDecoder(keys, otherIssuer, revoked);
    assertThatThrownBy(() -> strictDecoder.decode(token)).hasMessageContaining("iss");
  }

  @Test
  void tamperedTokenIsRejected() {
    DemoTokenService.TokenPair pair = tokens.issuePair(owner(), "test-agent", "127.0.0.1");
    String tampered = pair.accessToken().substring(0, pair.accessToken().length() - 2) + "AA";
    assertThatThrownBy(() -> decoder.decode(tampered)).isNotNull();
  }

  @Test
  void refreshRotatesAndOldRefreshTokenIsDead() {
    DemoTokenService.TokenPair first = tokens.issuePair(owner(), "test-agent", "127.0.0.1");
    DemoTokenService.TokenPair second =
        tokens.refresh(first.refreshToken(), "test-agent", "127.0.0.1");
    assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());
    assertThat(decoder.decode(second.accessToken()).getSubject()).isEqualTo("demo-owner");
    // The presented token is single-use: it cannot be rotated again.
    assertThatThrownBy(() -> tokens.refresh(first.refreshToken(), "test-agent", "127.0.0.1"))
        .isInstanceOf(RefreshException.class);
  }

  @Test
  void replayedRefreshTokenRevokesTheWholeFamily() {
    DemoTokenService.TokenPair first = tokens.issuePair(owner(), "test-agent", "127.0.0.1");
    DemoTokenService.TokenPair second =
        tokens.refresh(first.refreshToken(), "test-agent", "127.0.0.1");
    // Attacker replays the already-rotated token: reuse is detected.
    assertThatThrownBy(() -> tokens.refresh(first.refreshToken(), "test-agent", "127.0.0.1"))
        .isInstanceOf(RefreshException.class)
        .satisfies(
            e ->
                assertThat(((RefreshException) e).reason())
                    .isEqualTo(RefreshException.Reason.REUSED));
    // The family is now revoked: even the legitimate newest token is dead.
    assertThatThrownBy(() -> tokens.refresh(second.refreshToken(), "test-agent", "127.0.0.1"))
        .isInstanceOf(RefreshException.class);
  }

  @Test
  void revokedAccessTokenIsRejectedByTheDecoder() {
    DemoTokenService.TokenPair pair = tokens.issuePair(owner(), "test-agent", "127.0.0.1");
    Jwt jwt = decoder.decode(pair.accessToken());
    revoked.revoke(jwt.getId(), jwt.getExpiresAt());
    assertThatThrownBy(() -> decoder.decode(pair.accessToken())).hasMessageContaining("revoked");
  }

  @Test
  void mfaChallengeTokenAuthorisesOnlyTheMfaStep() {
    String challenge = tokens.issueMfaChallengeToken(owner());
    Jwt jwt = tokens.verifyMfaChallengeToken(challenge);
    assertThat(jwt.getSubject()).isEqualTo("demo-owner");
    assertThat((Boolean) jwt.getClaim("mfa_challenge")).isEqualTo(true);
    // A normal access token is not a challenge token.
    DemoTokenService.TokenPair pair = tokens.issuePair(owner(), "test-agent", "127.0.0.1");
    assertThatThrownBy(() -> tokens.verifyMfaChallengeToken(pair.accessToken()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
