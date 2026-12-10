-- meterflow V1 — initial schema.
-- Original schema for this project. The constraints do the heavy lifting:
--   * usage_events (transaction_id, subject) UNIQUE  -> idempotent ingestion
--   * aggregated_usage (subject, metric, window, start) UNIQUE -> safe upserts
--   * credit_ledger is append-only (no UPDATE/DELETE in the app)

CREATE TABLE IF NOT EXISTS billable_metrics (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name             VARCHAR(128) NOT NULL,
    description      VARCHAR(512),
    aggregation_type VARCHAR(16)  NOT NULL DEFAULT 'SUM',
    unit             VARCHAR(64),
    active           BOOLEAN      NOT NULL DEFAULT TRUE,
    CONSTRAINT uq_billable_metrics_name UNIQUE (name)
);

CREATE TABLE IF NOT EXISTS usage_events (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id VARCHAR(128) NOT NULL,
    subject        VARCHAR(128) NOT NULL,
    type           VARCHAR(128) NOT NULL,
    value          NUMERIC(19, 4) NOT NULL DEFAULT 0,
    occurred_at    TIMESTAMPTZ NOT NULL,
    received_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    source         VARCHAR(16)  NOT NULL DEFAULT 'REST',
    properties_json TEXT,
    CONSTRAINT uq_usage_events_transaction_subject UNIQUE (transaction_id, subject)
);
CREATE INDEX IF NOT EXISTS idx_usage_events_subject_time ON usage_events (subject, occurred_at);
CREATE INDEX IF NOT EXISTS idx_usage_events_type_time   ON usage_events (type, occurred_at);

CREATE TABLE IF NOT EXISTS aggregated_usage (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    subject      VARCHAR(128) NOT NULL,
    metric_name  VARCHAR(128) NOT NULL,
    window_type  VARCHAR(16)  NOT NULL,
    window_start TIMESTAMPTZ NOT NULL,
    window_end   TIMESTAMPTZ NOT NULL,
    sum_value    NUMERIC(19, 4) NOT NULL DEFAULT 0,
    event_count  BIGINT NOT NULL DEFAULT 0,
    max_value    NUMERIC(19, 4),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_aggregated_usage_window
        UNIQUE (subject, metric_name, window_type, window_start)
);
CREATE INDEX IF NOT EXISTS idx_aggregated_usage_subject_window
    ON aggregated_usage (subject, window_start);

CREATE TABLE IF NOT EXISTS entitlements (
    id                      BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    subject                 VARCHAR(128) NOT NULL,
    metric_name             VARCHAR(128) NOT NULL,
    included_units          NUMERIC(19, 4) NOT NULL DEFAULT 0,
    overage_price_per_unit  NUMERIC(19, 6),
    credit_balance          NUMERIC(19, 4) NOT NULL DEFAULT 0,
    period_start            TIMESTAMPTZ NOT NULL,
    period_end              TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_entitlements_subject_metric UNIQUE (subject, metric_name)
);
CREATE INDEX IF NOT EXISTS idx_entitlements_subject ON entitlements (subject);

CREATE TABLE IF NOT EXISTS credit_ledger (
    id                       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    subject                  VARCHAR(128) NOT NULL,
    metric_name              VARCHAR(128) NOT NULL,
    amount                   NUMERIC(19, 4) NOT NULL,
    balance_after            NUMERIC(19, 4) NOT NULL,
    type                     VARCHAR(32)  NOT NULL,
    reference_transaction_id VARCHAR(128),
    created_at               TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_credit_ledger_subject_time
    ON credit_ledger (subject, created_at);

-- Seed billable metrics (synthetic demo data only).
INSERT INTO billable_metrics (name, description, aggregation_type, unit) VALUES
    ('api_calls',   'Billable API calls',            'SUM', 'calls'),
    ('tokens_used', 'LLM / inference tokens used',   'SUM', 'tokens'),
    ('active_seats','Peak active seats in window',   'MAX', 'seats')
ON CONFLICT (name) DO NOTHING;

-- Seed one demo entitlement (synthetic): customer-acme, 1,000,000 api_calls
-- included per month, $0.001 per extra call, $50.00 prepaid credits.
INSERT INTO entitlements
    (subject, metric_name, included_units, overage_price_per_unit,
     credit_balance, period_start, period_end)
VALUES
    ('customer-acme', 'api_calls', 1000000, 0.001, 50.00,
     '2026-12-01T00:00:00Z', '2027-01-01T00:00:00Z')
ON CONFLICT (subject, metric_name) DO NOTHING;

-- Seed ledger row for the opening balance above, so the invariant
-- "credit_balance = SUM(credit_ledger.amount)" holds from the start
-- (see scripts/reconcile.sql, query 4).
INSERT INTO credit_ledger
    (subject, metric_name, amount, balance_after, type, created_at)
SELECT 'customer-acme', 'api_calls', 50.00, 50.00, 'TOP_UP', NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM credit_ledger
    WHERE subject = 'customer-acme' AND metric_name = 'api_calls'
      AND type = 'TOP_UP' AND amount = 50.00);
