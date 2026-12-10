package com.meterflow.security;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Authentication / authorisation configuration for MeterFlow.
 *
 * <p>All values are local-demo defaults. Production overrides come from environment variables —
 * never from a committed file. In particular: demo login ({@code demoEnabled}) must be {@code
 * false} outside a local demo, and a real identity provider is wired by setting {@code jwkSetUri}
 * (+ {@code issuer}/{@code audience}) to the IdP's values, which makes the resource server validate
 * tokens against the IdP's JWKS instead of the demo key (see {@link SecurityConfig}).
 */
@ConfigurationProperties("app.auth")
public class AuthProperties {

  /** Issuer expected on access tokens (demo issuer unless an IdP is wired). */
  private String issuer = "https://demo.meterflow.local";

  /** Audience expected on access tokens. */
  private String audience = "meterflow-api";

  /**
   * Whether the local demo login ({@code POST /auth/demo/login}) is enabled. Demo-only: it issues
   * tokens from the in-process demo issuer. Must be {@code false} in any shared or production
   * environment, where tokens come from a real IdP instead.
   */
  private boolean demoEnabled = true;

  /**
   * Whether demo login works without a password for demo users that have no password configured.
   * Default {@code false}: a demo user with a configured password must present it. Enable only for
   * the quickest local demo; every passwordless login is audit-logged.
   */
  private boolean demoPasswordlessEnabled = false;

  /** Send Strict-Transport-Security. Off locally (plain HTTP); on behind TLS. */
  private boolean hstsEnabled = false;

  /** Browser origins allowed to call the API (Bearer auth, no cookies). */
  private List<String> corsAllowedOrigins =
      new ArrayList<>(
          List.of("http://localhost:3000", "http://localhost:3001", "http://localhost:3002"));

  /**
   * Remote JWKS URI of a real identity provider. When set, tokens are validated against it instead
   * of the demo key. Empty = demo issuer.
   */
  private String jwkSetUri = "";

  /** Short-lived access tokens: 15 minutes. */
  private Duration accessTokenTtl = Duration.ofMinutes(15);

  /** Refresh tokens: 7 days, single-use, rotated (see RefreshTokenStore). */
  private Duration refreshTokenTtl = Duration.ofDays(7);

  private Oidc oidc = new Oidc();
  private List<DemoUser> demoUsers = new ArrayList<>();

  public String getIssuer() {
    return issuer;
  }

  public void setIssuer(String issuer) {
    this.issuer = issuer;
  }

  public String getAudience() {
    return audience;
  }

  public void setAudience(String audience) {
    this.audience = audience;
  }

  public boolean isDemoEnabled() {
    return demoEnabled;
  }

  public void setDemoEnabled(boolean demoEnabled) {
    this.demoEnabled = demoEnabled;
  }

  public boolean isDemoPasswordlessEnabled() {
    return demoPasswordlessEnabled;
  }

  public void setDemoPasswordlessEnabled(boolean demoPasswordlessEnabled) {
    this.demoPasswordlessEnabled = demoPasswordlessEnabled;
  }

  public boolean isHstsEnabled() {
    return hstsEnabled;
  }

  public void setHstsEnabled(boolean hstsEnabled) {
    this.hstsEnabled = hstsEnabled;
  }

  public List<String> getCorsAllowedOrigins() {
    return corsAllowedOrigins;
  }

  public void setCorsAllowedOrigins(List<String> corsAllowedOrigins) {
    this.corsAllowedOrigins = corsAllowedOrigins;
  }

  public String getJwkSetUri() {
    return jwkSetUri;
  }

  public void setJwkSetUri(String jwkSetUri) {
    this.jwkSetUri = jwkSetUri;
  }

  public Duration getAccessTokenTtl() {
    return accessTokenTtl;
  }

  public void setAccessTokenTtl(Duration accessTokenTtl) {
    this.accessTokenTtl = accessTokenTtl;
  }

  public Duration getRefreshTokenTtl() {
    return refreshTokenTtl;
  }

  public void setRefreshTokenTtl(Duration refreshTokenTtl) {
    this.refreshTokenTtl = refreshTokenTtl;
  }

  public Oidc getOidc() {
    return oidc;
  }

  public void setOidc(Oidc oidc) {
    this.oidc = oidc;
  }

  public List<DemoUser> getDemoUsers() {
    return demoUsers;
  }

  public void setDemoUsers(List<DemoUser> demoUsers) {
    this.demoUsers = demoUsers;
  }

  /**
   * Optional OIDC / SSO provider configuration (interface only). This API is a resource server: it
   * validates bearer tokens, it does not run an authorization-code login flow and it stores no
   * client secret. Wiring a real IdP means setting {@code issuer} here (and {@code jwkSetUri}
   * above); the browser login is then a frontend-to-IdP redirect. No live Google/GitHub SSO is
   * claimed.
   */
  public static class Oidc {
    /** Issuer URL of the OIDC provider, e.g. https://accounts.google.com. Empty = none. */
    private String issuer = "";

    /** Public client id (never a secret). Empty = none. */
    private String clientId = "";

    private List<String> scopes = new ArrayList<>(List.of("openid", "profile", "email"));

    public String getIssuer() {
      return issuer;
    }

    public void setIssuer(String issuer) {
      this.issuer = issuer;
    }

    public String getClientId() {
      return clientId;
    }

    public void setClientId(String clientId) {
      this.clientId = clientId;
    }

    public List<String> getScopes() {
      return scopes;
    }

    public void setScopes(List<String> scopes) {
      this.scopes = scopes;
    }
  }

  /**
   * One seeded demo user. The password is never written here: it comes from the environment
   * variable named by {@code passwordEnv} (e.g. {@code DEMO_PASSWORD_DEMO_OWNER}), is
   * policy-checked and bcrypt-hashed in memory at startup by {@link DemoUserStore}, and is never
   * logged or persisted. A user with no password configured can only log in when passwordless demo
   * login is enabled.
   */
  public static class DemoUser {
    private String username = "";
    private String tenantId = "";
    private List<String> roles = new ArrayList<>();
    private List<String> subjects = new ArrayList<>();
    private String passwordEnv = "";

    public String getUsername() {
      return username;
    }

    public void setUsername(String username) {
      this.username = username;
    }

    public String getTenantId() {
      return tenantId;
    }

    public void setTenantId(String tenantId) {
      this.tenantId = tenantId;
    }

    public List<String> getRoles() {
      return roles;
    }

    public void setRoles(List<String> roles) {
      this.roles = roles;
    }

    public List<String> getSubjects() {
      return subjects;
    }

    public void setSubjects(List<String> subjects) {
      this.subjects = subjects;
    }

    public String getPasswordEnv() {
      return passwordEnv;
    }

    public void setPasswordEnv(String passwordEnv) {
      this.passwordEnv = passwordEnv;
    }
  }
}
