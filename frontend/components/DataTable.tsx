"use client";

import type { ReactNode } from "react";

export interface Column<T> {
  header: string;
  /** Render one cell. Return a string/number or JSX (e.g. a StatusBadge). */
  render: (row: T) => ReactNode;
  className?: string;
  /**
   * Long sentence-like content (memos, failure reasons, match reasons):
   * allow wrapping instead of the default no-wrap. Default cells stay
   * on one line and the table scrolls horizontally on narrow screens.
   */
  wrap?: boolean;
}

/**
 * Reusable table: header row, zebra-free bordered rows, and a built-in
 * empty state. Callers own filtering/search; this only renders rows.
 *
 * Responsive behaviour: the wrapper scrolls horizontally
 * (`overflow-x-auto`) so a wide table never forces page-level
 * horizontal scroll; cells do not wrap by default (except `wrap`
 * columns), so the scroll width is the content's natural width.
 */
export default function DataTable<T extends { id: string | number }>({
  rows,
  columns,
  emptyMessage,
}: {
  rows: T[];
  columns: Column<T>[];
  emptyMessage: string;
}) {
  if (rows.length === 0) {
    return (
      <p className="mt-4 rounded-lg border border-dashed border-slate-600 bg-slate-800 p-4 text-sm text-slate-400">
        {emptyMessage}
      </p>
    );
  }
  return (
    <div className="mt-4 max-w-full overflow-x-auto rounded-lg border border-slate-700/60 bg-slate-800">
      <table className="w-full text-left text-sm">
        <thead>
          <tr className="border-b bg-slate-800/70 text-slate-400">
            {columns.map((col) => (
              <th
                key={col.header}
                className={`whitespace-nowrap px-3 py-2 font-medium ${col.className ?? ""}`}
              >
                {col.header}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr key={row.id} className="border-b last:border-0 hover:bg-slate-700/60">
              {columns.map((col) => (
                <td
                  key={col.header}
                  className={`px-3 py-2 align-top ${
                    col.wrap ? "whitespace-normal break-words" : "whitespace-nowrap"
                  } ${col.className ?? ""}`}
                >
                  {col.render(row)}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
