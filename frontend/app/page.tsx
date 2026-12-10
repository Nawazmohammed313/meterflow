"use client";

import { useCallback, useEffect, useState } from "react";
import BarChart from "@/components/BarChart";
import { EmptyState, ErrorState, Loading, RefreshButton } from "@/components/State";
import StatCard from "@/components/StatCard";
import { api, getLastRateLimit, RATE_LIMIT_PER_MINUTE } from "@/lib/api";
import { DEMO_SUBJECTS, formatNumber, windowLabel } from "@/lib/types";
import { useApi } from "@/lib/useApi";

/**
 * Overview: billable metrics, the last 48h of hourly aggregates for
 * the demo subject/metric, and entitlement + rate-limit status. Charts
 * are client-side SVG from the windowed aggregates the API returns;
 * there is no WebSocket feed — this page polls every 30 seconds.
 * "Live usage events" have no list endpoint in v0.1, so the freshest
 * event view is the aggregates plus the ingest form (/ingest), which
 * shows each submission result (ACCEPTED / DUPLICATE / 429).
 */
export default function DashboardPage() {
  const [subject, setSubject] = useState(DEMO_SUBJECTS[0]);
  const [rateLimitNote, setRateLimitNote] = useState<{
    at: string;
    retryAfterSeconds: number | null;
  } | null>(null);
  const fetchAll = useCallback(async () => {
    const to = new Date();
    const from = new Date(to.getTime() - 48 * 60 * 60 * 1000);
    const [metrics, usage, entitlements] = await Promise.all([
      api.metrics(),
      api.usage(subject, "api_calls", "HOURLY", from.toISOString(), to.toISOString()),
      api.entitlements(subject),
    ]);
    return { metrics, usage, entitlements };
  }, [subject]);
  const { data, error, loading, refresh } = useApi(fetchAll, [subject], 30_000);

  useEffect(() => {
    setRateLimitNote(getLastRateLimit());
  }, [error, data]);

  const totalEvents = data?.usage.reduce((s, u) => s + u.eventCount, 0) ?? 0;
  const totalSum = data?.usage.reduce((s, u) => s + u.sumValue, 0) ?? 0;
  const chartData = (data?.usage ?? [])
    .slice(-24)
    .map((u) => ({ label: windowLabel(u.windowStart), value: u.sumValue }));

  return (
    <div>
      {/* Gradient hero, following the Figma Creative Edition dashboard
          frame ("Every event counted. None counted twice."). The page
          polls the API every 30 seconds; the "Live · Demo" badge echoes
          the Figma frame, and the data stays labelled synthetic demo
          data. */}
      <div className="hero-gradient -mx-4 -mt-6 rounded-b-2xl px-4 py-8 sm:px-6">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <p className="text-xs font-semibold uppercase tracking-widest text-white/70">
              MeterFlow · Real-time usage metering
            </p>
            <h1 className="mt-2 text-2xl font-bold text-white sm:text-3xl">
              Every event counted. None counted twice.
            </h1>
            <p className="mt-2 text-sm text-white/80">
              Windowed aggregates from the MeterFlow API — synthetic demo data only.
            </p>
          </div>
          <div className="flex items-center gap-3">
            <span className="rounded-full bg-slate-950/60 px-3 py-1 text-xs font-semibold text-emerald-300">
              ● Live · Demo
            </span>
            <label className="text-sm text-white/80">
              Subject{" "}
              <select
                value={subject}
                onChange={(e) => setSubject(e.target.value)}
                className="rounded-md border border-white/30 bg-slate-900 px-2 py-1.5 text-sm text-white"
              >
                {DEMO_SUBJECTS.map((s) => (
                  <option key={s} value={s}>
                    {s}
                  </option>
                ))}
              </select>
            </label>
            <RefreshButton onClick={refresh} />
          </div>
        </div>
      </div>
      {loading && !data ? <Loading label="Loading usage overview…" /> : null}
      {error && !data ? <ErrorState error={error} onRetry={refresh} /> : null}
      {!data && !loading && !error ? <EmptyState message="No data returned by the API." /> : null}
      {data ? (
        <>
          <div className="mt-6 grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
            <StatCard
              label="Billable metrics"
              value={String(data.metrics.length)}
              hint={data.metrics.map((m) => m.name).join(", ")}
              accent="bg-pink-500"
            />
            <StatCard
              label="Events, last 48h (api_calls)"
              value={formatNumber(totalEvents)}
              hint={`Subject: ${subject}`}
              accent="bg-violet-400"
            />
            <StatCard
              label="Total api_calls, last 48h"
              value={formatNumber(totalSum)}
              hint="Sum of hourly windows"
              accent="bg-pink-400"
            />
            <StatCard
              label="Rate limit"
              value={`${RATE_LIMIT_PER_MINUTE}/min`}
              hint="Per API key — Redis token bucket"
              accent="bg-sky-400"
            />
          </div>
          <div className="mt-6 grid gap-4 lg:grid-cols-2">
            <div className="min-w-0 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
              <BarChart
                title={`Hourly api_calls — ${subject} (latest 24 windows)`}
                data={chartData}
                valueLabel={formatNumber}
              />
              <p className="mt-2 text-xs text-slate-500">
                Bars are hourly aggregates from GET /api/v1/usage. Values arrive via Kafka +
                Postgres upserts; the chart refreshes every 30 s.
              </p>
            </div>
            <div className="min-w-0 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
              <h2 className="mb-2 text-sm font-medium text-slate-200">
                Entitlements &amp; credits — {subject}
              </h2>
              {data.entitlements.length === 0 ? (
                <p className="text-sm text-slate-400">
                  No entitlements for this subject — seed the demo data.
                </p>
              ) : (
                <ul className="space-y-3">
                  {data.entitlements.map((e) => {
                    const usedPct =
                      e.includedUnits > 0 ? Math.min(100, (totalSum / e.includedUnits) * 100) : 0;
                    return (
                      <li key={`${e.metricName}`} className="min-w-0 text-sm">
                        <div className="flex flex-wrap justify-between gap-x-3 gap-y-1">
                          <span className="min-w-0 break-words font-medium">{e.metricName}</span>
                          <span className="break-words text-slate-400">
                            credit balance: {formatNumber(e.creditBalance)}
                          </span>
                        </div>
                        <div className="mt-1 h-2 rounded bg-slate-700/60">
                          <div
                            className="h-2 rounded bg-teal-400"
                            style={{ width: `${usedPct}%` }}
                          />
                        </div>
                        <p className="mt-1 text-xs text-slate-500">
                          {formatNumber(totalSum)} of {formatNumber(e.includedUnits)} included units
                          used in the last 48h ({usedPct.toFixed(1)}%) · overage{" "}
                          {e.overagePricePerUnit ?? "—"} / unit
                        </p>
                      </li>
                    );
                  })}
                </ul>
              )}
              <p className="mt-3 text-xs text-slate-500">
                <a href="/entitlements" className="underline">
                  Full entitlements, credit ledger &amp; top-ups
                </a>
                {" · "}
                <a href="/ingest" className="underline">
                  Ingest a usage event
                </a>
              </p>
            </div>
          </div>
          <div className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4 text-sm">
            <h2 className="font-medium">Rate-limit status</h2>
            <p className="mt-1 text-slate-300">
              Limit: {RATE_LIMIT_PER_MINUTE} requests/min per API key. The API returns HTTP 429 with
              a <code>Retry-After</code> header when the bucket is empty; the limiter fails open if
              Redis is down.
            </p>
            <p className="mt-1 text-slate-300">
              {rateLimitNote
                ? `Last 429 in this tab: ${rateLimitNote.at} (Retry-After ${rateLimitNote.retryAfterSeconds ?? 1}s).`
                : "No rate-limit (429) response seen in this tab yet."}
            </p>
            <p className="mt-1 text-xs text-slate-500">
              There is no rate-limit status endpoint in v0.1, so this card reports the configured
              limit and any 429 this tab has observed — it does not show remaining tokens.
            </p>
          </div>
        </>
      ) : null}
    </div>
  );
}
