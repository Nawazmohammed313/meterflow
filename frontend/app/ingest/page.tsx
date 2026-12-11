"use client";

import { useEffect, useState } from "react";
import { canRunOperations } from "@/lib/auth";
import { api, ApiError } from "@/lib/api";
import type { IngestionResult } from "@/lib/types";
import { DEMO_SUBJECTS } from "@/lib/types";
import StatusBadge from "@/components/StatusBadge";

/**
 * Ingest form: posts one usage event to POST /api/v1/events with the
 * X-Api-Key header. The result shows ACCEPTED (202), DUPLICATE (200 —
 * same transaction_id seen before, not counted again), or 429 with the
 * Retry-After the API returned. Recent submissions are kept in this
 * tab only: there is no GET /events endpoint in v0.1, so the API
 * cannot list past events — use the aggregates (/usage) for history.
 */
export default function IngestPage() {
  const [transactionId, setTransactionId] = useState(`txn-demo-${Date.now().toString(36)}`);
  const [subject, setSubject] = useState(DEMO_SUBJECTS[0]);
  const [type, setType] = useState("api_calls");
  const [value, setValue] = useState("42");
  const [result, setResult] = useState<IngestionResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [sending, setSending] = useState(false);
  // TEMPORARY PUBLIC DEMO (sign-in removed 2026-12-10; auth to be re-added later):
  // Role-based UI is off — canRunOperations() treats a visitor with no token
  // as a demo operator, so the ingest button is always shown for now.
  const [canIngest, setCanIngest] = useState(false);
  useEffect(() => {
    setCanIngest(canRunOperations());
  }, []);
  const [history, setHistory] = useState<
    { at: string; result: IngestionResult | null; error: string | null }[]
  >([]);

  async function submit(e: React.FormEvent, resendSameId = false) {
    e.preventDefault();
    setError(null);
    setResult(null);
    setSending(true);
    const txId = resendSameId
      ? (history[0]?.result?.transactionId ?? transactionId)
      : transactionId;
    try {
      const res = await api.ingest({
        transaction_id: txId,
        subject,
        type,
        value: Number(value),
        occurred_at: new Date().toISOString(),
        properties: { source: "meterflow-dashboard" },
      });
      setResult(res);
      setHistory((h) =>
        [{ at: new Date().toISOString(), result: res, error: null }, ...h].slice(0, 10),
      );
    } catch (err) {
      const msg =
        err instanceof ApiError && err.status === 429
          ? `Rate limited (HTTP 429). Retry after ${err.retryAfterSeconds ?? 1}s, or use a different API key.`
          : err instanceof Error
            ? err.message
            : String(err);
      setError(msg);
      setHistory((h) =>
        [{ at: new Date().toISOString(), result: null, error: msg }, ...h].slice(0, 10),
      );
    } finally {
      setSending(false);
    }
  }

  return (
    <div>
      <h1 className="text-2xl font-bold">Ingest a usage event</h1>
      <p className="mt-1 text-sm text-slate-400">
        POST /api/v1/events. The <code>transaction_id</code> is the idempotency key: re-sending the
        same id returns DUPLICATE and is not counted again.
      </p>
      <form
        onSubmit={(e) => submit(e)}
        className="mt-4 grid max-w-xl gap-3 rounded-lg border border-slate-700/60 bg-slate-800 p-4"
      >
        <label className="text-sm text-slate-300">
          transaction_id
          <input
            value={transactionId}
            onChange={(e) => setTransactionId(e.target.value)}
            required
            className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm font-mono"
          />
        </label>
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <label className="text-sm text-slate-300">
            Subject
            <select
              value={subject}
              onChange={(e) => setSubject(e.target.value)}
              className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
            >
              {DEMO_SUBJECTS.map((s) => (
                <option key={s} value={s}>
                  {s}
                </option>
              ))}
            </select>
          </label>
          <label className="text-sm text-slate-300">
            Metric (type)
            <select
              value={type}
              onChange={(e) => setType(e.target.value)}
              className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
            >
              {["api_calls", "tokens_used", "active_seats"].map((m) => (
                <option key={m} value={m}>
                  {m}
                </option>
              ))}
            </select>
          </label>
        </div>
        <label className="text-sm text-slate-300">
          Value
          <input
            type="number"
            min="0"
            step="any"
            value={value}
            onChange={(e) => setValue(e.target.value)}
            required
            className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
          />
        </label>
        <div className="flex flex-wrap gap-3">
          <button
            type="submit"
            disabled={sending || !canIngest}
            title={canIngest ? undefined : "Requires the Owner, Admin or Member role"}
            className="rounded-md bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
          >
            {sending ? "Sending…" : "Ingest event"}
          </button>
          <button
            type="button"
            onClick={(e) => submit(e, true)}
            disabled={sending || history.length === 0 || !canIngest}
            title={canIngest ? undefined : "Requires the Owner, Admin or Member role"}
            className="rounded-md border border-slate-600 bg-slate-800 px-3 py-1.5 text-sm hover:bg-slate-700/60 disabled:opacity-50"
          >
            Re-send last transaction_id (duplicate demo)
          </button>
        </div>
        {!canIngest ? (
          <p className="mt-3 text-xs text-slate-400">
            Your role cannot ingest events (Owner, Admin or Member required). Sign in as demo-owner,
            demo-admin or demo-member.
          </p>
        ) : null}
      </form>
      {result ? (
        <div
          role="status"
          className="mt-4 rounded-lg border border-emerald-800/60 bg-emerald-950/50 p-4 text-sm text-emerald-200"
        >
          <p className="break-words font-semibold">
            <StatusBadge status={result.status} /> {result.transactionId}
          </p>
          <p className="mt-1">
            {result.status === "ACCEPTED" &&
              "Accepted and counted (202). Check /usage — the hourly aggregate for this subject/metric now includes it."}
            {result.status === "DUPLICATE" &&
              "Duplicate — the same transaction_id + subject was already recorded, so this was not counted again (200)."}
            {result.status === "FAILED" &&
              "The event failed validation or processing and was not counted."}
          </p>
        </div>
      ) : null}
      {error ? (
        <p
          role="alert"
          className="mt-4 rounded-lg border border-red-800/60 bg-red-950/50 p-4 text-sm text-red-200"
        >
          {error}
        </p>
      ) : null}
      {history.length > 0 ? (
        <div className="mt-6">
          <h2 className="font-semibold">Submissions in this tab</h2>
          <p className="text-xs text-slate-500">
            Kept in browser memory only — the API has no event-list endpoint.
          </p>
          <ul className="mt-2 space-y-2">
            {history.map((h, i) => (
              <li
                key={`${h.at}-${i}`}
                className="break-words rounded-lg border border-slate-700/60 bg-slate-800 p-3 text-sm"
              >
                <span className="text-slate-400">{h.at.slice(11, 19)}</span>{" "}
                {h.result ? (
                  <>
                    <StatusBadge status={h.result.status} />{" "}
                    <span className="break-all font-mono text-xs">{h.result.transactionId}</span> (
                    {h.result.subject} / {h.result.metric})
                  </>
                ) : (
                  <span className="text-red-300">{h.error}</span>
                )}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </div>
  );
}
