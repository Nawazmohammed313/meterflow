/**
 * Auth for the MeterFlow dashboard.
 *
 * The Java API is an OAuth2 JWT resource server: every /api/v1/** call
 * needs a Bearer token, the tenant comes from the JWT's `tenant_id`
 * claim, and writes need the roles in the matrix (SECURITY.md).
 * Sign-in is the local demo issuer (`POST /auth/demo/login`) — demo
 * users + bcrypt passwords from the environment, 15-minute access
 * tokens, rotating refresh tokens. In production the same API
 * validates tokens from a real IdP and demo login is off.
 *
 * Token storage trade-off (documented, not hidden): tokens live in
 * `sessionStorage` (cleared when the tab closes). An XSS flaw could
 * read them, which is why access tokens live only 15 minutes and
 * refresh-token reuse is detected server-side. The production shape
 * is HttpOnly, Secure, SameSite=Strict cookies behind a same-origin
 * BFF, or a real IdP — see SECURITY.md. Never paste a production
 * token into a shared machine.
 */

export const API_BASE = process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080";

export interface DecodedJwt {
  tenant_id?: string;
  roles?: string[];
  sub?: string;
  exp?: number;
  mfa_challenge?: boolean;
  [key: string]: unknown;
}

const TOKEN_STORAGE = "meterflow-access-token";
const REFRESH_STORAGE = "meterflow-refresh-token";

export function getToken(): string | null {
  if (typeof window === "undefined") return null;
  return window.sessionStorage.getItem(TOKEN_STORAGE);
}

export function getRefreshToken(): string | null {
  if (typeof window === "undefined") return null;
  return window.sessionStorage.getItem(REFRESH_STORAGE);
}

export function setTokens(accessToken: string, refreshToken: string): void {
  window.sessionStorage.setItem(TOKEN_STORAGE, accessToken);
  window.sessionStorage.setItem(REFRESH_STORAGE, refreshToken);
}

export function clearTokens(): void {
  window.sessionStorage.removeItem(TOKEN_STORAGE);
  window.sessionStorage.removeItem(REFRESH_STORAGE);
}

export function decodeJwt(token: string): DecodedJwt | null {
  try {
    const parts = token.split(".");
    if (parts.length !== 3) return null;
    const payload = parts[1].replace(/-/g, "+").replace(/_/g, "/");
    return JSON.parse(atob(payload)) as DecodedJwt;
  } catch {
    return null;
  }
}

export function getClaims(): DecodedJwt | null {
  const token = getToken();
  return token ? decodeJwt(token) : null;
}

export function getTenantId(): string | null {
  return getClaims()?.tenant_id ?? null;
}

export function getUsername(): string | null {
  return getClaims()?.sub ?? null;
}

/** Roles from the `roles` claim. Unknown/absent roles mean no permissions. */
export function rolesFromClaims(claims: DecodedJwt | null): string[] {
  if (!claims || !Array.isArray(claims.roles)) return [];
  return claims.roles.map(String);
}

export function getRoles(): string[] {
  return rolesFromClaims(getClaims());
}

export function isOwnerRoles(roles: string[]): boolean {
  return roles.includes("OWNER");
}

/** Writes (create/cancel subscription, post ledger entry, issue invoice). */
export function canWriteRoles(roles: string[]): boolean {
  return roles.includes("OWNER") || roles.includes("ADMIN");
}

/** Operational writes: run reconciliation, ingest metering events. */
export function canRunOperationsRoles(roles: string[]): boolean {
  return roles.includes("OWNER") || roles.includes("ADMIN") || roles.includes("MEMBER");
}

export function isExpiredClaims(claims: DecodedJwt | null): boolean {
  if (!claims?.exp) return false;
  return claims.exp * 1000 <= Date.now();
}

export function isOwner(): boolean {
  return isOwnerRoles(getRoles());
}

export function canWrite(): boolean {
  return canWriteRoles(getRoles());
}

export function canRunOperations(): boolean {
  // TEMPORARY PUBLIC DEMO (sign-in removed 2026-12-10; auth to be re-added later):
  // No token means a demo operator -- ingest and other operations are allowed.
  if (!getToken()) return true;
  return canRunOperationsRoles(getRoles());
}

