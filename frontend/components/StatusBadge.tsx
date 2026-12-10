const COLORS: Record<string, string> = {
  ACCEPTED: "bg-emerald-900/60 text-emerald-200",
  DUPLICATE: "bg-amber-900/60 text-amber-200",
  FAILED: "bg-red-900/60 text-red-200",
  SUM: "bg-blue-900/60 text-blue-200",
  COUNT: "bg-blue-900/60 text-blue-200",
  MAX: "bg-purple-900/60 text-purple-200",
  DEBIT: "bg-red-900/60 text-red-200",
  TOP_UP: "bg-emerald-900/60 text-emerald-200",
  OVERAGE_EXCEEDED: "bg-red-900/60 text-red-200",
};

export default function StatusBadge({ status }: { status: string }) {
  const color = COLORS[status] ?? "bg-slate-700/60 text-slate-200";
  return (
    <span
      className={`inline-flex whitespace-nowrap rounded-full px-2 py-0.5 text-xs font-medium ${color}`}
    >
      {status}
    </span>
  );
}
