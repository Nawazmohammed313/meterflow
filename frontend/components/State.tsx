"use client";

/** Shared loading / error / empty states, used by every page. */

export function Loading({ label = "Loading…" }: { label?: string }) {
  return (
    <div
      role="status"
      aria-live="polite"
      className="mt-6 rounded-lg border border-slate-700/60 bg-slate-800 p-6 text-sm text-slate-400"
    >
      {label}
    </div>
  );
}

export function ErrorState({ error, onRetry }: { error: Error; onRetry?: () => void }) {
  return (
    <div
      role="alert"
      className="mt-6 rounded-lg border border-red-800/60 bg-red-950/50 p-4 text-sm text-red-200"
    >
      <p className="font-semibold">Could not load data from the API.</p>
      <p className="mt-1">{error.message}</p>
      <p className="mt-1 text-red-300">
        Check that the backend is running (<code>docker compose up -d</code> from the repo root, API
        on port 8080) and that <code>NEXT_PUBLIC_API_BASE_URL</code> points at it.
      </p>
      {onRetry ? (
        <button
          onClick={onRetry}
          className="mt-3 rounded-md bg-red-700 px-3 py-1.5 text-white hover:bg-red-800"
        >
          Retry
        </button>
      ) : null}
    </div>
  );
}

export function EmptyState({ message }: { message: string }) {
  return (
    <p className="mt-4 rounded-lg border border-dashed border-slate-600 bg-slate-800 p-4 text-sm text-slate-400">
      {message}
    </p>
  );
}

export function RefreshButton({
  onClick,
  label = "Refresh",
}: {
  onClick: () => void;
  label?: string;
}) {
  return (
    <button
      onClick={onClick}
      className="shrink-0 rounded-md border border-slate-600 bg-slate-800 px-3 py-1.5 text-sm font-medium hover:bg-slate-700/60"
    >
      {label}
    </button>
  );
}
