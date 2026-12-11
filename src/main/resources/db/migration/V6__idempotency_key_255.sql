-- meterflow V6 — idempotency keys up to 255 chars (ADR-0014).
-- Stripe's Idempotency-Key limit is 255 chars; meterflow's was 128.
-- Every column that carries a transaction_id moves together, so a key
-- accepted at the edge cannot be truncated by a downstream table.
ALTER TABLE usage_events ALTER COLUMN transaction_id TYPE VARCHAR(255);
ALTER TABLE aggregation_processed ALTER COLUMN transaction_id TYPE VARCHAR(255);
ALTER TABLE dlq_events ALTER COLUMN transaction_id TYPE VARCHAR(255);
ALTER TABLE credit_ledger ALTER COLUMN reference_transaction_id TYPE VARCHAR(255);
