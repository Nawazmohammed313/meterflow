# ADR-0009: No Stripe integration in meterflow (Stripe webhook handling lives in centledger)

- Status: Accepted
- Date: 2026-12-09

## Context

A metering service sits upstream of billing, and billing often talks
to Stripe. Should meterflow handle Stripe webhooks (subscription
changes, payment failures) itself?

## Decision

**No Stripe integration in meterflow.** meterflow takes no money,
stores no payment instrument, and talks to no payment provider. Its
job ends at trustworthy aggregates + a credit ledger. Payment
collection, dunning, and subscription state live downstream.

Stripe webhook handling — signature verification, idempotent webhook
processing (a retried/duplicated/out-of-order webhook must never
double-charge), subscription-state drift detection, and dunning — is
demonstrated in the sibling project **centledger**, where it belongs:
the multi-tenant SaaS billing ledger is the system that owns the
Stripe relationship.

## Alternatives considered

- **Meterflow owns Stripe webhooks:** rejected. It would couple the
  high-volume metering path to a payment provider's delivery semantics
  and give the metering service a second system of record
  (Stripe's subscription state) to keep in sync.
- **Meterflow consumes billing events from centledger/ledgerflow:**
  a legitimate future integration (e.g. "stop metering a cancelled
  subscription"), but it is a consumer relationship over Kafka/API,
  not a Stripe integration in meterflow.

## Consequences

- meterflow has no Stripe keys, no webhook endpoint, and no test-mode
  payment dependency — the local stack is Postgres + Kafka + Redis only.
- A reviewer who wants to see Stripe webhook idempotency should open
  centledger, not this repo; a reviewer who wants to see metering
  idempotency should open this repo (ADR-0002). The portfolio splits
  the concerns deliberately — see `PORTFOLIO.md`.
