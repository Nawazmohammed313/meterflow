-- meterflow V3 — scalability indexes + durable DLQ table (ADR-0010).
-- Index map (query each serves): docs/scalability.md.

-- Composite for the ingest dedup read and subject+type history scans.
CREATE INDEX IF NOT EXISTS idx_usage_events_subject_type_time
    ON usage_events (subject, type, occurred_at);

-- Retention / cleanup scans by arrival time (oldest-first deletes).
CREATE INDEX IF NOT EXISTS idx_usage_events_received_at
    ON usage_events (received_at);

-- Credit-ledger history per subject+metric (entitlement reads, audit).
CREATE INDEX IF NOT EXISTS idx_credit_ledger_subject_metric_time
    ON credit_ledger (subject, metric_name, created_at);

-- Durable dead-letter queue (see model/DlqEvent.java). Kafka's
-- usage-events-dlq topic is the transport; this table is the ops work
-- queue: queryable, countable, replayable one event at a time.
-- Rows are never deleted — the DLQ is an audit trail.
CREATE TABLE IF NOT EXISTS dlq_events (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id   VARCHAR(128) NOT NULL,
    subject          VARCHAR(128) NOT NULL,
    payload_json     TEXT NOT NULL,
    error_message    TEXT,
    source_topic     VARCHAR(128) NOT NULL,
    status           VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    replayed_at      TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_dlq_events_status_created
    ON dlq_events (status, created_at);
CREATE INDEX IF NOT EXISTS idx_dlq_events_transaction_subject
    ON dlq_events (transaction_id, subject);
