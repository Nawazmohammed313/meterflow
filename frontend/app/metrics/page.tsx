"use client";

import { useCallback, useEffect, useState } from "react";
import { canWrite } from "@/lib/auth";
import DataTable from "@/components/DataTable";
import { ErrorState, Loading, RefreshButton } from "@/components/State";
import StatusBadge from "@/components/StatusBadge";
import { api } from "@/lib/api";
import { useApi } from "@/lib/useApi";

export default function MetricsPage() {
  const { data, error, loading, refresh } = useApi(useCallback(() => api.metrics(), []));
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [aggregationType, setAggregationType] = useState("SUM");
  const [unit, setUnit] = useState("");
  const [formError, setFormError] = useState<string | null>(null);
  const [formOk, setFormOk] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  // Creating a metric needs OWNER or ADMIN (API enforces it too — 403).
  const [canCreate, setCanCreate] = useState(false);
  useEffect(() => {
    setCanCreate(canWrite());
  }, []);

  async function create(e: React.FormEvent) {
    e.preventDefault();
    setFormError(null);
    setFormOk(null);
    setSaving(true);
    try {
      const created = await api.createMetric({
        name: name.trim(),
        description: description.trim() || undefined,
        aggregationType,
        unit: unit.trim() || undefined,
      });
      setFormOk(`Created metric “${created.name}”.`);
      setName("");
      setDescription("");
      setUnit("");
      refresh();
    } catch (err) {
      setFormError(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  }

  return (
    <div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">Billable metrics</h1>
          <p className="mt-1 text-sm text-slate-400">
            Named meters and how raw values roll up — SUM, COUNT, or MAX (a gauge, e.g. peak seats).
            The aggregation type lives here, not in code.
          </p>
        </div>
        <RefreshButton onClick={refresh} />
      </div>
      {loading ? <Loading label="Loading metrics…" /> : null}
      {error ? <ErrorState error={error} onRetry={refresh} /> : null}
      {!loading && !error ? (
        <DataTable
          rows={data ?? []}
          emptyMessage="No metrics yet — the seed defines api_calls, tokens_used, and active_seats."
          columns={[
            { header: "Name", render: (m) => <span className="font-mono text-xs">{m.name}</span> },
            { header: "Description", render: (m) => m.description ?? "—", wrap: true },
            { header: "Aggregation", render: (m) => <StatusBadge status={m.aggregationType} /> },
            { header: "Unit", render: (m) => m.unit ?? "—" },
          ]}
        />
      ) : null}
      <form onSubmit={create} className="mt-6 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
        <h2 className="font-semibold">Create a metric</h2>
        <div className="mt-3 flex flex-wrap gap-3">
          <input
            value={name}
            onChange={(e) => setName(e.target.value)}
            required
            placeholder="name, e.g. api_calls"
            aria-label="Metric name"
            className="w-full min-w-0 rounded-md border border-slate-600 px-3 py-1.5 text-sm sm:w-auto"
          />
          <input
            value={description}
            onChange={(e) => setDescription(e.target.value)}
            placeholder="description"
            aria-label="Description"
            className="w-full min-w-0 rounded-md border border-slate-600 px-3 py-1.5 text-sm sm:w-auto"
          />
          <select
            value={aggregationType}
            onChange={(e) => setAggregationType(e.target.value)}
            aria-label="Aggregation type"
            className="rounded-md border border-slate-600 px-3 py-1.5 text-sm"
          >
            <option value="SUM">SUM</option>
            <option value="COUNT">COUNT</option>
            <option value="MAX">MAX</option>
          </select>
          <input
            value={unit}
            onChange={(e) => setUnit(e.target.value)}
            placeholder="unit, e.g. calls"
            aria-label="Unit"
            className="w-full min-w-0 rounded-md border border-slate-600 px-3 py-1.5 text-sm sm:w-auto"
          />
          <button
            type="submit"
            disabled={saving || !canCreate}
            title={canCreate ? undefined : "Requires the Owner or Admin role"}
            className="rounded-md bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
          >
            {saving ? "Creating…" : "Create"}
          </button>
        </div>
        {formError ? (
          <p role="alert" className="mt-3 text-sm text-red-300">
            {formError}
          </p>
        ) : null}
        {formOk ? (
          <p role="status" className="mt-3 text-sm text-emerald-300">
            {formOk}
          </p>
        ) : null}
        {!canCreate ? (
          <p className="mt-3 text-xs text-slate-400">
            Your role cannot create metrics (Owner or Admin required).
          </p>
        ) : null}
      </form>
    </div>
  );
}
