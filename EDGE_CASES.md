# MeterFlow — edge cases handled

Every row below is implemented in code and covered by a named test in
this repo. "Behaviour" is what the system does; "Test" is the test that
pins it. Nothing in this file is aspirational: if it is not in code and
in a test, it is listed under **Known gaps** instead.

Verification status (Dec 2026): the Java tests in this file were written
in a build VM without Java/Maven/Docker, so they are **not yet run**.
`mvn test` must be run in CI / a dev machine before treating them as
green; see "Verification" at the bottom.

Inspiration credit: the metering model follows the OpenMeter model
(CloudEvents-style usage events, windowed aggregation, entitlements
with prepaid credits).

## Ingestion & dedup

| Edge case | Behaviour | Test |
|---|---|---|
| Retry with the same `transaction_id` | Second ingest is `DUPLICATE`, not counted again | `IdempotentIngestionTest.retryWithSameTransactionIdIsDuplicate` |
| Two concurrent ingests, same id | Exactly one ACCEPTED; the loser hits the Postgres unique constraint and gets `DUPLICATE` | `IdempotentIngestionTest.concurrentDuplicateIsAbsorbedByUniqueConstraint` |
| Redis flushed / unavailable | Postgres unique constraint still dedups (simulated by `DataIntegrityViolationException`) | `IdempotentIngestionTest` (see class javadoc); `IngestionEdgeCasesTest.redisOutageStillIngestsViaPostgres` |
| Redis outage on the fast path | `setIfAbsent` failure is caught, logged, and ingestion falls through to Postgres instead of 500ing a valid event | `IngestionEdgeCasesTest.redisOutageStillIngestsViaPostgres` |
| Same `transaction_id`, different subject | Independent — the key is (`transaction_id`, `subject`) | `IdempotentIngestionTest.sameTransactionIdDifferentSubjectIsNotDuplicate` |
| Different `transaction_id`s | Independent | `IdempotentIngestionTest.differentTransactionIdsAreIndependent` |
| Replay / backfill of an accepted event | `DUPLICATE`; aggregation runs exactly once, never double-counts | `IngestionEdgeCasesTest.duplicateReplayDoesNotReAggregate` |
| Kafka consumer crash mid-batch | Ack happens only after `ingest` returns, so a crash re-delivers and dedup absorbs it | `KafkaConsumerEdgeCasesTest` + `KafkaEventConsumerTest` (see runbook) |
| Kafka record that throws (e.g. DB down) | Published to `usage-events-dlq` (keyed by subject) and acked — one bad record never stalls the partition | `KafkaEventConsumerTest.failedIngestGoesToDlqAndAcks` |
| Duplicate Kafka delivery | Acks, DLQ untouched | `KafkaConsumerEdgeCasesTest.duplicateResultAcksWithoutDlq` |
| Invalid Kafka event (validation failure) | DLQ + ack | `KafkaConsumerEdgeCasesTest.invalidEventGoesToDlqAndAcks` |
| Successful Kafka ingest | Never touches the DLQ | `KafkaEventConsumerTest.successfulIngestDoesNotTouchDlq` |

## Event validation (REST and Kafka — same gate)

`EventValidator` runs in `EventIngestionService.ingest`, so the Kafka
path enforces the same rules as `@Valid` on the REST path. A validation
failure is a 400 on REST (`GlobalExceptionHandler` maps
`IllegalArgumentException` → 400) and a DLQ record on Kafka.

