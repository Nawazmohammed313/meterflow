"use client";

import { useEffect, useState } from "react";
import { api } from "@/lib/api";
import { canWrite } from "@/lib/auth";

type ApiKey = {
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

/**
 * API-key management (Owner/Admin only). Minting shows the secret
 * once — store it now, because afterwards only its hash exists.
 * Rotate replaces a key (old one dies immediately); revoke is
 * immediate too. Keys are scoped: tenant, subjects, scopes, and a
 * per-key rate limit.
 */
export default function ApiKeysPage() {
  const [keys, setKeys] = useState<ApiKey[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [newSecret, setNewSecret] = useState<string | null>(null);
  const [name, setName] = useState("");
  const [subjects, setSubjects] = useState("customer-acme");
  const [canManage, setCanManage] = useState(false);

  async function load() {
    setError(null);
    try {
      const res = await api.listApiKeys();
      setKeys(res.apiKeys);
    } catch (e) {
      setError(e instanceof Error ? e.message : "Could not load API keys.");
    }
  }

  useEffect(() => {
    setCanManage(canWrite());
    load();
  }, []);

  async function mint(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setNewSecret(null);
    try {
      const created = await api.createApiKey({
        name: name.trim() || "ingest key",
        subjects: subjects
          .split(",")
          .map((s) => s.trim())
          .filter(Boolean),
        scopes: ["ingest"],
      });
      setNewSecret(created.key);
      setName("");
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not create the key.");
    }
  }

  async function rotate(id: string) {
    setError(null);
    try {
      const rotated = await api.rotateApiKey(id);
      setNewSecret(rotated.key);
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not rotate the key.");
    }
  }

  async function revoke(id: string) {
    setError(null);
    try {
      await api.revokeApiKey(id);
      await load();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not revoke the key.");
    }
  }

  return (
    <div className="mx-auto max-w-3xl">
      <h1 className="text-2xl font-bold">API keys</h1>
      <p className="mt-1 text-sm text-slate-400">
        Scoped ingestion credentials. A key alone authenticates nothing — ingest still needs a
        signed-in JWT; the key must agree with the token on tenant and subject.
      </p>

      {!canManage ? (
        <p className="mt-4 rounded-lg border border-amber-800/60 bg-amber-950/50 p-3 text-sm text-amber-100">
          Managing keys needs the Owner or Admin role. Sign in as demo-owner or demo-admin.
        </p>
      ) : null}

      {newSecret ? (
        <div className="mt-4 rounded-lg border border-amber-800/60 bg-amber-950/50 p-3">
          <p className="text-sm font-medium">New key — shown once, store it now:</p>
          <p className="mt-1 break-all font-mono text-sm">{newSecret}</p>
        </div>
      ) : null}

      <form onSubmit={mint} className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
        <h2 className="font-semibold">Mint a key</h2>
        <label className="mt-2 block text-sm text-slate-300">
          Name
          <input
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="ingest key"
            className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
          />
        </label>
        <label className="mt-2 block text-sm text-slate-300">
          Subjects (comma-separated — the key may only ingest for these)
          <input
            value={subjects}
            onChange={(e) => setSubjects(e.target.value)}
            className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
          />
        </label>
        <button
          type="submit"
          disabled={!canManage}
          className="mt-3 rounded-md bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
        >
          Mint key
        </button>
      </form>

      {error ? (
        <p role="alert" className="mt-3 text-sm text-red-300">
          {error}
        </p>
      ) : null}

      <div className="mt-4 overflow-x-auto rounded-lg border border-slate-700/60 bg-slate-800">
        <table className="w-full text-left text-sm">
          <thead className="bg-slate-800/70 text-xs text-slate-400">
            <tr>
              <th className="px-3 py-2">Name</th>
              <th className="px-3 py-2">Prefix</th>
              <th className="px-3 py-2">Subjects</th>
              <th className="px-3 py-2">Rate/min</th>
              <th className="px-3 py-2">Last used</th>
              <th className="px-3 py-2">Status</th>
              <th className="px-3 py-2"></th>
            </tr>
          </thead>
          <tbody>
            {keys.map((k) => (
              <tr key={k.id} className="border-t border-slate-800">
                <td className="px-3 py-2">{k.name}</td>
                <td className="px-3 py-2 font-mono text-xs">{k.prefix}</td>
                <td className="px-3 py-2">{k.subjects.join(", ") || "—"}</td>
                <td className="px-3 py-2">{k.rateLimitPerMinute}</td>
                <td className="px-3 py-2">{k.lastUsedAt ?? "never"}</td>
                <td className="px-3 py-2">{k.revoked ? "revoked" : "active"}</td>
                <td className="px-3 py-2 text-right">
                  {!k.revoked ? (
                    <>
                      <button
                        onClick={() => rotate(k.id)}
                        disabled={!canManage}
                        className="mr-2 rounded-md border border-slate-600 px-2 py-1 text-xs hover:bg-slate-700/60 disabled:opacity-50"
                      >
                        Rotate
                      </button>
                      <button
                        onClick={() => revoke(k.id)}
                        disabled={!canManage}
                        className="rounded-md border border-red-700 px-2 py-1 text-xs text-red-300 hover:bg-red-900/40 disabled:opacity-50"
                      >
                        Revoke
                      </button>
                    </>
                  ) : null}
                </td>
              </tr>
            ))}
            {keys.length === 0 ? (
              <tr>
                <td colSpan={7} className="px-3 py-4 text-center text-slate-400">
                  No keys yet (the seeded demo key appears here once you sign in).
                </td>
              </tr>
            ) : null}
          </tbody>
        </table>
      </div>
    </div>
  );
}
