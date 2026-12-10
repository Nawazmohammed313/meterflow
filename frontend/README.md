# MeterFlow Dashboard

Next.js 14 / TypeScript dashboard for the MeterFlow real-time usage
metering platform. All data comes from the Java API
(`http://localhost:8080` by default); every page shows loading, error,
and empty states. All data shown is synthetic demo data — no real
customers.

## Run

```bash
npm install
npm run dev   # http://localhost:3000
```

Or with Docker Compose (profile `ui`, from the repo root):

```bash
docker compose --profile ui up -d dashboard   # http://localhost:3001
```

Start the backend first with `docker compose up -d` from the repo
root, then seed demo events with `./scripts/demo.sh`.

Configuration: copy `.env.local.example` to `.env.local` to point the
dashboard at a different API URL (`NEXT_PUBLIC_API_BASE_URL`) or to set
a default API key (`NEXT_PUBLIC_METERFLOW_API_KEY`). `.env.local` is
git-ignored; never commit a real key.

## Pages

- `/` — Overview: billable metrics, hourly `api_calls` chart for the
  selected demo subject, entitlement / credit usage bars, and
  rate-limit status. Polls every 30 seconds.
- `/usage` — Windowed aggregates: pick subject, metric, window
  (HOURLY / DAILY) and a date range; bar chart + table with totals.
- `/metrics` — Billable metric definitions (SUM / COUNT / MAX) and a
  create-metric form.
- `/entitlements` — Entitlements and credit balances per subject,
  the append-only credit ledger, and a top-up form.
- `/ingest` — Post one usage event (POST `/api/v1/events`) and see
  ACCEPTED / DUPLICATE / 429. Re-send the same `transaction_id` to
  demonstrate idempotency.
- `/login` — Sign-in (demo issuer) + TOTP second step + MFA setup.
- `/api-keys` — Mint, rotate and revoke scoped ingestion API keys (Owner/Admin).

## Auth — sign in first (JWT), API key alongside

The API is an OAuth2 JWT resource server: every call needs a Bearer
token. Sign in at `/login` (demo users in the repo `SECURITY.md`:
`demo-owner` / `demo-admin` / `demo-member` / `demo-reader`, tenant
`demo-tenant`, subjects `customer-acme`). `lib/auth.ts` holds the
token handling: sign-in, TOTP second step, refresh-token rotation
on 401 (one retry, then redirect to `/login`), logout (revokes
server-side), role helpers (`canWrite`, `canRunOperations`) that
hide or disable actions the role cannot do — the API enforces the
same rules with 403, so the UI gating is convenience, not the
control. Tokens live in `sessionStorage` (cleared when the tab
closes); the trade-off is documented at the top of `lib/auth.ts`.

The `X-Api-Key` header is a *scoped ingestion credential* as well
(hashed at rest, revocable, per-key rate limit — manage keys at
`/api-keys`): the dashboard sends it from
`NEXT_PUBLIC_METERFLOW_API_KEY` or from the key bar at the top of
every page (stored in `sessionStorage`, this tab only). A key alone
authenticates nothing — ingest still needs a JWT. A 429 shows the
`Retry-After` the API returned. The demo issuer is local only — see
`SECURITY.md` and ADR-0013; a real IdP replaces it by configuration.

## Components

- `components/DataTable.tsx` — generic typed table with an empty state.
- `components/BarChart.tsx` — dependency-free SVG bar chart.
- `components/StatCard.tsx`, `components/StatusBadge.tsx`.
- `components/State.tsx` — shared loading / error / empty states.
- `components/ApiKeyBar.tsx` — signed-in state + the per-tab API-key control.
- `components/Nav.tsx` — primary navigation with a hamburger menu on phones.
- `lib/api.ts` — typed fetch client (Bearer token + API key header, refresh-on-401, 429 handling).
- `lib/auth.ts` — sign-in, token storage, TOTP, role helpers.
- `lib/useApi.ts` — loading / error / refresh (+ polling) hook.

## Responsive design

Mobile-first; the dashboard is usable at 320px, 768px, 1024px, and
1440px+ with no page-level horizontal scroll, no clipped text, and no
overlapping elements.

- Navigation (`components/Nav.tsx`): desktop links in the header bar;
  below 768px they collapse behind a hamburger button that opens a
  stacked menu.
- Grids stack: stat cards are 1 column on phones, 2 from `sm`, 4 on
  `lg`; the two overview cards stack below `lg`; the ingest form's
  subject/metric pair is 1 column on phones, 2 from `sm`.
- Tables (`components/DataTable.tsx`): scroll horizontally inside
  their card on narrow screens; cells stay on one line by default and
  long sentence-like columns wrap (`wrap`, e.g. metric descriptions).
- Charts (`components/BarChart.tsx`): the SVG measures its container
  (ResizeObserver) and redraws in real pixels, so text stays readable
  at any width; on narrow screens value labels are dropped and every
  nth x-axis label is shown so labels never overlap. This matters on
  `/usage`, where a 48h hourly query can draw 48 bars.
- Forms stack on phones: the API-key input is full-width below `sm`,
  metric/entitlement inputs are full-width below `sm`, and the
  entitlement rows on the overview wrap instead of squeezing.
- Touch targets: buttons, inputs, selects, and textareas are at least
  44px tall on phones (see `app/globals.css`), mobile-menu links are
  44px, and form text is 16px on phones so iOS Safari does not
  auto-zoom on focus. No text smaller than 12px anywhere.
- `app/globals.css` also guards against page-level horizontal scroll
  (`overflow-x: clip`); long ids break inside their containers
  (`break-all` / `break-words`, e.g. ingest transaction ids).

Verification (Dec 2026): widths 320 / 768 / 1024 / 1440 checked by
code inspection (Tailwind classes, overflow utilities, viewport meta,
container widths) plus `npm run typecheck`, `npm test`, and
`npm run build` — all passing. No live browser render was run in the
build VM (no browser binary available; the Playwright Chromium
download failed), so this is inspection + build verification, not a
visual check — re-check visually in a real browser at 320px before
relying on it.

Queued ledger-agent: when its frontend is built, it must meet this
same responsive baseline (320/768/1024/1440, hamburger nav,
scrollable tables, fluid charts, 44px touch targets). Ledger-agent
itself is not built here; this is only the recorded requirement.

## Honest gaps

- **No raw event list.** There is no GET `/events` endpoint in v0.1,
  so the dashboard shows windowed aggregates and the ingest form's
  per-tab submission history — it cannot list past raw events.
- **No live WebSocket feed.** Charts are client-side SVG from API
  aggregates; pages poll (30 s on the overview) or refresh on demand.
- **No rate-limit remaining-tokens display.** There is no status
  endpoint for the token bucket; the dashboard shows the configured
  limit and any 429 this tab has observed.
- **No DLQ depth.** Kafka failures go to `usage-events-dlq`; replay
  is covered in `docs/runbooks/dlq-replay.md`, not in this UI.
