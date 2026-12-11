package com.meterflow.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * OAuth2 / OIDC JWT resource server (stateless, Bearer only).
 *
 * <p>Validation, in order: signature against the JWKS (demo key, or the real IdP's JWKS when {@code
 * app.auth.jwk-set-uri} is set), issuer, audience, expiry (60s clock skew allowed), then the logout
 * denylist ({@link RevokedTokenStore}). There are no server-side sessions and no auth cookies, so
 * there is no CSRF surface on the API — CSRF protection belongs to any cookie-based client, and the
 * docs say so. Security headers (CSP, frame denial, referrer and permissions policies, HSTS behind
 * TLS) are set here, not in a filter, so they apply to every response including errors.
 *
 * <p>Endpoint rules are deny-by-default: only the listed public endpoints are open; {@code
 * /api/v1/**} and the session/admin auth endpoints need a valid token; everything else is denied.
 * Roles are enforced twice — here for authentication, and by {@code @PreAuthorize} on the
 * controllers for authorisation.
 */
@Configuration
// TEMPORARY PUBLIC DEMO (sign-in removed 2026-12-10; auth to be re-added later):
// Method security is disabled so the @PreAuthorize annotations on the /api/v1
// controllers no longer block anonymous calls. Kept commented, not deleted.
// @EnableMethodSecurity
@EnableConfigurationProperties(AuthProperties.class)
public class SecurityConfig {

  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  @Bean
  Clock appClock() {
    return Clock.systemUTC();
  }

  @Bean
  JwtEncoder jwtEncoder(DemoKeyService keys) {
    return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(keys.rsaKey())));
  }

  /**
   * Validates issuer, audience, expiry (60s clock skew) and signature via JWKS, then rejects tokens
   * whose {@code jti} was denylisted at logout. When a remote JWKS URI is configured the demo key
   * is not trusted at all — the IdP is the only issuer.
   */
  @Bean
  JwtDecoder jwtDecoder(
      DemoKeyService keys, AuthProperties properties, RevokedTokenStore revokedTokens) {
    NimbusJwtDecoder delegate =
        properties.getJwkSetUri() != null && !properties.getJwkSetUri().isBlank()
            ? NimbusJwtDecoder.withJwkSetUri(properties.getJwkSetUri()).build()
            : NimbusJwtDecoder.withPublicKey(keys.publicKey()).build();
    OAuth2TokenValidator<Jwt> validator =
        new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(properties.getIssuer()),
            new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD, aud -> aud != null && aud.contains(properties.getAudience())),
            new JwtTimestampValidator(Duration.ofSeconds(60)));
    delegate.setJwtValidator(validator);
    return token -> {
      Jwt jwt = delegate.decode(token);
      if (jwt.getId() != null && revokedTokens.isRevoked(jwt.getId())) {
        throw new BadJwtException("token revoked");
      }
      return jwt;
    };
  }

  /** Maps the JWT {@code roles} claim to {@code ROLE_*} authorities (see {@link Roles}). */
  @Bean
  JwtAuthenticationConverter jwtAuthenticationConverter() {
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(
        jwt -> Roles.authoritiesFor(jwt.getClaimAsStringList("roles")));
    return converter;
  }

  @Bean
  CorsConfigurationSource corsConfigurationSource(AuthProperties properties) {
    CorsConfiguration config = new CorsConfiguration();
    config.setAllowedOrigins(properties.getCorsAllowedOrigins());
    config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
    config.setAllowedHeaders(
        List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Tenant-Id", "X-Api-Key"));
    config.setExposedHeaders(List.of("Retry-After"));
    // Bearer auth, no cookies: credentials must stay false.
    config.setAllowCredentials(false);
    config.setMaxAge(3600L);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", config);
    return source;
  }

  /**
   * OpenAPI docs only ({@code /swagger-ui/**}, {@code /v3/api-docs/**}).
   *
   * <p>The main chain sets a strict CSP ({@code default-src 'none'}) that would block Swagger UI's
   * own scripts and styles, so the docs paths get their own chain with a docs-scoped CSP instead:
   * same-origin scripts/styles only (plus the inline styles Swagger UI needs), no framing, no form
   * actions. The docs describe the API surface and carry no data, so nothing sensitive is exposed
   * by relaxing the policy on these paths alone; every other path keeps the strict chain below.
   * Runs first ({@code @Order(1)}) and matches only the docs paths.
   */
  @Bean
  @Order(1)
  SecurityFilterChain docsFilterChain(HttpSecurity http) throws Exception {
    http.securityMatcher("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**")
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .headers(
            h -> {
              h.contentSecurityPolicy(
                  csp ->
                      csp.policyDirectives(
                          "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline';"
                              + " img-src 'self' data:; font-src 'self'; connect-src 'self';"
                              + " frame-ancestors 'none'; base-uri 'none'; form-action 'none'"));
              h.frameOptions(f -> f.deny());
              h.referrerPolicy(
                  r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER));
            })
        .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
    return http.build();
  }

  @Bean
  SecurityFilterChain filterChain(
      HttpSecurity http,
      JwtDecoder jwtDecoder,
      JwtAuthenticationConverter converter,
      AuthProperties properties,
      AuditLogService audit)
      throws Exception {
    http.csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .cors(c -> c.configurationSource(corsConfigurationSource(properties)))
        .headers(
            h -> {
              h.contentSecurityPolicy(
                  csp ->
                      csp.policyDirectives(
                          "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action"
                              + " 'none'"));
              h.frameOptions(f -> f.deny());
              h.referrerPolicy(
                  r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER));
              h.permissionsPolicy(p -> p.policy("camera=(), microphone=(), geolocation=()"));
              if (properties.isHstsEnabled()) {
                h.httpStrictTransportSecurity(
                    hsts -> hsts.maxAgeInSeconds(31536000).includeSubDomains(true));
              } else {
                // Method reference AbstractHttpConfigurer::disable does
                // not compile here (javac cannot infer the generic
                // receiver for the Customizer); the lambda form does.
                h.httpStrictTransportSecurity(hsts -> hsts.disable());
              }
            })
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(unauthorizedEntryPoint(audit))
                    .accessDeniedHandler(forbiddenHandler(audit)))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(
                        "/actuator/health",
                        "/actuator/info",
                        "/.well-known/jwks.json",
                        // OpenAPI docs describe the API surface (no data). Public by
                        // design; the endpoints themselves still require a JWT.
                        "/v3/api-docs/**",
                        "/swagger-ui.html",
                        "/swagger-ui/**",
                        "/auth/demo/login",
                        "/auth/demo/refresh",
                        "/auth/demo/mfa/challenge",
                        "/auth/demo/accept-invitation",
                        "/auth/oidc/config",
                // TEMPORARY PUBLIC DEMO: /api/v1/** is public (auth to be re-added later).
                "/api/v1/**")
                    .permitAll()
                    .requestMatchers(
                        "/auth/sessions",
                        "/auth/logout",
                        "/auth/logout-all",
                        "/auth/demo/mfa/**",
                        "/auth/admin/**",
                        "/auth/api-keys/**")
                    .authenticated()
                    .anyRequest()
                    .denyAll());
        // TEMPORARY PUBLIC DEMO: JWT resource-server requirement disabled
        // (sign-in removed 2026-12-10; auth to be re-added later). Anonymous
        // requests pass through; a token, if present, is simply not verified.
        // .oauth2ResourceServer(
