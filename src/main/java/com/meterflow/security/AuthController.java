package com.meterflow.security;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication endpoints (demo issuer) and session management.
 *
 * <p>All token issuance here is the <em>local demo issuer</em>: an ephemeral RSA key, demo users
 * from configuration, bcrypt passwords from the environment. It exists so the demo runs without an
 * IdP. Disable it ({@code app.auth.demo-enabled=false}) and wire a real IdP ({@code
 * app.auth.jwk-set-uri}) in any shared environment. Nothing in this controller ever logs or returns
 * a password, a refresh token's plaintext after issue, or a TOTP code.
 */
@RestController
@RequestMapping("/auth")
@Tag(name = "Auth (demo)")
public class AuthController {

  /** User-Agent is stored as a session device label, truncated to this length. */
  private static final int MAX_USER_AGENT_LENGTH = 128;

  /** Shared by the locked-account responses so the wording cannot drift. */
  private static final String LOCKOUT_MESSAGE =
      "Account locked after too many failed attempts — try again in 15 minutes.";

  public record LoginRequest(@NotBlank String username, String password) {}

  public record RefreshRequest(@NotBlank String refreshToken) {}

  public record LogoutRequest(String refreshToken) {}

  public record MfaChallengeRequest(@NotBlank String challengeToken, @NotBlank String code) {}

  public record MfaCodeRequest(@NotBlank String code) {}

  public record InvitationRequest(
      @NotBlank String username,
      @NotBlank String tenantId,
      List<String> roles,
      List<String> subjects) {}

  public record AcceptInvitationRequest(@NotBlank String token, @NotBlank String password) {}

  /** Mint a scoped API key. `subjects` limits which subjects the key may ingest for. */
  public record ApiKeyRequest(
      String name,
      String tenantId,
      List<String> subjects,
      List<String> scopes,
      Integer rateLimitPerMinute,
      Instant expiresAt) {}

  private final AuthProperties properties;
  private final DemoUserStore userStore;
  private final DemoTokenService tokenService;
  private final LoginAttemptService loginAttempts;
  private final TotpService totp;
  private final InvitationStore invitations;
  private final RefreshTokenStore refreshTokens;
  private final RevokedTokenStore revokedTokens;
  private final AuditLogService audit;
  private final TenantAuthorization tenantAuthorization;
  private final ApiKeyService apiKeys;

  public AuthController(
      AuthProperties properties,
      DemoUserStore userStore,
      DemoTokenService tokenService,
      LoginAttemptService loginAttempts,
      TotpService totp,
      InvitationStore invitations,
      RefreshTokenStore refreshTokens,
      RevokedTokenStore revokedTokens,
      AuditLogService audit,
      TenantAuthorization tenantAuthorization,
      ApiKeyService apiKeys) {
    this.properties = properties;
    this.userStore = userStore;
    this.tokenService = tokenService;
    this.loginAttempts = loginAttempts;
    this.totp = totp;
    this.invitations = invitations;
    this.refreshTokens = refreshTokens;
    this.revokedTokens = revokedTokens;
    this.audit = audit;
    this.tenantAuthorization = tenantAuthorization;
    this.apiKeys = apiKeys;
  }

  // ---------------------------------------------------------------- login

