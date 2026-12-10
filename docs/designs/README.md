# Designs — meterflow

## Source — Creative Edition (primary)

The dashboard design lives in Figma. The **Creative Edition** is the
primary design reference:

- **Figma file (Creative Edition):** [Portfolio Dashboards — Creative Edition](https://www.figma.com/design/FBEvMPzevFP2onNqQLT1qz) (fileKey `FBEvMPzevFP2onNqQLT1qz`)

The earlier edition is kept as a reference:

- **Figma file (earlier edition):** [Portfolio Dashboards — ledgerflow, meterflow, centledger](https://www.figma.com/design/WVL3tofXfwrW1su0IsWdMS) (fileKey `WVL3tofXfwrW1su0IsWdMS`)

The Figma files are the source of truth for the design. This folder
holds only exports of them, for readers who do not have Figma access.

## Exports in this folder

### Creative Edition (primary)

- [`figma-creative-meterflow.png`](figma-creative-meterflow.png)
  — 205,260 bytes, 1440 × 960 px, exported December 2026.
  MD5 `7a997abafc5e0fdefd7a0c3d45998b29`.

What the PNG shows — a dark premium dashboard:

- A gradient hero, purple to magenta to pink, headed "Every event
  counted. None counted twice.", with the sub-line "Idempotent
  ingestion by transaction_id · Windowed aggregates · Credits &
  entitlements".
- Four KPI cards: Events / second 42 (Streaming live), Duplicates
  dropped 1 (Same transaction_id), Credit balance $50.00 (api_calls ·
  Acme), p99 ingest — (Target < 500 ms).
- A "Throughput — events per minute" bar chart in pink and purple,
  captioned "Spike at 09:41 — burst absorbed, no loss, DLQ empty",
  next to a "Live event stream" panel listing recent transactions
  (ACCEPTED, and one DUPLICATE — dropped).
- An "Entitlements & credits" panel with a usage bar: Acme — $50.00
  prepaid · 62% used · renews in 12 days.

The React UI in `frontend/` follows this Creative Edition styling —
dark premium theme, gradient hero, KPI cards, charts, live stream —
without claiming pixel-perfect parity with the Figma frames.

### Earlier edition

- [`figma-meterflow.png`](figma-meterflow.png)
  — 72,350 bytes, 1440 × 1804 px, exported December 2026.
  MD5 `6e9f6f61909077caa420ccc8f7e20982`.

What the PNG shows:

- The meterflow Overview dashboard as a desktop frame: Events / sec 42,
  credit balance $50.00, p99 ingest (target < 500 ms), and recent events
  (accepted and duplicate deliveries for `customer-acme` and
  `customer-globex`).
- The same overview as a mobile frame: cards stacked vertically, nav
  collapsed to a menu.

## How to view them

Open a PNG in any image viewer, or open it on GitHub from the repo
root (`docs/designs/figma-creative-meterflow.png`,
`docs/designs/figma-meterflow.png`). For the editable design and any
other frames, open the Figma files linked above.

## What these are not

These PNGs are Figma design exports. They are **not** screenshots of
the running product — the values in the frames are the synthetic demo
data used by the design, and the live UI is the Next.js app in
`frontend/` (see the main README).

## Keeping the exports current

If the Figma designs change later, re-export the affected frames and
replace the PNG in this folder. Do not leave a stale export in place:
an export that no longer matches the Figma file is worse than no
export, because it silently misdescribes the design. When replacing
a file, update the size / dimensions noted above in this README.
