# ADR-0016: Pricing as a stream zipped to usage

- Status: Accepted
- Date: 2026-12-10
- Parent: ADR-0014 (Stripe model)

## Context

Stripe's usage-based billing turns pricing into "a stream of changes"
and zips it against the usage-event stream. The reason is delayed
events: if the price is baked into the raw event at ingest time, a
price change makes every event ingested before it wrong, and an event
that arrives late is rated at the wrong price — the price in force
when it was *processed*, not when the usage *happened*.

meterflow previously read the price from the entitlement row at the
moment the event was applied (`overage_price_per_unit`, "now"). A
price change mid-period silently repriced earlier usage in any
replay, and a delayed event was rated at the current price. The raw
event carried no price, which was already right; the lookup was the
problem.

## Decision

- **`pricing/PricingService`** holds the price stream: one
  append-only list of `PriceChange` (metric, price in milli-cents per
  unit, effectiveFrom) per metric, kept sorted by effectiveFrom.
  Rating is a lookup — the latest change with `effectiveFrom <=
  occurred_at` — never "the current price".
- **Integer money in the stream.** Unit prices are `long`
  milli-cents (thousandths of a cent): the seeded $0.001/call is 100
  milli-cents, exactly. Rating multiplies units by the milli-cent
  price in exact `BigDecimal` maths and rounds half-up to whole cents
  (`long`) per event. That rounding rule is stated in `RatedUsage`
  and in the tests — sub-cent unit prices cannot produce whole-cent
  charges without one, and a silent remainder is worse than a stated
  rule.
- **`EntitlementService` zips at apply time.** For each overage
  event it asks the stream for the price in force at the event's
  `occurred_at`. If the stream holds no price for that metric at that
  instant, it falls back to the entitlement's stored price — the
  pre-change behaviour, preserved exactly. An entitlement with no
  stored price *and* no stream price is unbilled, as before.
- **Seeding.** `PricingBootstrap` (an `ApplicationRunner`) publishes
  each entitlement's stored overage price into the stream at startup,
  effective from the entitlement's period start. Later publishes
  supersede from their own effectiveFrom; the seed never overwrites a
  later change.
- **Scope.** This is the pricing *stream*, not a pricing catalogue.
  There is no price-change API yet — changes arrive via `publish`
  from the bootstrap, and an admin endpoint is a follow-up. The
  entitlement row remains the policy record (included units, period).

## Consequences

- A price change mid-period prices earlier events at the old price
  and later events at the new one — including in replays, because the
  lookup is by `occurred_at`, not by processing time.
- A delayed event is rated at the price that applied when the usage
  happened, which is the behaviour Stripe's stream exists to give.
- Stored money is unchanged: the ledger still stores exact-decimal
  `NUMERIC(19,4)` dollars, converted from the rated whole cents.
  Rating in cents while storing in decimal dollars is deliberate and
  stated — it is not a migration to cents-as-BIGINT storage. That
  migration (entitlements + ledger columns to `BIGINT` cents) is a
  real follow-up: it touches the API, the seeds, the frontend, and
  every test that asserts dollar amounts, and it was not attempted
  here because it would have hidden the pricing-stream change inside
  a storage migration. Until it lands, the invariant is "no float,
  ever" (exact decimal or integer cents), not "cents in every column".

## Alternatives considered

- **Price baked into the raw event at ingest (rejected):** the Stripe
  failure mode above — a price change corrupts history, and delayed
  events cannot be rated correctly.
- **Price read from the entitlement row at apply time, as before
  (rejected as the only source):** correct only while prices never
  change mid-period. Prices change; the stream is the fix.
- **Cents-as-BIGINT for the stored columns now (deferred, not
  rejected):** the right end state for stored money, but a storage
  migration, not a pricing change. Deferred so this change stays
  reviewable; the follow-up is recorded here, not forgotten.
