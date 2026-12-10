-- meterflow V2 — dedup marker for the async aggregation worker (ADR-0011).
-- One row per transaction_id the worker has applied. The marker is
-- written in the same transaction as the aggregation upserts, so a
-- Kafka redelivery applies nothing. See AggregationApplier.
CREATE TABLE IF NOT EXISTS aggregation_processed (
    transaction_id VARCHAR(128) PRIMARY KEY,
    subject        VARCHAR(128) NOT NULL,
    processed_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_aggregation_processed_subject_time
    ON aggregation_processed (subject, processed_at);
