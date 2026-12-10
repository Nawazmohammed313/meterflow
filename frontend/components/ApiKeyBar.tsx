"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { clearApiKey, getApiKey, setApiKey } from "@/lib/api";
import { getRoles, getTenantId, getUsername, logout } from "@/lib/auth";

/**
 * Signed-in state + API-key control. The JWT (from /login) is the
 * identity; the `X-Api-Key` header is a scoped ingestion credential
 * sent alongside it — not a substitute for sign-in. The key is stored
 * in sessionStorage (cleared when the tab closes). The seeded demo
 * key from scripts/demo.sh is a local-dev placeholder; manage real
 * keys at /api-keys and never commit one.
 */
export default function ApiKeyBar() {
  const [key, setKey] = useState("");
  const [saved, setSaved] = useState(false);
  const [username, setUsername] = useState<string | null>(null);
  const [tenantId, setTenantId] = useState<string | null>(null);
  const [roles, setRoles] = useState<string[]>([]);

  useEffect(() => {
    const existing = getApiKey();
    setKey(existing);
    setSaved(existing.length > 0);
    setUsername(getUsername());
    setTenantId(getTenantId());
    setRoles(getRoles());
  }, []);

  return (
    <div className="border-b border-blue-800/60 bg-blue-950/50">
      <div className="mx-auto flex max-w-6xl flex-wrap items-center gap-2 px-4 py-2">
        {username ? (
          <>
            <span className="text-xs font-medium text-blue-100">
              Signed in as {username} · {tenantId} · {roles.join(", ") || "no roles"}
            </span>
            <Link
              href="/api-keys"
              className="rounded-md border border-blue-700 bg-slate-800 px-2 py-1 text-xs hover:bg-blue-900/50"
            >
              API keys
            </Link>
            <button
              onClick={async () => {
                await logout();
                window.location.href = "/login";
              }}
              className="rounded-md border border-blue-700 bg-slate-800 px-2 py-1 text-xs hover:bg-blue-900/50"
            >
              Sign out
            </button>
          </>
        ) : (
          <>
            <span className="text-xs text-blue-100">
              Not signed in — the API needs a Bearer token (demo issuer, local only).
            </span>
            <Link
              href="/login"
              className="rounded-md bg-blue-600 px-2 py-1 text-xs font-medium text-white hover:bg-blue-700"
            >
              Sign in
            </Link>
          </>
        )}
        <label htmlFor="api-key" className="text-xs font-medium text-blue-100">
          API key (X-Api-Key header):
        </label>
        <input
          id="api-key"
          type="password"
          value={key}
          autoComplete="off"
          onChange={(e) => {
            setKey(e.target.value);
            setSaved(false);
          }}
          placeholder="demo key from scripts/demo.sh"
          className="w-full min-w-0 rounded-md border border-blue-800/60 px-2 py-1 text-xs sm:w-64"
        />
        <button
          onClick={() => {
            setApiKey(key);
            setSaved(true);
          }}
          className="rounded-md bg-blue-600 px-2 py-1 text-xs font-medium text-white hover:bg-blue-700"
        >
          Save for this tab
        </button>
        <button
          onClick={() => {
            clearApiKey();
            setKey("");
            setSaved(false);
          }}
          className="rounded-md border border-blue-700 bg-slate-800 px-2 py-1 text-xs hover:bg-blue-900/50"
        >
          Clear
        </button>
        <span className="text-xs text-blue-200">
          {saved
            ? "Key saved in this tab only (sessionStorage)."
            : "No key saved — ingest uses the JWT subject as its rate-limit bucket."}
        </span>
      </div>
    </div>
  );
}
