# Portfolio — event-driven billing at scale

Three original projects, one story: **billing systems that can be
trusted with money**. Each is written from scratch (no forks, no copied
code), uses synthetic demo data only, and demonstrates a different slice
of the same domain — the domain the author has worked in for 9+ years,
including event-driven billing and subscription work at Goldman Sachs.

| Project | One line | The slice it proves |
| --- | --- | --- |
| **ledgerflow** | Event-driven subscription billing + payment reconciliation platform | Subscriptions, invoices, payments, double-entry ledger, two-phase reconciliation, transactional outbox, DLQ, Next.js dashboard |
| **meterflow** (this repo) | Real-time usage metering / event ingestion | Idempotent ingestion, windowed aggregation, entitlements + prepaid credits, rate limiting, OAuth2/JWT + RBAC + scoped API keys, observability |
| **centledger** | Multi-tenant SaaS billing ledger with Stripe (test mode) + Python invoice parsing | Stripe webhook idempotency, dunning, proration, drift detection, Postgres RLS tenant isolation, OAuth2/JWT + RBAC |

## How they fit together

Think of a usage-based SaaS company's billing stack, top to bottom:

```
  usage happens ──▶  meterflow  ──▶  billable aggregates + credit ledger
  subscription ──▶  ledgerflow ──▶  invoices, payments, reconciliation
  money moves  ──▶  centledger ──▶  Stripe, dunning, tenant-isolated ledger
```

- **meterflow** answers: *was this usage counted exactly once, and
  what is it worth?* (ingest → dedup → aggregate → credits)
- **ledgerflow** answers: *what is owed, was it paid, and does the
  bank agree?* (subscriptions → invoices → payments → reconciliation)
- **centledger** answers: *whose money is it, and is Stripe's view
  of the subscription the same as ours?* (multi-tenant ledger,
  webhooks, drift detection)

They are deliberately separate repositories with separate databases:
they communicate over APIs and Kafka in the same way real services
would, never by sharing tables. A concept demonstrated in one repo is
not re-claimed in another — for example, Stripe webhook handling lives
in centledger (see meterflow ADR-0009), the transactional outbox lives
in ledgerflow (see meterflow ADR-0007), and RLS tenant isolation lives
in centledger (see meterflow `docs/security.md`).

## How this maps to 9+ years / Goldman Sachs billing background

The through-line of the author's career is the same as the through-line
of this portfolio: **event-driven systems where correctness matters
more than speed** — billing and subscription platforms, high-volume
transaction processing (2.3M+ daily transactions in prior work),
reconciliation and audit trails, and real-time dashboards. Each project
is a place where a reviewer can verify one of those claims in
code, in tests, and in ADRs — rather than taking it on trust.

## Originality and honesty

- All three projects are **original code**. They are inspired by the
  *domain models* of well-known systems — OpenMeter for metering,
  Kill Bill / Lago for subscription billing, and publicly described
  FinTech ledger work for centledger — and each README credits that
  inspiration without claiming affiliation, a fork, or copied code.
- **Synthetic data only.** No real customers, no real usage, no real
  money, no client names. Demo customers are named `customer-acme`,
  `customer-globex`, `customer-initech` precisely so they cannot be
  mistaken for real ones.
- **No invented numbers.** Load-test figures, latency, and scale
  claims are either measured (with method + hardware recorded) or
  labelled as targets / to be measured. Nothing in these repos presents
  another project's figures as the author's own.
