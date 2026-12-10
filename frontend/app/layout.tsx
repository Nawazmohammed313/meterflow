import type { Metadata } from "next";
import ApiKeyBar from "@/components/ApiKeyBar";
import Nav from "@/components/Nav";
import "./globals.css";

export const metadata: Metadata = {
  title: "MeterFlow Dashboard",
  description: "Real-time usage metering — synthetic demo data",
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en">
      <body className="bg-slate-950 text-slate-100">
        <ApiKeyBar />
        <Nav />
        <main className="mx-auto w-full min-w-0 max-w-6xl px-4 py-6">{children}</main>
        <footer className="mx-auto w-full min-w-0 max-w-6xl px-4 pb-6 text-xs text-slate-500">
          Synthetic demo data only — no real customers. API base:{" "}
          <code className="break-all">
            {process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080"}
          </code>
          {" · "}Rate limit: 600 requests/min per API key (Redis token bucket).
        </footer>
      </body>
    </html>
  );
}
