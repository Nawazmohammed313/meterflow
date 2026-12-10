# Security — meterflow

> Implemented in this codebase, tested in-repo. No security
> certifications are claimed (no SOC 2, no PCI-DSS), no production
> audit has been performed, and this is a portfolio project, not a
> production system. The most important sentence in this file:
> **meterflow now has real authentication and authorisation behind a
> local demo issuer** (see below). The demo issuer is local-only and
> is not a production IdP — the honest gaps are labelled at the end.

## Threat model

meterflow is a usage-metering service: it ingests events that later
become money (billable aggregates), and a corrupted or duplicated
event corrupts billing. The threats it is built against, in priority
order:

1. **Ingestion abuse / flooding** — one noisy or malicious client
   starving ingestion for everyone else.
2. **Duplicate / replayed events** — a retried event double-counted
   in an aggregate.
3. **Cross-subject leakage** — one subject reading or claiming
   another subject's usage.
4. **Injection** — hostile strings in ingest payloads reaching SQL.
5. **Secret leakage** — a database, Kafka or Redis credential
   committed, logged or shipped in an image.
6. **Dependency vulnerabilities** — a known CVE in a library the
   service runs.
7. **Unauthenticated / unauthorised access** — anyone on the network
   calling the API, or a valid caller acting on another subject.
   Mitigated at the API layer by the JWT resource server + RBAC +
   subject allow-list below. The remaining gap is the *demo* issuer
   (local only), not the absence of a check.

Out of scope for this codebase: DDoS defence, WAF rules, and TLS
termination — those belong to the deployment platform.

## Authentication — OAuth2 JWT resource server (implemented)

Spring Security as an OAuth2 resource server
(`security/SecurityConfig.java`, `@EnableMethodSecurity`).
Stateless: Bearer tokens only, no server sessions, no auth cookies
(so no CSRF surface on the API). Every `/api/v1/**` call requires a
valid token; unauthenticated requests get a JSON **401**.

### JWT validation

The `JwtDecoder` validates, in order: signature via JWKS, issuer,
audience, expiry with a 60-second clock skew, then the logout
denylist on the token's `jti`. One generic 401 is returned for a
missing, expired, badly signed, wrong-issuer, wrong-audience or
revoked token — the response never says which check failed.

### Demo issuer (local demo only — NOT a production IdP)

For local development the app ships a demo issuer
(`security/DemoKeyService.java`, `security/DemoTokenService.java`):

- An ephemeral RSA-2048 keypair generated per process start, never
  persisted, committed or logged. **Restarting the app invalidates
  every token.** Public key at `GET /.well-known/jwks.json`.
- Access tokens: 15 minutes, RS256, claims `iss`, `aud`, `sub`,
  `tenant_id`, `roles`, `subjects`, `jti`, `iat`, `exp`.
- A real IdP replaces it by configuration only:
  `app.auth.jwk-set-uri` (+ issuer/audience) and
  `app.auth.demo-enabled=false`. The demo login endpoints then 404.

### Demo login (local demo only)

`POST /auth/demo/login` with username + password returns an access
token + refresh token. Demo passwords come from environment
variables (one per user, e.g. `DEMO_PASSWORD_DEMO_OWNER`), are
policy-checked at startup (≥12 chars, upper, lower, digit, symbol)
and bcrypt-hashed in memory — never stored or logged in plaintext
(`security/DemoUserStore.java`, `security/PasswordPolicy.java`).
Tenant and roles come from the user record, never from the request.
A wrong password and an unknown username give the identical 401
(no user enumeration).

| User | Password (local demo default) | Role | Tenant | Subjects |
|---|---|---|---|---|
| `demo-owner` | `Demo-Owner-2026!` | OWNER | `demo-tenant` | `customer-acme` |
| `demo-admin` | `Demo-Admin-2026!` | ADMIN | `demo-tenant` | `customer-acme` |
| `demo-member` | `Demo-Member-2026!` | MEMBER | `demo-tenant` | `customer-acme` |
| `demo-reader` | `Demo-Reader-2026!` | READ_ONLY | `demo-tenant` | `customer-acme` |

