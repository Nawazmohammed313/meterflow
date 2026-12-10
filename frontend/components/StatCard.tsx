interface StatCardProps {
  label: string;
  value: string;
  hint?: string;
  /**
   * Colour of the top accent strip, as on the KPI cards in the Figma
   * Creative Edition frame. A Tailwind background class; defaults to
   * the project accent (pink).
   */
  accent?: string;
}

export default function StatCard({ label, value, hint, accent = "bg-pink-500" }: StatCardProps) {
  return (
    <div className="min-w-0 overflow-hidden rounded-xl border border-slate-700/60 bg-slate-800/80 shadow-sm">
      <div className={`h-1 ${accent}`} aria-hidden="true" />
      <div className="p-4">
        <p className="break-words text-sm text-slate-400">{label}</p>
        <p className="mt-1 break-words text-2xl font-semibold text-slate-100">{value}</p>
        {hint ? <p className="mt-1 break-words text-xs text-slate-500">{hint}</p> : null}
      </div>
    </div>
  );
}
