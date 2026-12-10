"use client";

import { useState } from "react";
import Link from "next/link";

const LINKS = [
  { href: "/usage", label: "Usage" },
  { href: "/metrics", label: "Metrics" },
  { href: "/entitlements", label: "Entitlements & credits" },
  { href: "/ingest", label: "Ingest event" },
  { href: "/api-keys", label: "API keys" },
  { href: "/login", label: "Sign in" },
];

/**
 * Primary navigation. On desktop the links sit in the header bar; on
 * phones (<768px) they collapse behind a hamburger button that opens
 * a stacked menu — the old wrapping row of links overflowed and was
 * hard to tap at 320px. Links are 44px tall on mobile (touch target).
 *
 * Dark header, following the Figma Creative Edition dashboard.
 */
export default function Nav() {
  const [open, setOpen] = useState(false);
  return (
    <header className="border-b border-slate-800 bg-slate-900">
      <div className="mx-auto max-w-6xl px-4">
        <div className="flex items-center justify-between gap-4 py-3">
          <Link href="/" className="shrink-0 text-lg font-bold text-slate-100">
            MeterFlow
          </Link>
          <nav aria-label="Primary" className="hidden items-center gap-6 md:flex">
            {LINKS.map((l) => (
              <Link
                key={l.href}
                href={l.href}
                className="text-sm text-slate-300 hover:text-white hover:underline"
              >
                {l.label}
              </Link>
            ))}
          </nav>
          <button
            type="button"
            aria-expanded={open}
            aria-controls="mobile-nav"
            aria-label={open ? "Close menu" : "Open menu"}
            onClick={() => setOpen((o) => !o)}
            className="inline-flex min-h-[44px] min-w-[44px] items-center justify-center rounded-md border border-slate-600 px-3 text-sm font-medium text-slate-200 hover:bg-slate-800 md:hidden"
          >
            {open ? "✕ Close" : "☰ Menu"}
          </button>
        </div>
        {open ? (
          <nav
            id="mobile-nav"
            aria-label="Mobile"
            className="flex flex-col border-t border-slate-800 py-2 md:hidden"
          >
            {LINKS.map((l) => (
              <Link
                key={l.href}
                href={l.href}
                onClick={() => setOpen(false)}
                className="inline-flex min-h-[44px] items-center rounded-md px-2 text-sm text-slate-300 hover:bg-slate-800 hover:text-white"
              >
                {l.label}
              </Link>
            ))}
          </nav>
        ) : null}
      </div>
    </header>
  );
}