Change the passwords via the `DEMO_PASSWORD_*` variables
(see `.env.example`); disable demo login outside local use.

### Refresh tokens — rotation + reuse detection (implemented)

`POST /auth/demo/refresh` exchanges a refresh token for a new pair.
Refresh tokens are opaque 256-bit random values; only their SHA-256
hash is stored, 7-day TTL, single-use rotation, one family = one
device/session. **Replaying an already-rotated token is treated as
theft: the whole family is revoked** and an audit event is written.
`POST /auth/logout` denylists the access token's `jti` until expiry
and revokes the refresh token; `POST /auth/logout-all` revokes all
families for the user. Sessions are listable and revocable:
`GET /auth/sessions`, `DELETE /auth/sessions/{familyId}` (device
label = truncated User-Agent, plus IP).

### Token lifecycle

```
            ┌─────────────┐  username+password   ┌──────────────┐
            │ demo login  │ ───────────────────▶ │ access token │
            │ /auth/demo  │                      │  15 min RS256│
            │  /login     │                      └──────┬───────┘
            └─────────────┘                             │
                   │  refresh token (opaque,            │ Bearer on
                   │  hashed, 7d, single-use)          │ every call
                   ▼                                     ▼
            ┌──────────────┐                      ┌──────────────┐
            │ /auth/demo   │  rotation: old dies │  resource    │
            │  /refresh    │ ───────────────────▶ │  server      │
            └──────────────┘  replay = family    │  validates   │
                   │          revoked (theft)     │  + RBAC +    │
                   ▼                              │  subjects    │
            ┌──────────────┐                      └──────────────┘
            │ /auth/logout │  jti denylisted
            │ /logout-all  │  until expiry
            └──────────────┘
```

### Passwords — lockout and throttling (implemented)

5 failed logins per username lock the account for 15 minutes
(further attempts get **423**); a success clears the count
(`security/LoginAttemptService.java`). On top of that, mutating
`/auth/**` requests are rate-limited per IP to 30/min
(**429** + `Retry-After`, `security/AuthRateLimitFilter.java`).
A breached-password check interface is in place
(`PasswordPolicy.BreachedPasswordChecker`) with a labelled no-op
demo implementation — production must wire a real HIBP k-anonymity
check; no live check is claimed.

### MFA / TOTP (implemented, opt-in)

Real RFC 6238 TOTP (`security/TotpService.java`: SHA-1, 6 digits,
30-second steps, ±1 step window, constant-time compare). Enrol
(`POST /auth/demo/mfa/enroll` → secret + `otpauth://` URI), verify,
and a challenge flow: an MFA-enrolled user logging in gets
`{mfaRequired: true, challengeToken}` (a 5-minute JWT authorising
nothing else), then `POST /auth/demo/mfa/challenge` exchanges a
valid code for tokens. Enrolment is per-user and opt-in in the demo;
**MFA enforcement for Owner/Admin is a named production gap, not
claimed.**

### SSO / OIDC (interface only)

The API is a resource server: it runs no browser login flow and
stores no client secret. `GET /auth/oidc/config` publishes the
configured provider (issuer, client id, scopes, discovery URL) or
reports that none is configured. **No live Google/GitHub SSO exists
or is claimed.**

## Authorisation — RBAC + subject scoping (implemented)

Roles: **OWNER > ADMIN > MEMBER > READ_ONLY**. Controllers list
every allowed role explicitly in `@PreAuthorize` (no hierarchy
bean). A token with no recognised role authenticates but is
authorised for nothing (deny by default).

### Endpoint × role matrix

