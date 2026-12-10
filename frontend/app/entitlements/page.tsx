"use client";

import { useCallback, useEffect, useState } from "react";
import { canWrite } from "@/lib/auth";
import DataTable from "@/components/DataTable";
import { ErrorState, Loading, RefreshButton } from "@/components/State";
import StatusBadge from "@/components/StatusBadge";
import { api } from "@/lib/api";
import { DEMO_SUBJECTS, formatNumber } from "@/lib/types";
import { useApi } from "@/lib/useApi";

export default function EntitlementsPage() {
  const [subject, setSubject] = useState(DEMO_SUBJECTS[0]);
  const [lookup, setLookup] = useState(DEMO_SUBJECTS[0]);
  const [topUpMetric, setTopUpMetric] = useState("api_calls");
  const [topUpAmount, setTopUpAmount] = useState("10");
  const [topUpMsg, setTopUpMsg] = useState<string | null>(null);
  const [topUpError, setTopUpError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  // Top-ups need OWNER or ADMIN (API enforces it too — 403).
  const [canTopUp, setCanTopUp] = useState(false);
  useEffect(() => {
    setCanTopUp(canWrite());
  }, []);
  const fetchAll = useCallback(async () => {
    const [entitlements, ledger] = await Promise.all([
      api.entitlements(lookup),
      api.creditLedger(lookup),
    ]);
    return { entitlements, ledger };
  }, [lookup]);
  const { data, error, loading, refresh } = useApi(fetchAll, [lookup]);

  async function topUp(e: React.FormEvent) {
    e.preventDefault();
    setTopUpMsg(null);
    setTopUpError(null);
    setSaving(true);
    try {
      const updated = await api.topUp(lookup, topUpMetric, Number(topUpAmount));
      setTopUpMsg(
        `Topped up ${topUpMetric} by ${topUpAmount}. New credit balance: ${formatNumber(updated.creditBalance)}.`,
      );
      refresh();
    } catch (err) {
      setTopUpError(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  }

  return (
    <div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">Entitlements &amp; credits</h1>
          <p className="mt-1 text-sm text-slate-400">
            Included units, overage price, prepaid credit balance, and the append-only credit
            ledger.
          </p>
        </div>
        <RefreshButton onClick={refresh} />
      </div>
      <form
        className="mt-4 flex flex-wrap gap-3"
        onSubmit={(e) => {
          e.preventDefault();
          setLookup(subject);
        }}
      >
        <select
          value={subject}
          onChange={(e) => setSubject(e.target.value)}
          aria-label="Subject"
          className="rounded-md border border-slate-600 px-3 py-1.5 text-sm"
        >
          {DEMO_SUBJECTS.map((s) => (
            <option key={s} value={s}>
              {s}
            </option>
          ))}
        </select>
        <input
          value={subject}
          onChange={(e) => setSubject(e.target.value)}
          placeholder="or type a subject"
          aria-label="Subject (type a custom value)"
          className="w-full min-w-0 rounded-md border border-slate-600 px-3 py-1.5 text-sm sm:w-auto"
        />
        <button
          type="submit"
          className="rounded-md bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700"
        >
          Look up
        </button>
      </form>
      {loading ? <Loading label="Loading entitlements…" /> : null}
      {error ? <ErrorState error={error} onRetry={refresh} /> : null}
      {!loading && !error && data ? (
        <>
          {data.entitlements.length === 0 ? (
            <p className="mt-4 rounded-lg border border-dashed border-slate-600 bg-slate-800 p-4 text-sm text-slate-400">
              No entitlements for {lookup}.
            </p>
          ) : (
            <div className="mt-4 grid gap-4 lg:grid-cols-3">
              {data.entitlements.map((e) => (
                <div key={e.metricName} className="rounded-lg border border-slate-700/60 bg-slate-800 p-4">
                  <p className="font-medium">{e.metricName}</p>
                  <p className="mt-2 text-sm text-slate-300">
                    Included: {formatNumber(e.includedUnits)} / period
                  </p>
                  <p className="text-sm text-slate-300">
                    Overage:{" "}
                    {e.overagePricePerUnit == null ? "—" : `$${e.overagePricePerUnit} / unit`}
                  </p>
                  <p className="text-sm text-slate-300">
                    Credit balance: <strong>{formatNumber(e.creditBalance)}</strong>
                  </p>
                  <p className="mt-1 text-xs text-slate-500">
                    Period {e.periodStart.slice(0, 10)} → {e.periodEnd.slice(0, 10)}
                  </p>
                </div>
              ))}
            </div>
          )}
          <h2 className="mt-8 text-lg font-semibold">Credit ledger</h2>
          <p className="text-sm text-slate-400">
            Balance = sum of entries. Overage with exhausted credits is flagged OVERAGE_EXCEEDED,
            never silently dropped.
          </p>
          <DataTable
            rows={data.ledger}
            emptyMessage="No credit ledger entries for this subject yet."
            columns={[
              { header: "When", render: (l) => l.createdAt.replace("T", " ").slice(0, 19) },
              { header: "Metric", render: (l) => l.metricName },
              { header: "Type", render: (l) => <StatusBadge status={l.type} /> },
              { header: "Amount", render: (l) => formatNumber(l.amount) },
              { header: "Balance after", render: (l) => formatNumber(l.balanceAfter) },
              {
                header: "Reference",
                render: (l) =>
                  l.referenceTransactionId ? (
                    <span className="font-mono text-xs">{l.referenceTransactionId}</span>
                  ) : (
                    "—"
                  ),
              },
            ]}
          />
        </>
      ) : null}
      <form onSubmit={topUp} className="mt-6 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
        <h2 className="font-semibold">Top up credits</h2>
        <div className="mt-3 flex flex-wrap gap-3">
          <select
            value={topUpMetric}
            onChange={(e) => setTopUpMetric(e.target.value)}
            aria-label="Metric to top up"
            className="rounded-md border border-slate-600 px-3 py-1.5 text-sm"
          >
            {["api_calls", "tokens_used", "active_seats"].map((m) => (
              <option key={m} value={m}>
                {m}
              </option>
            ))}
          </select>
          <input
            type="number"
            min="0.0001"
            step="any"
            value={topUpAmount}
            onChange={(e) => setTopUpAmount(e.target.value)}
            required
            aria-label="Top-up amount"
            className="w-32 rounded-md border border-slate-600 px-3 py-1.5 text-sm"
          />
          <button
            type="submit"
            disabled={saving || !canTopUp}
            title={canTopUp ? undefined : "Requires the Owner or Admin role"}
            className="rounded-md bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
          >
            {saving ? "Topping up…" : `Top up ${lookup}`}
          </button>
        </div>
        {!canTopUp ? (
          <p className="mt-3 text-xs text-slate-400">
            Your role cannot top up credits (Owner or Admin required).
          </p>
        ) : null}
        {topUpMsg ? (
          <p role="status" className="mt-3 text-sm text-emerald-300">
            {topUpMsg}
          </p>
        ) : null}
        {topUpError ? (
          <p role="alert" className="mt-3 text-sm text-red-300">
            {topUpError}
          </p>
        ) : null}
      </form>
    </div>
  );
}