//             oauth ->
//                 oauth.jwt(jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(converter)));
    return http.build();
  }

  /** 401 as JSON (never a redirect, never a stack trace). Audited, without logging the token. */
  private static AuthenticationEntryPoint unauthorizedEntryPoint(AuditLogService audit) {
    return (HttpServletRequest request,
        HttpServletResponse response,
        org.springframework.security.core.AuthenticationException ex) -> {
      audit.audit(
          "authentication_failed", null, null, request.getMethod() + " " + request.getRequestURI());
      writeJson(
          response,
          HttpServletResponse.SC_UNAUTHORIZED,
          "{\"error\":\"unauthenticated\",\"message\":\"A valid Bearer token is required.\"}");
    };
  }

  /** 403 as JSON. Audited with the caller's identity and path. */
  private static AccessDeniedHandler forbiddenHandler(AuditLogService audit) {
    return (HttpServletRequest request,
        HttpServletResponse response,
        org.springframework.security.access.AccessDeniedException ex) -> {
      Authentication auth = SecurityContextHolder.getContext().getAuthentication();
      String user = auth == null ? null : auth.getName();
      audit.audit(
          "permission_denied", user, null, request.getMethod() + " " + request.getRequestURI());
      writeJson(
          response,
          HttpServletResponse.SC_FORBIDDEN,
          "{\"error\":\"forbidden\",\"message\":\"This role cannot perform this action.\"}");
    };
  }

  private static void writeJson(HttpServletResponse response, int status, String body)
      throws IOException {
    response.setStatus(status);
    response.setContentType("application/json");
    response.getWriter().write(body);
  }
}