| Endpoint | OWNER | ADMIN | MEMBER | READ_ONLY |
|---|:---:|:---:|:---:|:---:|
| `POST /api/v1/events` (ingest) | ✅ | ✅ | ✅ | ❌ |
| `POST /api/v1/events/batch` | ✅ | ✅ | ✅ | ❌ |
| `GET /api/v1/usage/{subject}` | ✅ | ✅ | ✅ | ✅ |
| `GET /api/v1/usage/{subject}/page` | ✅ | ✅ | ✅ | ✅ |
| `GET /api/v1/metrics` | ✅ | ✅ | ✅ | ✅ |
| `POST /api/v1/metrics` (create) | ✅ | ✅ | ❌ | ❌ |
| `GET /api/v1/entitlements/{subject}` | ✅ | ✅ | ✅ | ✅ |
| `GET /api/v1/entitlements/{subject}/ledger` | ✅ | ✅ | ✅ | ✅ |
| `POST /api/v1/entitlements/{subject}/{metric}/top-up` | ✅ | ✅ | ❌ | ❌ |
| `POST /auth/api-keys` (mint) | ✅ | ✅ | ❌ | ❌ |
| `GET /auth/api-keys` (list) | ✅ | ✅ | ❌ | ❌ |
| `POST /auth/api-keys/{id}/rotate` | ✅ | ✅ | ❌ | ❌ |
| `POST /auth/api-keys/{id}/revoke` | ✅ | ✅ | ❌ | ❌ |
| `POST /auth/admin/invitations` | ✅ | ❌ | ❌ | ❌ |
| `GET /auth/admin/audit` | ✅ | ✅ | ❌ | ❌ |
| Sessions / logout / logout-all | ✅ (own) | ✅ (own) | ✅ (own) | ✅ (own) |

Every ✅ above is additionally subject-scoped (next section) and
requires a valid token; ❌ is a 403 for an authenticated caller,
401 without a token.

### Tenant / subject scoping — the meterflow boundary

meterflow has no `tenant_id` column (see honest gaps), so the
tenant boundary is the **subject allow-list** in the token:

- A token may carry a `subjects` claim listing the subjects it may
  touch. When present and non-empty, the subject must be in it;
  when absent, only OWNER/ADMIN may proceed — a MEMBER or
  READ_ONLY token without a subject grant is denied
  (`security/TenantAuthorization.java`: `canAccessSubject`,
  `canAccessSubjects`).
- Every subject-scoped endpoint enforces it in `@PreAuthorize`
  (usage, entitlements, ledger, top-up, ingest, batch).
- **Status-code policy (no existence leak):** unauthenticated →
  401; authenticated but unauthorised (wrong role, wrong subject)
  → 403. There is no per-id lookup that could leak existence
  across tenants, so no 404-vs-403 distinction is needed here.

A token for another tenant — e.g. subjects `[customer-beta]` —
gets 403 on `customer-acme` even though the token itself is valid.
Tested: `AuthSecurityTest` (wrong-subject 403, member without a
subject grant 403) and `TenantAuthorizationTest`.

### Invitations (demo)

Owner-only `POST /auth/admin/invitations`: a 48-hour single-use
token naming username/tenant/roles/subjects, returned to the
inviter (no mail sender in the demo — production emails it).
Accept via `POST /auth/demo/accept-invitation` with a
policy-checked password; the invitee gets exactly the invited
tenant, roles and subjects.

## API keys — scoped, hashed, revocable (implemented)

The `X-Api-Key` header is now a real credential for ingestion,
not just a bucket label (`security/ApiKeyService.java`):

- **Create** (`POST /auth/api-keys`, OWNER/ADMIN, own tenant
  only): name, tenant, subjects, scopes, per-key rate limit,
  optional expiry. The secret (`mf_live_…`, 256-bit random) is
  returned **once**; only its SHA-256 hash is stored, plus a public
  prefix for identification. A stolen database reveals no key.
- **Verify:** on ingest, a presented key is hashed and checked
  against revoked/expired/scope/subject. Unknown, revoked,
  expired or wrong-scope → **401**; a key whose tenant or subjects
  disagree with the token → **403**. Every successful verification
  updates `lastUsedAt`, so stale keys are visible.