export function isExpired(): boolean {
  return isExpiredClaims(getClaims());
}

export interface LoginResult {
  ok: boolean;
  mfaRequired?: boolean;
  challengeToken?: string;
  error?: string;
}

/** Demo login. Returns mfaRequired when the user has TOTP enrolled. */
export async function login(username: string, password: string): Promise<LoginResult> {
  const res = await fetch(`${API_BASE}/auth/demo/login`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ username, password }),
    cache: "no-store",
  });
  const body = (await res.json().catch(() => ({}))) as {
    accessToken?: string;
    refreshToken?: string;
    mfaRequired?: boolean;
    challengeToken?: string;
    message?: string;
    error?: string;
  };
  if (!res.ok) {
    return {
      ok: false,
      error: body.message ?? body.error ?? `Sign-in failed (HTTP ${res.status}).`,
    };
  }
  if (body.mfaRequired && body.challengeToken) {
    return { ok: true, mfaRequired: true, challengeToken: body.challengeToken };
  }
  if (!body.accessToken || !body.refreshToken) {
    return { ok: false, error: "Sign-in returned no tokens." };
  }
  setTokens(body.accessToken, body.refreshToken);
  return { ok: true };
}

/** Completes the TOTP step after an mfaRequired login. */
export async function completeMfa(challengeToken: string, code: string): Promise<LoginResult> {
  const res = await fetch(`${API_BASE}/auth/demo/mfa/challenge`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ challengeToken, code }),
    cache: "no-store",
  });
  const body = (await res.json().catch(() => ({}))) as {
    accessToken?: string;
    refreshToken?: string;
    message?: string;
    error?: string;
  };
  if (!res.ok) {
    return {
      ok: false,
      error: body.message ?? body.error ?? `Verification failed (HTTP ${res.status}).`,
    };
  }
  if (!body.accessToken || !body.refreshToken) {
    return { ok: false, error: "Verification returned no tokens." };
  }
  setTokens(body.accessToken, body.refreshToken);
  return { ok: true };
}

/** Rotates the refresh token; false when the session is dead (sign in again). */
export async function refreshTokens(): Promise<boolean> {
  const refreshToken = getRefreshToken();
  if (!refreshToken) return false;
  try {
    const res = await fetch(`${API_BASE}/auth/demo/refresh`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ refreshToken }),
      cache: "no-store",
    });
    if (!res.ok) return false;
    const body = (await res.json()) as { accessToken?: string; refreshToken?: string };
    if (!body.accessToken || !body.refreshToken) return false;
    setTokens(body.accessToken, body.refreshToken);
    return true;
  } catch {
    return false;
  }
}

/** Revokes the session server-side (access token denylisted, refresh revoked), then clears. */
export async function logout(): Promise<void> {
  const token = getToken();
  const refreshToken = getRefreshToken();
  try {
    await fetch(`${API_BASE}/auth/logout`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: JSON.stringify({ refreshToken }),
      cache: "no-store",
    });
  } catch {
    // Logout is best-effort: the tokens are cleared either way.
  }
  clearTokens();
}

export async function mfaStatus(): Promise<boolean | null> {
  const token = getToken();
  if (!token) return null;
  const res = await fetch(`${API_BASE}/auth/demo/mfa/status`, {
    headers: { Authorization: `Bearer ${token}` },
    cache: "no-store",
  });
  if (!res.ok) return null;
  const body = (await res.json()) as { enrolled?: boolean };
  return body.enrolled ?? null;
}

export async function enrollMfa(): Promise<{ secret: string; otpauthUri: string } | null> {
  const token = getToken();
  if (!token) return null;
  const res = await fetch(`${API_BASE}/auth/demo/mfa/enroll`, {
    method: "POST",
    headers: { Authorization: `Bearer ${token}` },
    cache: "no-store",
  });
  if (!res.ok) return null;
  return (await res.json()) as { secret: string; otpauthUri: string };
}

export async function verifyMfa(code: string): Promise<boolean> {
  const token = getToken();
  if (!token) return false;
  const res = await fetch(`${API_BASE}/auth/demo/mfa/verify`, {
    method: "POST",
    headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
    body: JSON.stringify({ code }),
    cache: "no-store",
  });
  return res.ok;
}
