package com.meterflow.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * AuthController as a plain unit test (no Spring context): login with a bcrypt password,
 * wrong-password 401, lockout after 5 failures, MFA challenge flow, refresh rotation, and logout
 * denylisting.
 */
class AuthControllerTest {

  private AuthProperties properties;
  private DemoUserStore users;
  private DemoTokenService tokens;
  private JwtDecoder decoder;
  private AuthController controller;
  private TotpService totp;
  private InvitationStore invitationStore;

  @BeforeEach
  void setUp() {
    properties = new AuthProperties();
    properties.setIssuer("https://demo.meterflow.local");
    properties.setAudience("meterflow-api");
    properties.setDemoEnabled(true);
    properties.setDemoPasswordlessEnabled(false);
    properties.setAccessTokenTtl(Duration.ofMinutes(15));
    properties.setRefreshTokenTtl(Duration.ofDays(7));
    properties.setDemoUsers(List.of());
    DemoKeyService keys = new DemoKeyService();
    SecurityConfig config = new SecurityConfig();
    JwtEncoder encoder = config.jwtEncoder(keys);
    RevokedTokenStore revoked = new RevokedTokenStore(Clock.systemUTC());
    decoder = config.jwtDecoder(keys, properties, revoked);
    RefreshTokenStore refreshTokens = new RefreshTokenStore(Clock.systemUTC());
    tokens =
        new DemoTokenService(encoder, decoder, keys, refreshTokens, properties, Clock.systemUTC());
    users = new DemoUserStore(properties, new BCryptPasswordEncoder());
    users.createUser("demo-owner", "demo-tenant", List.of("OWNER"), List.of(), "Demo-Owner-2026!");
    totp = new TotpService();
    invitationStore = new InvitationStore();
    controller =
        new AuthController(
            properties,
            users,
            tokens,
            new LoginAttemptService(),
            totp,
            invitationStore,
            refreshTokens,
            revoked,
            new AuditLogService(),
            new TenantAuthorization(),
            new ApiKeyService(properties));
    SecurityContextHolder.clearContext();
  }

  private MockHttpServletRequest http() {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader("User-Agent", "test-agent/1.0");
    request.setRemoteAddr("127.0.0.1");
    return request;
  }

  @Test
  void loginWithCorrectPasswordIssuesTokens() {
    ResponseEntity<Map<String, Object>> res =
        controller.login(new AuthController.LoginRequest("demo-owner", "Demo-Owner-2026!"), http());
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(res.getBody()).containsKey("accessToken");
    assertThat(res.getBody()).containsKey("refreshToken");
    assertThat(res.getBody().get("tenantId")).isEqualTo("demo-tenant");
    assertThat(res.getBody().get("roles")).isEqualTo(List.of("OWNER"));
    Jwt jwt = decoder.decode((String) res.getBody().get("accessToken"));
    assertThat(jwt.getSubject()).isEqualTo("demo-owner");
  }

  @Test
  void loginWithWrongPasswordIs401AndDoesNotRevealWhetherTheUserExists() {
    ResponseEntity<Map<String, Object>> wrongPassword =
        controller.login(new AuthController.LoginRequest("demo-owner", "wrong-password"), http());
    ResponseEntity<Map<String, Object>> unknownUser =
        controller.login(new AuthController.LoginRequest("no-such-user", "wrong-password"), http());
    assertThat(wrongPassword.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(unknownUser.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(wrongPassword.getBody()).isEqualTo(unknownUser.getBody());
  }

  @Test
  void fiveFailedLoginsLockTheAccount() {
    for (int i = 0; i < 4; i++) {
      assertThat(
              controller
                  .login(new AuthController.LoginRequest("demo-owner", "wrong-password"), http())
                  .getStatusCode())
          .isEqualTo(HttpStatus.UNAUTHORIZED);
    }
    ResponseEntity<Map<String, Object>> fifth =
        controller.login(new AuthController.LoginRequest("demo-owner", "wrong-password"), http());
    assertThat(fifth.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
    // Even the right password is refused while locked.
    assertThat(
            controller
                .login(new AuthController.LoginRequest("demo-owner", "Demo-Owner-2026!"), http())
                .getStatusCode())
        .isEqualTo(HttpStatus.LOCKED);
  }

  @Test
  void mfaEnrolledUserGetsAChallengeThenTokens() {
    DemoUserStore.UserAccount user = users.find("demo-owner").orElseThrow();
    String secret = totp.generateSecret();
    users.setMfaSecret(user, secret);
    users.confirmMfaEnrolled(user);

    ResponseEntity<Map<String, Object>> login =
        controller.login(new AuthController.LoginRequest("demo-owner", "Demo-Owner-2026!"), http());
    assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(login.getBody().get("mfaRequired")).isEqualTo(true);
    assertThat(login.getBody()).doesNotContainKey("accessToken");

    String challenge = (String) login.getBody().get("challengeToken");
    ResponseEntity<Map<String, Object>> wrongCode =
        controller.mfaChallenge(
            new AuthController.MfaChallengeRequest(challenge, "000000"), http());
    assertThat(wrongCode.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

    ResponseEntity<Map<String, Object>> ok =
        controller.mfaChallenge(
            new AuthController.MfaChallengeRequest(challenge, totp.generateCode(secret)), http());
    assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(ok.getBody()).containsKey("accessToken");
  }

  @Test
  void refreshRotatesAndLogoutDenylistsTheAccessToken() {
    ResponseEntity<Map<String, Object>> login =
        controller.login(new AuthController.LoginRequest("demo-owner", "Demo-Owner-2026!"), http());
    String accessToken = (String) login.getBody().get("accessToken");
    String refreshToken = (String) login.getBody().get("refreshToken");

    ResponseEntity<Map<String, Object>> refreshed =
        controller.refresh(new AuthController.RefreshRequest(refreshToken), http());
    assertThat(refreshed.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(refreshed.getBody().get("refreshToken")).isNotEqualTo(refreshToken);

    // Replaying the rotated refresh token is a 401 (reuse detection).
    assertThat(
            controller
                .refresh(new AuthController.RefreshRequest(refreshToken), http())
                .getStatusCode())
        .isEqualTo(HttpStatus.UNAUTHORIZED);

    // Logout denylists the access token: the decoder now rejects it.
    Jwt jwt = decoder.decode(accessToken);
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    assertThat(controller.logout(new AuthController.LogoutRequest(null)).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> decoder.decode(accessToken))
        .hasMessageContaining("revoked");
  }

  @Test
  void invitationCreatesAUserWithExactlyTheInvitedRole() {
    InvitationStore.Invitation invitation =
        invitationStore.create("invited-member", "demo-tenant", List.of("MEMBER"), List.of());
    ResponseEntity<Map<String, Object>> accepted =
        controller.acceptInvitation(
            new AuthController.AcceptInvitationRequest(invitation.token(), "Demo-Pass-2026!"),
            http());
    assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(accepted.getBody().get("tenantId")).isEqualTo("demo-tenant");
    assertThat(accepted.getBody().get("roles")).isEqualTo(List.of("MEMBER"));
    // The invitation is single-use: a second accept fails.
    assertThat(
            controller
                .acceptInvitation(
                    new AuthController.AcceptInvitationRequest(
                        invitation.token(), "Demo-Pass-2026!"),
                    http())
                .getStatusCode())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
    // The invited user can now log in with the password they set.
    assertThat(
            controller
                .login(new AuthController.LoginRequest("invited-member", "Demo-Pass-2026!"), http())
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }
}