- **Rotate** (`POST /auth/api-keys/{id}/rotate`): a replacement
  with the same metadata; the old key dies immediately (no grace
  period — rotate, then update the caller).
- **Revoke** (`POST /auth/api-keys/{id}/revoke`): immediate;
  a revoked key is 401 on next use.
- **Per-key rate limits:** each key carries its own
  `rateLimitPerMinute` (default 600); the ingestion bucket is the
  key id when a key is presented, else the JWT subject — one caller
  cannot starve the others.
- The well-known demo key `demo-key-001` (already documented in
  the README/demo script) is seeded at startup when demo login is
  enabled: scope `ingest`, tenant `demo-tenant`, subjects
  `[customer-acme]`. It is a demo credential like the demo
  passwords — revoke it and mint a real key for anything else.

**A key alone authenticates nothing.** Ingest requires a JWT
Bearer token (role + subject allow-list); the key is an additional
scoped credential checked alongside it. `X-Api-Key` without a
token is still 401.

## Audit log (implemented)

`security/AuditLogService.java` — structured log lines + a bounded
in-memory ring (500), readable at `GET /auth/admin/audit`
(Owner/Admin). Covers login success/failure, lockouts, MFA
enrol/verify, refresh, refresh-reuse (theft signal), logout/session
revocation, invitations, API-key create/rotate/revoke, and
permission-denied 403s. Secrets are never logged.

## Security headers, CORS, cookies (implemented)

- CSP `default-src 'none'; frame-ancestors 'none'; base-uri 'none';
  form-action 'none'`, `X-Frame-Options: DENY`,
  `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`,
  `Permissions-Policy: camera=(), microphone=(), geolocation=()`;
  HSTS only when `app.auth.hsts-enabled` (on behind TLS, off
  locally).
- CORS allow-listed to dashboard origins only
  (`http://localhost:3000/3001/3002`), `Allow-Credentials: false`.
- Tokens live in the dashboard's `sessionStorage` (tab-scoped);
  the XSS trade-off is documented in `frontend/lib/auth.ts`.
  Production shape is HttpOnly/Secure/SameSite=Strict cookies
  behind a same-origin BFF or a real IdP.

## Rate limiting (implemented)

Redis token bucket, per caller, 600 req/min by default, enforced by
a single Lua script so concurrent requests cannot both pass on the
last token. An exhausted bucket is **429 + `Retry-After`** — never a
silent drop. The bucket is the API-key id when a key is presented,
else the JWT subject (the old `anonymous` bucket is gone — there is
no unauthenticated ingestion any more).

- When Redis is unavailable the limiter **fails open** (ingestion
  continues) — availability of metering beats strict limiting, and
  the failure is visible in logs/metrics. This is a deliberate
  trade-off, documented in `RateLimitService` and ADR-0005.
- Batches are capped at 100 events; an oversized batch is rejected
  with 400 before any event is processed or any bucket token is
  consumed.

Tested: `RateLimitServiceTest` (allow, deny, fail-open on Redis
outage), `EventIngestionControllerSecurityTest` (429 +
`Retry-After`, per-key independence, batch cap) and
`AuthSecurityTest` (revoked key 401).

## Idempotency-key abuse / replay protection (implemented)

The client-supplied `transaction_id` is the idempotency key.
Ingestion is deduped on `(transaction_id, subject)` by a Postgres
unique constraint with a Redis fast path, so retries and Kafka
redeliveries never double-count usage — verified by duplicate,
concurrent-duplicate, and end-to-end Testcontainers tests
(`IdempotentIngestionTest`, `IngestionIntegrationIT`). A replayed
event returns `DUPLICATE` with 200, never a second row. Because the
dedup key includes the subject, replaying someone else's
`transaction_id` under your own subject is a new event, not a claim
on theirs.

## Input validation (implemented)

Bean Validation on `UsageEventRequest` (`@NotBlank`, `@Size(max=128)`
on ids/subject/type, `@DecimalMin(0)` on value, `@NotNull` on
`occurred_at`): a bad event is 400, never persisted. Batch payloads
are capped at 100. Error responses are a fixed `{error, message,
timestamp}` envelope with no stack traces or internals
(`GlobalExceptionHandler`).

