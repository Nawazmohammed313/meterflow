"use client";

import { useCallback, useMemo, useState } from "react";
import BarChart from "@/components/BarChart";
import DataTable from "@/components/DataTable";
import { ErrorState, Loading, RefreshButton } from "@/components/State";
import { api } from "@/lib/api";
import { DEMO_SUBJECTS, formatNumber, windowLabel } from "@/lib/types";
import { useApi } from "@/lib/useApi";

function isoHoursAgo(hours: number): string {
  return new Date(Date.now() - hours * 60 * 60 * 1000).toISOString().slice(0, 16);
}

export default function UsagePage() {
  const [subject, setSubject] = useState(DEMO_SUBJECTS[0]);
  const [metric, setMetric] = useState("api_calls");
  const [window, setWindow] = useState("HOURLY");
  const [from, setFrom] = useState(isoHoursAgo(48));
  const [to, setTo] = useState(new Date().toISOString().slice(0, 16));
  const [params, setParams] = useState({ subject, metric, window, from, to });
  const { data, error, loading, refresh } = useApi(
    useCallback(
      () =>
        api.usage(
          params.subject,
          params.metric,
          params.window,
          `${params.from}:00.000Z`,
          `${params.to}:00.000Z`,
        ),
      [params],
    ),
    [params],
  );
  const totals = useMemo(() => {
    const rows = data ?? [];
    return {
      sum: rows.reduce((s, u) => s + u.sumValue, 0),
      events: rows.reduce((s, u) => s + u.eventCount, 0),
      max: rows.reduce((m, u) => Math.max(m, u.maxValue ?? 0), 0),
    };
  }, [data]);

  return (
    <div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-bold">Windowed usage</h1>
        <RefreshButton onClick={refresh} />
      </div>
      <p className="mt-1 text-sm text-slate-400">
        One indexed lookup over the aggregates table per query — never a scan of raw events.
      </p>
      <form
        className="mt-4 flex flex-wrap items-end gap-3 rounded-lg border border-slate-700/60 bg-slate-800 p-4"
        onSubmit={(e) => {
          e.preventDefault();
          setParams({ subject, metric, window, from, to });
        }}
      >
        <label className="text-sm text-slate-300">
          Subject
          <select
            value={subject}
            onChange={(e) => setSubject(e.target.value)}
            className="ml-2 rounded-md border border-slate-600 px-2 py-1.5 text-sm"
          >
            {DEMO_SUBJECTS.map((s) => (
              <option key={s} value={s}>
                {s}
              </option>
            ))}
          </select>
        </label>
        <label className="text-sm text-slate-300">
          Metric
          <select
            value={metric}
            onChange={(e) => setMetric(e.target.value)}
            className="ml-2 rounded-md border border-slate-600 px-2 py-1.5 text-sm"
          >
            {["api_calls", "tokens_used", "active_seats"].map((m) => (
              <option key={m} value={m}>
                {m}
              </option>
            ))}
          </select>
        </label>
        <label className="text-sm text-slate-300">
          Window
          <select
            value={window}
            onChange={(e) => setWindow(e.target.value)}
            className="ml-2 rounded-md border border-slate-600 px-2 py-1.5 text-sm"
          >
            <option value="HOURLY">HOURLY</option>
            <option value="DAILY">DAILY</option>
          </select>
        </label>
        <label className="text-sm text-slate-300">
          From
          <input
            type="datetime-local"
            value={from}
            onChange={(e) => setFrom(e.target.value)}
            className="ml-2 rounded-md border border-slate-600 px-2 py-1.5 text-sm"
          />
        </label>
        <label className="text-sm text-slate-300">
          To
          <input
            type="datetime-local"
            value={to}
            onChange={(e) => setTo(e.target.value)}
            className="ml-2 rounded-md border border-slate-600 px-2 py-1.5 text-sm"
          />
        </label>
        <button
          type="submit"
          className="rounded-md bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700"
        >
          Query
        </button>
      </form>
      {loading ? <Loading label="Querying aggregates…" /> : null}
      {error ? <ErrorState error={error} onRetry={refresh} /> : null}
      {!loading && !error && data ? (
        <>
          <p className="mt-4 text-sm text-slate-300">
            {data.length} window(s) · total {formatNumber(totals.sum)} ·{" "}
            {formatNumber(totals.events)} events · max in a window {formatNumber(totals.max)}
          </p>
          <div className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
            <BarChart
              title={`${params.metric} — ${params.subject} (${params.window})`}
              data={data.map((u) => ({ label: windowLabel(u.windowStart), value: u.sumValue }))}
              valueLabel={formatNumber}
            />
          </div>
          <DataTable
            rows={data}
            emptyMessage="No aggregates in this range — ingest demo events first (scripts/demo.sh) or widen the range."
            columns={[
              { header: "Window start", render: (u) => windowLabel(u.windowStart) },
              { header: "Window", render: (u) => u.windowType },
              { header: "Sum", render: (u) => formatNumber(u.sumValue) },
              { header: "Events", render: (u) => formatNumber(u.eventCount) },
              {
                header: "Max",
                render: (u) => (u.maxValue == null ? "—" : formatNumber(u.maxValue)),
              },
            ]}
          />
        </>
      ) : null}
    </div>
  );
}