| Edge case | Behaviour | Test |
|---|---|---|
| Null event | Rejected | `EventValidatorTest.nullRequestIsRejected`, `IngestionEdgeCasesTest.nullRequestIsRejected` |
| Blank `transaction_id` / `subject` / `type` | Rejected — without an idempotency key an event cannot be deduped; without a subject it cannot be billed | `EventValidatorTest.blankIdentifiersAreRejected` |
| Null / negative `value` | Rejected — negative usage is not a refund (refunds are credit-ledger operations) | `EventValidatorTest.nullOrNegativeValueIsRejected` |
| Zero `value` | Accepted (heartbeat / no-op event) | `EventValidatorTest.zeroValueIsAccepted` |
| `value` with > 4 decimals | Rejected — the column is `NUMERIC(19,4)`; previously this failed at insert, *after* the Redis key was claimed | `EventValidatorTest.valueWithMoreThanFourDecimalsIsRejected` |
| Null `occurred_at` | Rejected | `EventValidatorTest.nullOccurredAtIsRejected` |
| Clock skew: event up to 5 min in the future | Accepted (producer clocks drift) | `EventValidatorTest.eventWithinClockSkewIsAccepted` |
| Clock skew: event > 5 min in the future | Rejected with a "check the producer clock" message — a skewed producer cannot create future windows | `EventValidatorTest.eventBeyondClockSkewIsRejected`, `IngestionEdgeCasesTest.futureEventBeyondSkewIsRejected` |
| Late-arriving event (30 days old) | Accepted — lands in its `occurred_at` window, not the received window | `EventValidatorTest.lateArrivingEventIsAccepted`, `AggregationEdgeCasesTest.lateArrivingEventLandsInItsOccurredWindow` |
| Malformed event | Rejected **before** claiming an idempotency key — a fixed retry with the same `transaction_id` must not look like a duplicate | `IngestionEdgeCasesTest.malformedEventIsRejectedBeforeClaimingAnIdempotencyKey` |

## Aggregation windows

| Edge case | Behaviour | Test |
|---|---|---|
| Event exactly on an hour boundary (18:00:00) | Belongs to the 18:00 window (truncation is a floor) | `AggregationEdgeCasesTest.eventExactlyOnHourBoundaryBelongsToThatHour` |
| Event 1 ms before the boundary (17:59:59.999) | Belongs to the 17:00 window | `AggregationEdgeCasesTest.eventOneMillisecondBeforeBoundaryBelongsToPreviousHour` |
| Out-of-order events | Both aggregate into the same windows; SUM/COUNT/MAX commute, so arrival order cannot change the result | `AggregationEdgeCasesTest.outOfOrderEventsBothAggregateIntoTheSameWindows` |
| Empty window query | Returns an empty list, not null / error | `AggregationEdgeCasesTest.emptyWindowQueryReturnsEmptyListNotNull` |
| Event for an undefined metric type | Still aggregated — ingestion never blocks on a missing metric definition | pre-existing `AggregationService` behaviour, `AggregationServiceTest.eventUpdatesHourlyAndDailyWindows` |
| `windowStartFor` / `truncateToDay` | Floor to window start, never round | `AggregationEdgeCasesTest.windowStartForFloorsToWindowStart` |

## Entitlements & prepaid credits

| Edge case | Behaviour | Test |
|---|---|---|
| Usage inside the allowance | Free — no ledger interaction | `EntitlementServiceTest.usageInsideAllowanceIsFree` |
| Usage exactly at the allowance | Free (boundary is inclusive) | `EntitlementEdgeCasesTest.usageExactlyAtAllowanceIsFree` |
| Event straddling the allowance | Only the overage part is charged (e.g. 95 prior + 10 event, allowance 100 → 5 units × price) | `EntitlementEdgeCasesTest.eventStraddlingAllowanceChargesOnlyTheOveragePart` |
| Usage above the allowance | Debits prepaid credits in the same transaction as the aggregation | `EntitlementServiceTest.usageAboveAllowanceDebitsCredits` |
| Credit balance exactly covers the charge | Fully spent to 0.00 — the `>=` comparison allows exact cover | `EntitlementEdgeCasesTest.creditBalanceExactlyCoveringChargeIsFullySpent` |
| Credits exhausted | Event is still counted; an `OVERAGE_EXCEEDED` ledger entry flags it for invoicing — never silently dropped | `EntitlementEdgeCasesTest.overageBeyondBalanceIsFlaggedNeverDropped` |
| Usage outside the entitlement period | Counted, but not billed against this period's allowance/credits (an event exactly at `periodEnd` belongs to the next period) | `EntitlementEdgeCasesTest.usageOutsideEntitlementPeriodIsCountedNotBilled`, `...eventExactlyAtPeriodEndBelongsToNextPeriod` |
| Negative / zero top-up | Rejected — a negative top-up would silently drain credits; a zero top-up would write a meaningless ledger row | `EntitlementEdgeCasesTest.negativeOrZeroTopUpIsRejected` |
| Top-up with no entitlement | Rejected | `EntitlementEdgeCasesTest.topUpOnMissingEntitlementThrows` |