## Parameterized queries — no string-concatenated SQL (implemented)

All queries are Spring Data derived queries with bound parameters;
there is no string-concatenated SQL in the codebase. Tested:
`UsageEventRepositoryParameterizationTest` (classic
`' OR '1'='1` payloads match nothing; a value full of SQL
metacharacters round-trips exactly; the table survives a `DROP TABLE`
payload).

## Stripe webhooks — not applicable

meterflow takes no money and talks to no payment provider. Stripe
webhook handling (signature verification, idempotent webhooks, drift
detection) is demonstrated in centledger; see ADR-0009 for why it is
out of scope here.

## Audit trail (implemented)

Raw events and credit-ledger rows are never updated or deleted by
the app — they are the append-only audit trail any aggregate can be
reconciled against. Aggregation writes are upserts keyed by
(subject, metric, window), so re-running aggregation over the same
events converges to the same totals instead of drifting. The
auth audit log (above) adds the "who did what" layer for
authentication and authorisation decisions.

## Secrets handling (implemented)

No secrets are committed or baked into images. Database / Kafka /
Redis credentials and demo passwords come from environment variables
(`docker-compose.yml`, `application.yml` `${…}` placeholders,
`.env.example`); the demo values in compose (`meterflow`/`meterflow`,
Grafana `admin`/`admin`) and the demo passwords are local-dev only
and must be replaced before any non-local use. `.gitignore` excludes
`.env` files. The app runs as a non-root user (`meterflow`) in the
runtime image.

## Key rotation runbook

- **Demo RSA key:** ephemeral — restart the app; all tokens die.
  No action needed beyond the restart.
- **Production IdP keys:** rotate at the IdP; the resource server
  re-fetches the JWKS (standard `NimbusJwtDecoder` behaviour).
  Old access tokens expire within 15 minutes; refresh families can
  be revoked via logout-all per user.
- **API keys:** `POST /auth/api-keys/{id}/rotate`, then update the
  caller; the old key is revoked immediately. Review
  `GET /auth/api-keys` for keys whose `lastUsedAt` is stale and
  revoke them.
- **Demo passwords:** change the `DEMO_PASSWORD_*` variables and
  restart (passwords are hashed in memory at startup).

## Incident response

- **Leaked access token:** revoke the session
  (`DELETE /auth/sessions/{familyId}` or logout-all for the user);
  the access token dies with the family within 15 minutes at most.
  Check `GET /auth/admin/audit` for refresh-reuse events.
- **Leaked refresh token:** it is single-use — any use after the
  legitimate rotation triggers reuse detection and revokes the
  whole family automatically. Logout-all for the user as well.
- **Leaked API key:** `POST /auth/api-keys/{id}/revoke`
  (immediate 401), then rotate a replacement and update the
  caller. Check `lastUsedAt` to see whether the key was used.
- **Compromised account:** logout-all, change the password (demo:
  rotate the env var and restart; production: IdP password reset),
  review the audit log for invitations/keys created by that user.
- **Suspected cross-subject access:** the subject allow-list is
  enforced in `@PreAuthorize` on every subject-scoped endpoint;
  a 403 is the expected outcome and is audited. If a 200 is
  observed for a subject outside the token's allow-list, treat it
  as a bug in the allow-list, not a data problem, and report it.

## Dependency / vulnerability scanning (implemented in CI)

- **GitHub dependency review** on every pull request
  (`.github/workflows/ci.yml`) — blocks merges that introduce a known
  vulnerable dependency.
- **Dependabot** (`.github/dependabot.yml`) — weekly updates for
  Maven.
- **OWASP Dependency-Check** is the recommended local scan for the
  Java side (`mvn org.owasp:dependency-check-maven:check`); it is not
  wired into CI because it needs an NVD API key to run reliably, and
  no key is committed or required for this portfolio.

