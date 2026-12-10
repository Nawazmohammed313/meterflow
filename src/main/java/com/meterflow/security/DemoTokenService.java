package com.meterflow.security;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.JwsHeader;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/**
 * Issues and validates the demo issuer's tokens.
 *
 * <p>Access tokens: RS256 JWTs, 15 minutes, claims {@code iss}, {@code aud}, {@code sub}
 * (username), {@code tenant_id}, {@code roles}, {@code subjects} (when non-empty) and {@code jti}.
 * The {@code jti} is what logout denylists (see {@link RevokedTokenStore}). Refresh tokens are
 * opaque and live in {@link RefreshTokenStore} (hashed, rotating, reuse-detecting). MFA challenge
 * tokens are 5-minute JWTs with {@code mfa_challenge: true} and no roles — they authorise nothing
 * except completing the TOTP step.
 */
@Component
public class DemoTokenService {

  public record TokenPair(String accessToken, String refreshToken, long expiresInSeconds) {}

  private final JwtEncoder encoder;
  private final JwtDecoder decoder;
  private final DemoKeyService keys;
  private final RefreshTokenStore refreshTokens;
  private final AuthProperties properties;
  private final Clock clock;

  public DemoTokenService(
      JwtEncoder encoder,
      JwtDecoder decoder,
      DemoKeyService keys,
      RefreshTokenStore refreshTokens,
      AuthProperties properties,
      Clock clock) {
    this.encoder = encoder;
    this.decoder = decoder;
    this.keys = keys;
    this.refreshTokens = refreshTokens;
    this.properties = properties;
    this.clock = clock;
  }

  public TokenPair issuePair(DemoUserStore.UserAccount user, String deviceLabel, String ip) {
    String accessToken =
        issueAccessToken(user.username(), user.tenantId(), user.roles(), user.subjects());
    String refreshToken =
        refreshTokens.create(
            user.username(),
            user.tenantId(),
            user.roles(),
            user.subjects(),
            deviceLabel,
            ip,
            properties.getRefreshTokenTtl());
    return new TokenPair(accessToken, refreshToken, properties.getAccessTokenTtl().getSeconds());
  }

  public String issueAccessToken(
      String username, String tenantId, List<String> roles, List<String> subjects) {
    Instant now = clock.instant();
    JwtClaimsSet.Builder claims =
        JwtClaimsSet.builder()
            .issuer(properties.getIssuer())
            .subject(username)
            .audience(List.of(properties.getAudience()))
            .issuedAt(now)
            .expiresAt(now.plus(properties.getAccessTokenTtl()))
            .id(UUID.randomUUID().toString())
            .claim("tenant_id", tenantId)
            .claim("roles", List.copyOf(roles));
    if (subjects != null && !subjects.isEmpty()) {
      claims.claim("subjects", List.copyOf(subjects));
    }
    return encoder
        .encode(
            JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId(keys.keyId()).build(),
                claims.build()))
        .getTokenValue();
  }

  /** Rotates a refresh token and issues a fresh pair for the grant it carries. */
  public TokenPair refresh(String presentedRefreshToken, String deviceLabel, String ip) {
    RefreshTokenStore.Rotation rotation =
        refreshTokens.rotate(presentedRefreshToken, properties.getRefreshTokenTtl());
    String accessToken =
        issueAccessToken(
            rotation.username(), rotation.tenantId(), rotation.roles(), rotation.subjects());
    return new TokenPair(
        accessToken, rotation.newRefreshToken(), properties.getAccessTokenTtl().getSeconds());
  }

  /** Short-lived token authorising only the MFA TOTP step (5 minutes, no roles). */
  public String issueMfaChallengeToken(DemoUserStore.UserAccount user) {
    Instant now = clock.instant();
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .issuer(properties.getIssuer())
            .subject(user.username())
            .audience(List.of(properties.getAudience()))
            .issuedAt(now)
            .expiresAt(now.plusSeconds(300))
            .id(UUID.randomUUID().toString())
            .claim("tenant_id", user.tenantId())
            .claim("mfa_challenge", true)
            .build();
    return encoder
        .encode(
            JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId(keys.keyId()).build(), claims))
        .getTokenValue();
  }

  /** Validates an MFA challenge token (issuer, audience, expiry, signature, denylist). */
  public Jwt verifyMfaChallengeToken(String token) {
    Jwt jwt = decoder.decode(token);
    Boolean challenge = jwt.getClaim("mfa_challenge");
    if (!Boolean.TRUE.equals(challenge)) {
      throw new IllegalArgumentException("not an MFA challenge token");
    }
    return jwt;
  }
}