## Rate limiting & batches

| Edge case | Behaviour | Test |
|---|---|---|
| Bucket full | Allowed | `RateLimitServiceTest.allowsWhenBucketHasTokens` |
| Bucket empty | Denied (429 + `Retry-After`) | `RateLimitServiceTest.deniesWhenBucketIsEmpty` |
| Redis down | Fails open — ingestion continues, loudly logged | `RateLimitServiceTest.failsOpenWhenRedisIsDown` |
| Null / blank API key | Bucketed as `anonymous`, never a null Redis key | `RateLimitEdgeCasesTest.nullApiKeyIsBucketedAsAnonymous`, `...blankApiKeyIsBucketedAsAnonymous` |
| `Retry-After` of 0 | Fixed: minimum 1s (60/600 used to be 0, i.e. "retry now") | `RateLimitEdgeCasesTest.retryAfterIsAtLeastOneSecond` |
| Batch of exactly 100 | Accepted | `EventIngestionControllerBatchTest.batchOfExactly100IsAccepted` |
| Batch of 101 | Whole batch rejected (400) | `EventIngestionControllerBatchTest.batchOver100IsRejectedWhole` |
| One bad event in a batch | That event becomes a `FAILED` result; the rest of the batch still lands. Previously an exception aborted the batch mid-stream — earlier events committed, later events silently lost, caller got a 500 with no per-event account | `EventIngestionControllerBatchTest.oneBadEventBecomesFailedResultNotBatchFailure` |

## Failure modes & runbook

What happens, what is logged, where it goes, how to replay safely:

1. **Ingestion 400** — validation failure (see table above). Fix the
   producer; the event was never counted and no idempotency key was
   claimed, so a corrected retry with the same `transaction_id` is safe.
2. **Ingestion 429** — token bucket exhausted. Honour `Retry-After`
   (≥ 1s); do not retry in a tight loop. The event was not counted.
3. **DLQ record** (`usage-events-dlq`, keyed by subject) — see
   `docs/runbooks/dlq-replay.md`: inspect the record, replay through
   the REST API (single or batch ≤ 100) so you get a per-event result.
   `202 ACCEPTED` = it had not landed; `200 DUPLICATE` = it had already
   landed and nothing changed. Never delete DLQ records to "clear" the
   queue, and never hand-edit a record before replaying — fix the
   producer instead.
4. **Crash mid-batch / mid-consume** — un-acked Kafka records are
   re-delivered; `transaction_id` dedup makes the re-delivery a
   `DUPLICATE`. For REST batches, each event is its own transaction:
   re-send the batch and check the per-event results — accepted events
   come back `DUPLICATE`, failed ones can be fixed and retried.
5. **Aggregates look wrong** — aggregates are derived from raw events
   (`usage_events` is the audit trail). Recompute a window from raw
   events and compare; a replay never double-counts because ingestion
   dedups first.
6. **`OVERAGE_EXCEEDED` entries** — usage arrived after credits ran
   out. Top up credits or invoice the overage; the usage rows themselves
   are already counted and must not be re-sent.

## Known gaps (honest, not hidden)

- **Batch bean validation:** `@Valid` on the batch endpoint still
  rejects the *whole* batch with a 400 if any element fails bean
  validation (e.g. a negative `value`), before the per-event `FAILED`
  handling runs. Per-event isolation covers service-level failures
  (skew, scale, downstream errors); a future change could validate
  elements one by one in the service instead.
- **No auth/RBAC and no full RLS tenant isolation yet** (roadmap,
  `SECURITY.md`). Subjects are strings; there is no per-tenant
  authentication in v0.1.
- **High-volume aggregation** stays synchronous by design (see ADR-0003);
  at very high volume it would move to a stream processor.

## Verification

```bash
mvn test          # needs Java 21 + Maven + network for deps
```

Java tests were written in a VM without Java/Maven/Docker and have not
been run yet. Do not claim a green build until `mvn test` has actually
passed.