## Honest gaps (what is still demo-only or missing)

- **Demo issuer only.** No production IdP is wired; the demo issuer
  is local-only and its key is ephemeral. Wire a real IdP via
  `app.auth.jwk-set-uri` before any shared deployment.
- **No Postgres RLS.** Tenancy is the subject allow-list in the
  token plus `@PreAuthorize`, not a `tenant_id` column with RLS
  policies. That is the roadmap item (V2 migration); the pattern is
  demonstrated in the sibling project centledger.
- **In-memory auth stores.** Refresh families, revocation denylist,
  invitations, audit ring and API keys live in memory — a restart
  clears them. Production must persist them (Postgres, hashed).
- **MFA is opt-in, not enforced** for Owner/Admin.
- **No live breached-password check** (HIBP interface in place,
  no-op demo implementation).
- **No CAPTCHA** on login (a fake one would be theatre); a real
  CAPTCHA belongs in front of login in production.
- **No rate limiting on the business APIs** beyond the ingestion
  token bucket and the auth-endpoint limiter.

## Security tests

- `security/DemoTokenServiceTest` (9) — real RS256 issue/verify,
  expired/wrong-audience/wrong-issuer/tampered rejected, refresh
  rotation + replay revokes family, revoked access token rejected,
  MFA challenge token authorises nothing else.
- `security/TotpServiceTest` (5) — RFC 6238 vectors, window
  acceptance, far step rejected.
- `security/LoginAttemptServiceTest` (4) + `DemoUserStoreTest` (4)
  — lockout after 5 failures, expiry, case-insensitivity, password
  policy, bcrypt hashing, unknown roles dropped.
- `security/AuthControllerTest` (6) — login, identical 401 for
  wrong password/unknown user, 423 lockout, MFA challenge flow,
  refresh rotation + replay, logout denylist, invitation flow.
- `security/AuthSecurityTest` (9) — HTTP matrix: unauthenticated
  401, expired/invalid 401, READ_ONLY write 403, MEMBER write 403,
  wrong-subject 403, member-without-grant 403, happy paths,
  revoked API key 401, wrong-tenant key 403, security headers.
- `security/ApiKeyServiceTest` (5) — create/verify/rotate/revoke,
  expiry, wrong scope, seeded demo key, no secrets in listings.
- `security/TenantAuthorizationTest` (5) — allow-list, owner
  without grant, batch requires every subject.
- `api/EventIngestionControllerSecurityTest` (4) — 429 +
  `Retry-After`, JWT-subject bucket, per-key independence, batch cap.

Java tests were implemented but **not executed** in this build VM
(no Java/Maven/Docker here); the counts above are from the test
code, not a run. Do not treat them as passing until run.

## Queued: ledger-agent

A fourth project, ledger-agent (an AI agent for billing
operations), is queued after these three repos are live. It is a
separate service and a *client* of these APIs: it will authenticate
with its own scoped credentials, use read-only tools by default,
and any acting tool will be approval-gated with the approval id
travelling with the call and enforced server-side. No agent code
lives in this repo; see ledgerflow's `docs/adr/0012-*` for the
boundary note.

## If you deploy this beyond a laptop

1. Wire a real IdP (`app.auth.jwk-set-uri`,
   `app.auth.demo-enabled=false`) — never ship the demo issuer
   beyond localhost.
2. Replace every demo credential; use a secrets manager, not env files.
3. Enable TLS for Postgres, Kafka, and Redis, and restrict the
   Prometheus/Grafana ports to your internal network.
4. Persist the auth stores (refresh families, revocations, API
   keys) and add the `tenant_id` + RLS migration before onboarding
   a second real tenant.

## Responsible disclosure

This is a personal portfolio project, not a production service. If
you find a security issue in this code, please report it to the
repository owner (Mohammed Nawaz) rather than opening a public issue
with exploit details. No bug bounty is offered. The honest scope
above is the point: the gaps are labelled as gaps, and nothing here
claims a certification, an audit, or production readiness.
