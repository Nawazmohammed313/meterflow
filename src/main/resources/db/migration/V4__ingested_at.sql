-- meterflow V4 — pre-ingestion edge stamp for reconciliation (ADR-0017).
-- ingested_at is the instant the edge first saw the event, captured once
-- before validation, before the fast path and the slow path split
-- (see stream/EdgeEventEnvelope). It is what the two paths are
-- reconciled on: occurred_at is the client's clock, received_at is the
-- database default at insert time, and neither is shared by both paths.
-- Backfilled from received_at for pre-V4 rows (the closest available
-- approximation of when the edge saw them).
ALTER TABLE usage_events ADD COLUMN IF NOT EXISTS ingested_at TIMESTAMPTZ;
UPDATE usage_events SET ingested_at = received_at WHERE ingested_at IS NULL;
ALTER TABLE usage_events ALTER COLUMN ingested_at SET NOT NULL;
ALTER TABLE usage_events ALTER COLUMN ingested_at SET DEFAULT NOW();
CREATE INDEX IF NOT EXISTS idx_usage_events_ingested_at
    ON usage_events (subject, ingested_at);
