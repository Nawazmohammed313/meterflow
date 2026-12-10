# ADR-0013: Real authentication & authorisation (OAuth2/JWT + RBAC + scoped API keys)

Date: December 2026. Status: Accepted.

## Context

meterflow v0.1 had no authentication: the `X-Api-Key` header was a
rate-limit bucket label, not a credential, and every caller had
every capability. The honest gap was documented in `SECURITY.md`
and the README, with the intended production design named as
"the OAuth2 resource-server pattern already implemented in
centledger". This ADR records the pass that implements it here,
adapted to meterflow's shape: meterflow has no `tenant_id` column
and no per-tenant rows to isolate with RLS — its tenant boundary
is the *subject*, so the auth design is built around subject
scoping rather than row-level security.

## Decision

### OAuth2 JWT resource server (Spring Security)

- Stateless Bearer-only resource server (`security/SecurityConfig.java`,
  `@EnableMethodSecurity`): JWT validated on signature via JWKS,
  issuer, audience, expiry (60 s clock skew), then the logout
  denylist on `jti`. One generic 401, never revealing which check
  failed. `anyRequest().denyAll()`.
- Roles OWNER / ADMIN / MEMBER / READ_ONLY, listed explicitly in
  `@PreAuthorize` on every controller (no hierarchy bean). A token
  with no recognised role authenticates but is authorised for
  nothing. Endpoint × role matrix in `SECURITY.md`.

### Demo issuer (local only)

- Ephemeral RSA-2048 keypair per process start, public key at
  `/.well-known/jwks.json`; access tokens 15 min (RS256), refresh
  tokens opaque, SHA-256-hashed, 7-day TTL, single-use rotation,
  replay = whole family revoked (theft signal). Logout denylists
  the access `jti`; sessions listable/revocable.
- Demo passwords from env vars, policy-checked, bcrypt-hashed in
  memory; 5-failure / 15-minute lockout (423) + 30/min per-IP
  auth rate limit (429). TOTP (RFC 6238) enrol/verify/challenge,
  opt-in. OIDC config endpoint is interface-only.
- A real IdP replaces the demo issuer by configuration only
  (`app.auth.jwk-set-uri`, `app.auth.demo-enabled=false`).

### Subject allow-list is the tenant boundary

- The JWT carries a `subjects` claim. `TenantAuthorization`
  (`canAccessSubject` / `canAccessSubjects`) enforces it in
  `@PreAuthorize` on every subject-scoped endpoint: present and
  non-empty → subject must be in it; absent → only OWNER/ADMIN may
  proceed. Wrong subject is 403 (no existence leak is possible —
  there is no per-id lookup across subjects).
- Full Postgres RLS on a `tenant_id` column stays a roadmap item
  (V2 migration). The allow-list is the implemented boundary and
  is labelled as such in `SECURITY.md`; it is not claimed as RLS.

### Scoped API keys (ingestion credential)

- `security/ApiKeyService.java`: `mf_live_…` secrets, only SHA-256
  stored, scopes (today: `ingest`), tenant + subjects, per-key rate
  limit, expiry, `lastUsedAt`, rotate (old dies immediately) and
  revoke (immediate 401). Endpoints under `/auth/api-keys`
  (OWNER/ADMIN, own tenant only). The seeded demo key `demo-key-001`
  is a documented demo credential.
- A key alone authenticates nothing: ingest still requires a JWT.
  The key is verified alongside the token and must agree with it
  on tenant and subject. The rate-limit bucket is the key id when
  a key is presented, else the JWT subject — the old `anonymous`
  bucket is gone, because there is no unauthenticated ingestion.

### Audit, headers, CORS

- `AuditLogService` (ring of 500 + structured logs, Owner/Admin
  readable): logins, lockouts, MFA, refresh/reuse, logout,
  invitations, API-key lifecycle, 403s. Never logs secrets.
- CSP / `X-Frame-Options: DENY` / nosniff / no-referrer /
  Permissions-Policy; HSTS only behind TLS; CORS allow-listed to
  dashboard origins, credentials off. Tokens in `sessionStorage`
  (trade-off documented in `frontend/lib/auth.ts`); production
  shape is HttpOnly cookies behind a same-origin BFF or a real IdP.

## Alternatives considered

- **Full RLS now:** adding `tenant_id` + RLS policies to all four
  tables in this pass. Rejected — it is a data migration with its
  own ADR, and the subject allow-list already enforces the same
  boundary at the API layer. Kept as the V2 roadmap item.
- **API key as the only credential (keep v0.1 shape):** rejected —
  a key cannot express roles, expiry, MFA or revocation of a
  *person*; JWTs carry identity, keys carry scoped machine access.
  Both exist, each for its own job.
- **Session cookies:** rejected for the API — Bearer + stateless
  keeps the API CSRF-free; the dashboard documents the
  `sessionStorage` trade-off honestly.

## Consequences

- Every API call now needs a token; `scripts/demo.sh` and the
  README walkthrough sign in first. The dashboard gains `/login`,
  `/api-keys`, token refresh on 401, and role-gated buttons.
- The auth stores (refresh families, denylist, invitations, audit
  ring, API keys) are in-memory — a restart clears them. Persisting
  them is the production follow-up, not claimed here.
- MFA is opt-in, not enforced for Owner/Admin; no live
  breached-password check; no CAPTCHA. All labelled in `SECURITY.md`.
- Tests: 47 new security tests (`security/` package) + 4 updated
  controller tests; counts are from the test sources, not a run
  (no JVM in the build VM).
