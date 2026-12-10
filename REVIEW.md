# Reviewing this project — meterflow in 2 minutes

## What problem it solves

Usage-based billing lives or dies on one question: *was this usage
counted exactly once?* A retry, a Kafka redelivery, or a crash
mid-ingest must never double-bill a customer, and every aggregate a
billing run reads must reconcile back to raw events. meterflow is a
small, original metering platform that answers that question with
code and tests, not adjectives: Java 21 / Spring Boot 3, Kafka,
PostgreSQL, Redis, Prometheus + Grafana.

## First 3 files to open

1. **`src/main/java/com/meterflow/ingestion/EventIngestionService.java`**
   — the whole ingest in one transaction: Redis fast-path dedup, the
   Postgres unique constraint that is the real guarantee, then
   aggregation and credits. Read the class comment first; it states
   the ordering invariant (Postgres before Redis) that makes
   retry-after-crash safe.
2. **`src/test/java/com/meterflow/ingestion/IdempotentIngestionTest.java`**
   — the tests that prove the headline claim: plain retry, concurrent
   duplicate (unique-constraint path), and same id with a different
   subject. Plus `src/test/java/com/meterflow/integration/IngestionIntegrationTest.java`
   for the same claim against real Postgres + Kafka + Redis.
3. **`docs/adr/0002-idempotency-transaction-id.md`** — the decision,
   the alternatives rejected (Redis-only, producer-only idempotence,
   distributed locks), and why. If you only read one ADR, read this one.

Then, if you have another minute: `aggregation/AggregationService.java`
(the upsert), `entitlement/EntitlementService.java` (ledger debits and
overage flagging), and `docs/runbooks/dlq-replay.md`.

## Design decisions to probe

- *"Why is the unique constraint the guarantee, not Redis?"* —
  Redis can be flushed or evicted; the constraint cannot. Ask what
  happens when both a Redis hit and a constraint violation occur.
- *"Why is aggregation synchronous here, and when would you move it
  to Kafka Streams?"* — see ADR-0003 and ADR-0007. The answer should
  name a trigger (volume, a second consumer), not just a technology.
- *"A customer says they were double-counted. What do you do first?"*
  — see `docs/runbooks/incident.md` §2 and `scripts/reconcile.sql`.
  The right first move is a query, not a delete.
- *"Where does the credit balance come from, and what if it disagrees
  with the ledger?"* — the ledger is the truth; the balance is a
  cached total (see the incident runbook §5).

## 3 interview talking points

1. **Idempotency as a correctness property, not a feature flag.**
   Two layers (Redis fast path + Postgres constraint), ordering
   chosen so a crash is safe, and tests for the race — not just the
   happy path.
2. **Reconciliation by construction.** Raw events are immutable,
   aggregates are upserts keyed by window, and credits are an
   append-only ledger, so any number in the system can be re-derived
   from its source. `scripts/reconcile.sql` is the check.
3. **Knowing what not to build.** No Stripe in meterflow (ADR-0009),
   no outbox until a second service needs it (ADR-0007), ClickHouse
   optional (ADR-0004), no production IdP claimed where there is
   only a demo issuer (`docs/security.md`, ADR-0013). Each "no"
   names where the concern *is* demonstrated in the portfolio
   instead.

## Honest scope

- Original code, inspired by OpenMeter's metering *domain* — not a
  fork, no copied code, no affiliation with OpenMeter. All demo data
  is synthetic; there are no real customers, no revenue, and no
  production traffic behind any number here.
- No load-test numbers have been measured yet
  (`load-tests/RESULTS.md` says so explicitly); latency figures in
  this repo are targets with a stated reproduction method.
- OAuth2/JWT + RBAC + scoped API keys are implemented behind a
  local demo issuer (ADR-0013); no full multi-tenant RLS in
  meterflow — subject allow-list only. RLS is demonstrated in the
  sibling project centledger; see `PORTFOLIO.md` for how the three
  projects fit together.
