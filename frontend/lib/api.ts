import { clearTokens, getToken, getRefreshToken, refreshTokens } from "./auth";
import type {
  AggregatedUsage,
  BillableMetric,
  CreditLedgerEntry,
  Entitlement,
  IngestionResult,
  UsageEventRequest,
} from "./types";

const BASE = process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080";
/** Default rate limit (requests/minute per API key) from application.yml. */
export const RATE_LIMIT_PER_MINUTE = 600;

/**
 * API key handling. The `X-Api-Key` header is a *scoped ingestion
 * credential* (hashed at rest, revocable, per-key rate limit —
 * manage keys at `/api-keys`), sent alongside the JWT Bearer token.
 * TEMPORARY PUBLIC DEMO (2026-12-10): sign-in is removed for now, so ingest currently works without a JWT; the key is optional. The key
 * is kept in sessionStorage — never in a committed file — and can
 * also be supplied via NEXT_PUBLIC_METERFLOW_API_KEY.
 */
const KEY_STORAGE = "meterflow-api-key";

export function getApiKey(): string {
  if (typeof window === "undefined") return process.env.NEXT_PUBLIC_METERFLOW_API_KEY ?? "";
  return (
    window.sessionStorage.getItem(KEY_STORAGE) ?? process.env.NEXT_PUBLIC_METERFLOW_API_KEY ?? ""
  );
}

export function setApiKey(key: string): void {
  window.sessionStorage.setItem(KEY_STORAGE, key);
}

export function clearApiKey(): void {
  window.sessionStorage.removeItem(KEY_STORAGE);
}

/** Metadata for an API key as returned by GET /auth/api-keys (never a secret). */
export type ApiKeySummary = {
  id: string;
  prefix: string;
  name: string;
  tenantId: string;
  subjects: string[];
  scopes: string[];
  rateLimitPerMinute: number;
  createdAt: string | null;
  expiresAt: string | null;
  lastUsedAt: string | null;
  revoked: boolean;
};

export class ApiError extends Error {
  status: number;
  retryAfterSeconds: number | null;
  constructor(path: string, status: number, retryAfterSeconds: number | null = null) {
    super(
      status === 401
        ? `API ${path} needs a sign-in (HTTP 401). Sign in again — your token may have expired or been revoked.`
        : status === 403
          ? `API ${path} is not allowed for your role or subject (HTTP 403).`
          : status === 429
            ? `API ${path} rate-limited (HTTP 429). Retry after ${retryAfterSeconds ?? 1}s, or use a different API key.`
            : `API ${path} failed: HTTP ${status}`,
    );
    this.status = status;
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const doFetch = async () => {
    const headers: Record<string, string> = { "Content-Type": "application/json" };
    const token = getToken();
    if (token) headers["Authorization"] = `Bearer ${token}`;
    const key = getApiKey();
    if (key) headers["X-Api-Key"] = key;
    return fetch(`${BASE}${path}`, {
      ...init,
      headers: { ...headers, ...(init?.headers as Record<string, string> | undefined) },
      cache: "no-store",
    });
  };
  let res = await doFetch();
  // Expired access token: rotate the refresh token once and retry.
  // (TEMPORARY PUBLIC DEMO: if the refresh fails, the 401 just surfaces as an
  // error below — the user is NOT sent to /login. Auth to be re-added later.)
  if (res.status === 401 && getRefreshToken()) {
    const refreshed = await refreshTokens();
    if (refreshed) {
      res = await doFetch();
    }
  }
  // TEMPORARY PUBLIC DEMO (sign-in removed 2026-12-10; auth to be re-added later):
  // A 401 no longer clears the session or sends the user to /login -- the API is
  // public for now, so a 401 just surfaces as an error below.
  // if (res.status === 401 && typeof window !== "undefined") {
  //   clearTokens();
  //   if (!window.location.pathname.startsWith("/login")) {
  //     window.location.href = "/login";
  //   }
  // }
  if (!res.ok) {
    const retryAfter = res.headers.get("Retry-After");
    throw new ApiError(path, res.status, retryAfter ? Number(retryAfter) : null);
  }
  if (res.status === 204) return undefined as T;
  return res.json() as Promise<T>;
}

/** Last 429 seen by this browser session, for the rate-limit status card. */
let lastRateLimit: { at: string; retryAfterSeconds: number | null } | null = null;
export function getLastRateLimit() {
  return lastRateLimit;
}
function noteRateLimit(err: unknown): void {
  if (err instanceof ApiError && err.status === 429) {
    lastRateLimit = { at: new Date().toISOString(), retryAfterSeconds: err.retryAfterSeconds };
  }
}

export const api = {
  health: () => request<{ status: string }>("/actuator/health"),
  metrics: async () => {
    try {
      return await request<BillableMetric[]>("/api/v1/metrics");
    } catch (err) {
      noteRateLimit(err);
      throw err;
    }
  },
  createMetric: (metric: {
    name: string;
    description?: string;
    aggregationType: string;
    unit?: string;
  }) =>
    request<BillableMetric>("/api/v1/metrics", { method: "POST", body: JSON.stringify(metric) }),
  usage: async (subject: string, metric: string, window: string, from: string, to: string) => {
    try {
      return await request<AggregatedUsage[]>(
        `/api/v1/usage/${encodeURIComponent(subject)}?metric=${encodeURIComponent(metric)}&window=${window}&from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`,
      );
    } catch (err) {
      noteRateLimit(err);
      throw err;
    }
  },
  entitlements: (subject: string) =>
    request<Entitlement[]>(`/api/v1/entitlements/${encodeURIComponent(subject)}`),
  creditLedger: (subject: string) =>
    request<CreditLedgerEntry[]>(`/api/v1/entitlements/${encodeURIComponent(subject)}/ledger`),
  topUp: (subject: string, metric: string, amount: number) =>
    request<Entitlement>(
      `/api/v1/entitlements/${encodeURIComponent(subject)}/${encodeURIComponent(metric)}/top-up`,
      {
        method: "POST",
        body: JSON.stringify({ amount }),
      },
    ),
  listApiKeys: () => request<{ apiKeys: ApiKeySummary[] }>("/auth/api-keys"),
  createApiKey: (body: { name: string; subjects: string[]; scopes: string[] }) =>
    request<{ key: string; id: string; prefix: string }>("/auth/api-keys", {
      method: "POST",
      body: JSON.stringify(body),
    }),
  rotateApiKey: (id: string) =>
    request<{ key: string; id: string }>(`/auth/api-keys/${encodeURIComponent(id)}/rotate`, {
      method: "POST",
    }),
  revokeApiKey: (id: string) =>
    request<{ revoked: boolean }>(`/auth/api-keys/${encodeURIComponent(id)}/revoke`, {
      method: "POST",
    }),
  ingest: async (event: UsageEventRequest) => {
    try {
      return await request<IngestionResult>("/api/v1/events", {
        method: "POST",
        body: JSON.stringify(event),
      });
    } catch (err) {
      noteRateLimit(err);
      throw err;
    }
  },
};
export { BASE as apiBaseUrl };