  @Operation(
      summary = "Sign in (demo issuer)",
      description =
          "Local demo issuer only — returns a 15-minute access token and a "
              + "rotating refresh token. Returns 404 when demo login is disabled, "
              + "423 when the account is locked, and mfaRequired + challengeToken "
              + "when the user has TOTP enrolled. Passwords are never logged or returned.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "accessToken + refreshToken (+ tenantId, roles); or mfaRequired challenge"),
    @ApiResponse(
        responseCode = "401",
        description = "Invalid username or password (generic — no user enumeration)"),
    @ApiResponse(responseCode = "404", description = "Demo login is disabled"),
    @ApiResponse(
        responseCode = "423",
        description = "Account locked after too many failed attempts"),
    @ApiResponse(responseCode = "429", description = "Too many login attempts from this client")
  })
  @PostMapping("/demo/login")
  public ResponseEntity<Map<String, Object>> login(
      @Valid @RequestBody LoginRequest req, HttpServletRequest http) {
    if (!properties.isDemoEnabled()) {
      return error(
          HttpStatus.NOT_FOUND,
          "demo_login_disabled",
          "Demo login is disabled. Sign in via the configured identity provider.");
    }
    String username = req.username() == null ? "" : req.username().trim();
    if (loginAttempts.isLocked(username)) {
      audit.audit("login_locked", username, null, "account locked after repeated failures");
      return error(HttpStatus.LOCKED, "account_locked", LOCKOUT_MESSAGE);
    }
    Optional<DemoUserStore.UserAccount> found = userStore.find(username);
    if (found.isEmpty()) {
      // Same generic failure as a wrong password: no user enumeration.
      return failedLogin(username, null, "unknown user");
    }
    DemoUserStore.UserAccount user = found.get();
    if (user.passwordHash() != null) {
      if (req.password() == null || !userStore.passwordMatches(user, req.password())) {
        return failedLogin(username, user.tenantId(), "wrong password");
      }
    } else if (!properties.isDemoPasswordlessEnabled()) {
      audit.audit("login_failed", username, user.tenantId(), "no password configured");
      return error(
          HttpStatus.UNAUTHORIZED,
          "invalid_credentials",
          "This demo user has no password configured. Set its password environment variable.");
    } else {
      audit.audit(
          "login_passwordless_bootstrap",
          username,
          user.tenantId(),
          "passwordless demo login (demo-only, enabled by configuration)");
    }
    loginAttempts.recordSuccess(username);
    if (user.mfaEnrolled()) {
      String challenge = tokenService.issueMfaChallengeToken(user);
      audit.audit("mfa_challenge_issued", username, user.tenantId(), "TOTP step required");
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("mfaRequired", true);
      body.put("challengeToken", challenge);
      return ResponseEntity.ok(body);
    }
    return issueTokensFor(user, http, "login_success", "demo login");
  }

  /**
   * Records a failed login and returns the response for it: a generic "invalid credentials" (never
   * revealing whether the username exists) or, when this failure triggered the lockout, the locked
   * response.
   */
  private ResponseEntity<Map<String, Object>> failedLogin(
      String username, String tenantId, String auditDetail) {
    boolean locked = loginAttempts.recordFailure(username);
    audit.audit("login_failed", username, tenantId, auditDetail);
    return locked
        ? lockedResponse(username)
        : error(HttpStatus.UNAUTHORIZED, "invalid_credentials", "Invalid username or password.");
  }

  /** Issues a token pair for an authenticated user and builds the login response. */
  private ResponseEntity<Map<String, Object>> issueTokensFor(
      DemoUserStore.UserAccount user,
      HttpServletRequest http,
      String auditEvent,
      String auditDetail) {
    DemoTokenService.TokenPair pair =
        tokenService.issuePair(user, deviceLabel(http), AuthRateLimitFilter.clientIp(http));
    audit.audit(auditEvent, user.username(), user.tenantId(), auditDetail);
    return ResponseEntity.ok(tokenResponse(pair, user));
  }

  // ---------------------------------------------------------------- MFA

  @Operation(
      summary = "Complete MFA sign-in with a TOTP code",
      description =
          "Exchanges a challengeToken from /auth/demo/login plus a 6-digit "
              + "TOTP code for an access + refresh token pair.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "accessToken + refreshToken (+ tenantId, roles)"),
    @ApiResponse(
        responseCode = "401",
        description = "Invalid/expired challenge token, or wrong TOTP code"),
    @ApiResponse(responseCode = "404", description = "Demo login is disabled")
  })
  @PostMapping("/demo/mfa/challenge")
  public ResponseEntity<Map<String, Object>> mfaChallenge(
      @Valid @RequestBody MfaChallengeRequest req, HttpServletRequest http) {
    if (!properties.isDemoEnabled()) {
      return error(
          HttpStatus.NOT_FOUND,
          "demo_login_disabled",
          "Demo login is disabled. Sign in via the configured identity provider.");
    }
    Jwt challenge;
    try {
      challenge = tokenService.verifyMfaChallengeToken(req.challengeToken());
    } catch (RuntimeException e) {
      return error(
          HttpStatus.UNAUTHORIZED,
          "invalid_challenge",
          "The MFA challenge token is invalid or expired — sign in again.");
    }
    Optional<DemoUserStore.UserAccount> found = userStore.find(challenge.getSubject());
    if (found.isEmpty() || !found.get().mfaEnrolled() || found.get().mfaSecret() == null) {
      return error(
          HttpStatus.UNAUTHORIZED, "invalid_challenge", "MFA is not enrolled for this user.");
    }
    DemoUserStore.UserAccount user = found.get();
    if (!totp.verify(req.code(), user.mfaSecret())) {
      audit.audit("mfa_failed", user.username(), user.tenantId(), "wrong TOTP code");
      return error(HttpStatus.UNAUTHORIZED, "invalid_code", "The verification code is incorrect.");
    }
    return issueTokensFor(user, http, "mfa_verified", "TOTP step completed");
  }

  @Operation(summary = "Whether the signed-in demo user has MFA enrolled")
  @SecurityRequirement(name = "bearerAuth")
  @GetMapping("/demo/mfa/status")
  public ResponseEntity<Map<String, Object>> mfaStatus() {
    DemoUserStore.UserAccount user = requireDemoUser();
    if (user == null) {
      return error(
          HttpStatus.BAD_REQUEST,
          "mfa_unavailable",
          "MFA enrolment is only available for demo users.");
    }
    return ResponseEntity.ok(Map.of("enrolled", user.mfaEnrolled()));
  }

  @Operation(
      summary = "Start MFA enrolment",
      description =
          "Generates a TOTP secret and returns it once, with the otpauth URI "
              + "to scan into an authenticator app. Confirm with /auth/demo/mfa/verify.")
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/demo/mfa/enroll")
  public ResponseEntity<Map<String, Object>> mfaEnroll() {
    DemoUserStore.UserAccount user = requireDemoUser();
    if (user == null) {
      return error(
          HttpStatus.BAD_REQUEST,
          "mfa_unavailable",
          "MFA enrolment is only available for demo users.");
    }
    String secret = totp.generateSecret();
    userStore.setMfaSecret(user, secret);
    audit.audit("mfa_enroll_started", user.username(), user.tenantId(), "TOTP secret generated");
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("secret", secret);
    body.put("otpauthUri", totp.otpauthUri("MeterFlow", user.username(), secret));
    body.put(
        "note",
        "Scan the otpauth URI with an authenticator app, then verify a code. "
            + "The secret is shown once — store it in the authenticator app now.");
    return ResponseEntity.ok(body);
  }

  @Operation(summary = "Confirm MFA enrolment with a TOTP code")
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/demo/mfa/verify")
  public ResponseEntity<Map<String, Object>> mfaVerify(@Valid @RequestBody MfaCodeRequest req) {
    DemoUserStore.UserAccount user = requireDemoUser();
    if (user == null || user.mfaSecret() == null) {
      return error(HttpStatus.BAD_REQUEST, "mfa_unavailable", "Enrol MFA first.");
    }
    if (!totp.verify(req.code(), user.mfaSecret())) {
      return error(HttpStatus.UNAUTHORIZED, "invalid_code", "The verification code is incorrect.");
    }
    userStore.confirmMfaEnrolled(user);
    audit.audit("mfa_enrolled", user.username(), user.tenantId(), "TOTP enrolled");
    return ResponseEntity.ok(Map.of("enrolled", true));
  }

  @Operation(summary = "Disable MFA (requires a current TOTP code)")
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/demo/mfa/disable")
  public ResponseEntity<Map<String, Object>> mfaDisable(@Valid @RequestBody MfaCodeRequest req) {
    DemoUserStore.UserAccount user = requireDemoUser();
    if (user == null || !user.mfaEnrolled() || user.mfaSecret() == null) {
      return error(HttpStatus.BAD_REQUEST, "mfa_unavailable", "MFA is not enrolled.");
    }
    if (!totp.verify(req.code(), user.mfaSecret())) {
      return error(HttpStatus.UNAUTHORIZED, "invalid_code", "The verification code is incorrect.");
    }
    userStore.disableMfa(user);
    audit.audit("mfa_disabled", user.username(), user.tenantId(), "TOTP disabled");
    return ResponseEntity.ok(Map.of("enrolled", false));
  }

  // ------------------------------------------------------- refresh / logout

  @Operation(
      summary = "Rotate a refresh token",
      description =
          "Returns a new access + refresh token pair and invalidates the old "
              + "refresh token. Presenting an already-rotated token revokes the whole "
              + "token family (reuse detection) and returns 401.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "New accessToken + refreshToken"),
    @ApiResponse(
        responseCode = "401",
        description = "Refresh token invalid, expired or already used"),
    @ApiResponse(responseCode = "404", description = "Demo login is disabled")
  })
  @PostMapping("/demo/refresh")
  public ResponseEntity<Map<String, Object>> refresh(
      @Valid @RequestBody RefreshRequest req, HttpServletRequest http) {
    if (!properties.isDemoEnabled()) {
      return error(
          HttpStatus.NOT_FOUND,
          "demo_login_disabled",
          "Demo login is disabled. Sign in via the configured identity provider.");
    }
    try {
      DemoTokenService.TokenPair pair =
          tokenService.refresh(
              req.refreshToken(), deviceLabel(http), AuthRateLimitFilter.clientIp(http));
      audit.audit("token_refreshed", null, null, "refresh token rotated");
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("accessToken", pair.accessToken());
      body.put("refreshToken", pair.refreshToken());
      body.put("tokenType", "Bearer");
      body.put("expiresIn", pair.expiresInSeconds());
      return ResponseEntity.ok(body);
    } catch (RefreshTokenStore.RefreshException e) {
      if (e.reason() == RefreshTokenStore.RefreshException.Reason.REUSED) {
        audit.audit(
            "refresh_token_reuse",
            null,
            null,
            "already-rotated refresh token presented — family revoked (possible theft)");
      }
      return error(
          HttpStatus.UNAUTHORIZED,
          "invalid_refresh_token",
          "The refresh token is invalid, expired or already used — sign in again.");
    }
  }

  @Operation(
      summary = "Sign out this session",
      description =
          "Denylists the current access token and revokes the supplied "
              + "refresh token (if any).")
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/logout")
  public ResponseEntity<Map<String, Object>> logout(
      @RequestBody(required = false) LogoutRequest req) {
    Jwt jwt = tenantAuthorization.currentJwt();
    if (jwt != null && jwt.getId() != null) {
      revokedTokens.revoke(jwt.getId(), jwt.getExpiresAt());
    }
    if (req != null && req.refreshToken() != null) {
      refreshTokens.revoke(req.refreshToken());
    }
    audit.audit(
        "logout",
        tenantAuthorization.currentUsername(),
        tenantAuthorization.currentTenantId(),
        "access token denylisted, refresh token revoked");
    return ResponseEntity.ok(Map.of("revoked", true));
  }

  @Operation(
      summary = "Sign out all sessions for the current user",
      description =
          "Denylists the current access token and revokes every refresh "
              + "token family for the user.")
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/logout-all")
  public ResponseEntity<Map<String, Object>> logoutAll() {
    String username = tenantAuthorization.currentUsername();
    Jwt jwt = tenantAuthorization.currentJwt();
    if (jwt != null && jwt.getId() != null) {
      revokedTokens.revoke(jwt.getId(), jwt.getExpiresAt());
    }
    if (username != null) {
      refreshTokens.revokeAllForUser(username);
    }
    audit.audit(
        "logout_all",
        username,
        tenantAuthorization.currentTenantId(),
        "all sessions revoked for user");
    return ResponseEntity.ok(Map.of("revoked", true));
  }

  // -------------------------------------------------------------- sessions

  @Operation(summary = "List the current user's active sessions")
  @SecurityRequirement(name = "bearerAuth")
  @GetMapping("/sessions")
  public ResponseEntity<List<RefreshTokenStore.SessionInfo>> sessions() {
    String username = tenantAuthorization.currentUsername();
    if (username == null) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
    return ResponseEntity.ok(refreshTokens.sessionsFor(username));
  }

  @Operation(
      summary = "Revoke one session (refresh token family)",
      description =
          "Returns 404 when the family id is unknown — the same 404 is "
              + "returned for another user's family, so existence is never confirmed.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Session revoked"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "404", description = "Session not found")
  })
  @SecurityRequirement(name = "bearerAuth")
  @DeleteMapping("/sessions/{familyId}")
  public ResponseEntity<Map<String, Object>> revokeSession(@PathVariable String familyId) {
    String username = tenantAuthorization.currentUsername();
    if (username == null) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
    boolean revoked = refreshTokens.revokeSession(username, familyId);
    if (!revoked) {
      // 404 either way: never confirm whether a family id exists for another user.
      return error(HttpStatus.NOT_FOUND, "not_found", "Session not found.");
    }
    audit.audit(
        "session_revoked",
        username,
        tenantAuthorization.currentTenantId(),
        "session family revoked");
    return ResponseEntity.ok(Map.of("revoked", true));
  }

  // ------------------------------------------------------------ invitations

  @Operation(
      summary = "Invite a user to a tenant (OWNER only)",
      description =
          "Creates an invitation and returns its token. Demo only: no email "
              + "is sent — in production the token is emailed to the invitee. The "
              + "token is consumed by /auth/demo/accept-invitation.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description =
            "Invitation created (invitationToken + username + tenantId + roles + expiresAt)"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks OWNER")
  })
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/admin/invitations")
  @PreAuthorize("hasAnyRole('OWNER')")
  public ResponseEntity<Map<String, Object>> invite(@Valid @RequestBody InvitationRequest req) {
    InvitationStore.Invitation invitation =
        invitations.create(
            req.username(),
            req.tenantId(),
            req.roles() == null ? List.of() : req.roles(),
            req.subjects() == null ? List.of() : req.subjects());
    audit.audit(
        "invitation_created",
        tenantAuthorization.currentUsername(),
        req.tenantId(),
        "invited " + req.username() + " with roles " + invitation.roles());
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("invitationToken", invitation.token());
    body.put("username", invitation.username());
    body.put("tenantId", invitation.tenantId());
    body.put("roles", invitation.roles());
    body.put("expiresAt", invitation.expiresAt().toString());
    body.put(
        "note",
        "Demo: no email is sent. In production this token is emailed to the "
            + "invitee; here it is returned so the demo can complete the flow.");
    return ResponseEntity.status(HttpStatus.CREATED).body(body);
  }

  @Operation(
      summary = "Accept an invitation (demo issuer)",
      description =
          "Consumes an invitation token, creates the invited user with the "
              + "invited roles, and returns an access + refresh token pair.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "User created; accessToken + refreshToken returned"),
    @ApiResponse(
        responseCode = "400",
        description = "Invitation data invalid (e.g. username already taken)"),
    @ApiResponse(responseCode = "401", description = "Invitation invalid, expired or already used"),
    @ApiResponse(responseCode = "404", description = "Demo login is disabled")
  })
  @PostMapping("/demo/accept-invitation")
  public ResponseEntity<Map<String, Object>> acceptInvitation(
      @Valid @RequestBody AcceptInvitationRequest req, HttpServletRequest http) {
    if (!properties.isDemoEnabled()) {
      return error(
          HttpStatus.NOT_FOUND,
          "demo_login_disabled",
          "Demo login is disabled. Sign in via the configured identity provider.");
    }
    Optional<InvitationStore.Invitation> invitation = invitations.consume(req.token());
    if (invitation.isEmpty()) {
      return error(
          HttpStatus.UNAUTHORIZED,
          "invalid_invitation",
          "The invitation is invalid, expired or already used.");
    }
    DemoUserStore.UserAccount user;
    try {
      user =
          userStore.createUser(
              invitation.get().username(),
              invitation.get().tenantId(),
              invitation.get().roles(),
              invitation.get().subjects(),
              req.password());
    } catch (IllegalArgumentException e) {
      return error(HttpStatus.BAD_REQUEST, "invalid_invitation", e.getMessage());
    }
    DemoTokenService.TokenPair pair =
        tokenService.issuePair(user, deviceLabel(http), AuthRateLimitFilter.clientIp(http));
    audit.audit(
        "invitation_accepted",
        user.username(),
        user.tenantId(),
        "invited user created with roles " + user.roles());
    return ResponseEntity.status(HttpStatus.CREATED).body(tokenResponse(pair, user));
  }

  // ------------------------------------------------------------- API keys

  /**
   * Mint a scoped API key. The secret is returned once, in {@code key}; afterwards only its hash
   * and metadata exist. The caller may only mint keys for their own tenant (Owner/Admin).
   */
  @Operation(
      summary = "Create a scoped API key (OWNER / ADMIN)",
      description =
          "Mints an ingestion key for a tenant: name, tenantId, subject "
              + "allow-list, scopes (e.g. ingest), per-key rate limit and optional "
              + "expiry. The secret is returned once — store it now; it is hashed "
              + "at rest and never shown again. A key alone authenticates nothing: "
              + "ingestion still needs a Bearer JWT, and the key must agree with "
              + "the token on tenant and subject.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "Key created (key secret shown once, plus id/prefix/metadata)"),
    @ApiResponse(
        responseCode = "400",
        description = "Invalid request (e.g. bad scope or rate limit)"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(
        responseCode = "403",
        description = "Caller lacks OWNER/ADMIN, or cannot create a key for another tenant")
  })
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/api-keys")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
  public ResponseEntity<Map<String, Object>> createApiKey(@RequestBody ApiKeyRequest req) {
    String tenantId =
        req.tenantId() == null ? tenantAuthorization.currentTenantId() : req.tenantId();
    if (!tenantAuthorization.isTenant(tenantId)) {
      audit.audit(
          "permission_denied",
          tenantAuthorization.currentUsername(),
          tenantAuthorization.currentTenantId(),
          "create API key for tenant " + tenantId);
      return error(HttpStatus.FORBIDDEN, "forbidden", "Cannot create a key for another tenant.");
    }
    ApiKeyService.CreatedKey created;
    try {
      created =
          apiKeys.create(
              req.name(),
              tenantId,
              req.subjects(),
              req.scopes(),
              req.rateLimitPerMinute(),
              req.expiresAt(),
              tenantAuthorization.currentUsername());
    } catch (IllegalArgumentException e) {
      return error(HttpStatus.BAD_REQUEST, "invalid_request", e.getMessage());
    }
    audit.audit(
        "api_key_created",
        tenantAuthorization.currentUsername(),
        tenantId,
        "created API key " + created.info().id() + " (" + created.info().prefix() + ")");
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("key", created.secret());
    body.put("id", created.info().id());
    body.put("prefix", created.info().prefix());
    body.put("name", created.info().name());
    body.put("tenantId", created.info().tenantId());
    body.put("subjects", created.info().subjects());
    body.put("scopes", created.info().scopes());
    body.put("rateLimitPerMinute", created.info().rateLimitPerMinute());
    body.put("note", "This is the only time the key is shown — store it now.");
    return ResponseEntity.status(HttpStatus.CREATED).body(body);
  }

  @Operation(
      summary = "List the caller's tenant's API keys (OWNER / ADMIN)",
      description =
          "Metadata only — secrets are never returned. Keys are scoped to "
              + "the caller's tenant.")
  @SecurityRequirement(name = "bearerAuth")
  @GetMapping("/api-keys")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
  public ResponseEntity<Map<String, Object>> listApiKeys() {
    String tenantId = tenantAuthorization.currentTenantId();
    List<Map<String, Object>> keys =
        apiKeys.list().stream()
            .filter(k -> tenantId == null || tenantId.equals(k.tenantId()))
            .map(
                k -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("id", k.id());
                  m.put("prefix", k.prefix());
                  m.put("name", k.name());
                  m.put("tenantId", k.tenantId());
                  m.put("subjects", k.subjects());
                  m.put("scopes", k.scopes());
                  m.put("rateLimitPerMinute", k.rateLimitPerMinute());
                  m.put("createdAt", k.createdAt() == null ? null : k.createdAt().toString());
                  m.put("expiresAt", k.expiresAt() == null ? null : k.expiresAt().toString());
                  m.put("lastUsedAt", k.lastUsedAt() == null ? null : k.lastUsedAt().toString());
                  m.put("revoked", k.revoked());
                  return m;
                })
            .toList();
    return ResponseEntity.ok(Map.of("apiKeys", keys));
  }

  @Operation(
      summary = "Rotate an API key (OWNER / ADMIN)",
      description =
          "Issues a new secret for the key id and revokes the previous "
              + "secret immediately. The new secret is returned once.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "New key secret (shown once) + id/prefix"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks OWNER or ADMIN"),
    @ApiResponse(responseCode = "404", description = "API key not found")
  })
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/api-keys/{id}/rotate")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
  public ResponseEntity<Map<String, Object>> rotateApiKey(@PathVariable String id) {
    Optional<ApiKeyService.CreatedKey> rotated =
        apiKeys.rotate(id, tenantAuthorization.currentUsername());
    if (rotated.isEmpty()) {
      return error(HttpStatus.NOT_FOUND, "not_found", "API key not found.");
    }
    audit.audit(
        "api_key_rotated",
        tenantAuthorization.currentUsername(),
        tenantAuthorization.currentTenantId(),
        "rotated API key " + id);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("key", rotated.get().secret());
    body.put("id", rotated.get().info().id());
    body.put("prefix", rotated.get().info().prefix());
    body.put(
        "note",
        "The previous key was revoked immediately. Update the caller, then store this one.");
    return ResponseEntity.ok(body);
  }

  @Operation(
      summary = "Revoke an API key (OWNER / ADMIN)",
      description =
          "Revokes the key immediately; in-flight callers with that key "
              + "start failing with 401.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Key revoked"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks OWNER or ADMIN"),
    @ApiResponse(responseCode = "404", description = "API key not found")
  })
  @SecurityRequirement(name = "bearerAuth")
  @PostMapping("/api-keys/{id}/revoke")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
  public ResponseEntity<Map<String, Object>> revokeApiKey(@PathVariable String id) {
    boolean revoked = apiKeys.revoke(id);
    if (!revoked) {
      return error(HttpStatus.NOT_FOUND, "not_found", "API key not found.");
    }
    audit.audit(
        "api_key_revoked",
        tenantAuthorization.currentUsername(),
        tenantAuthorization.currentTenantId(),
        "revoked API key " + id);
    return ResponseEntity.ok(Map.of("revoked", true));
  }

  // ------------------------------------------------------------- audit / OIDC

  @Operation(
      summary = "Recent audit events (OWNER / ADMIN)",
      description =
          "The last 100 audited auth events (logins, MFA, invitations, "
              + "API key operations, revocations).")
  @SecurityRequirement(name = "bearerAuth")
  @GetMapping("/admin/audit")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
  public ResponseEntity<List<AuditLogService.AuditEvent>> auditLog() {
    return ResponseEntity.ok(audit.recent(100));
  }

  @Operation(
      summary = "OIDC configuration (public)",
      description =
          "Issuer, client id, scopes, discovery URL and JWKS URI for the "
              + "configured IdP — or the demo issuer when no IdP is wired. Interface "
              + "only: this API does not run a browser SSO flow and stores no client secret.")
  @GetMapping("/oidc/config")
  public ResponseEntity<Map<String, Object>> oidcConfig() {
    AuthProperties.Oidc oidc = properties.getOidc();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("issuer", oidc.getIssuer().isBlank() ? properties.getIssuer() : oidc.getIssuer());
    body.put("clientId", oidc.getClientId());
    body.put("scopes", oidc.getScopes());
    body.put(
        "discoveryUrl",
        oidc.getIssuer().isBlank() ? null : oidc.getIssuer() + "/.well-known/openid-configuration");
    body.put(
        "jwksUri",
        properties.getJwkSetUri().isBlank()
            ? "/.well-known/jwks.json (demo issuer)"
            : properties.getJwkSetUri());
    body.put("demoIssuer", properties.getJwkSetUri().isBlank());
    body.put(
        "note",
        "Interface only: this API validates bearer tokens; it does not run a "
            + "browser SSO login flow and stores no client secret. Wire a real IdP by setting "
            + "app.auth.jwk-set-uri / issuer / audience and disabling demo login.");
    return ResponseEntity.ok(body);
  }

  // ---------------------------------------------------------------- helpers

  private Map<String, Object> tokenResponse(
      DemoTokenService.TokenPair pair, DemoUserStore.UserAccount user) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("accessToken", pair.accessToken());
    body.put("refreshToken", pair.refreshToken());
    body.put("tokenType", "Bearer");
    body.put("expiresIn", pair.expiresInSeconds());
    body.put("tenantId", user.tenantId());
    body.put("roles", user.roles());
    return body;
  }

  private ResponseEntity<Map<String, Object>> lockedResponse(String username) {
    audit.audit("login_locked", username, null, "account locked after repeated failures");
    return error(HttpStatus.LOCKED, "account_locked", LOCKOUT_MESSAGE);
  }

  private DemoUserStore.UserAccount requireDemoUser() {
    String username = tenantAuthorization.currentUsername();
    return username == null ? null : userStore.find(username).orElse(null);
  }

  private static String deviceLabel(HttpServletRequest http) {
    String agent = http.getHeader("User-Agent");
    if (agent == null) {
      return "";
    }
    return agent.length() > MAX_USER_AGENT_LENGTH
        ? agent.substring(0, MAX_USER_AGENT_LENGTH)
        : agent;
  }

  private static ResponseEntity<Map<String, Object>> error(
      HttpStatus status, String code, String message) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("error", code);
    body.put("message", message);
    body.put("timestamp", Instant.now().toString());
    return ResponseEntity.status(status).body(body);
  }
}
