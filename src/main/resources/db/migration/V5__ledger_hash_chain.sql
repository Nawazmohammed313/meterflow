-- meterflow V5 — hash chain for the append-only credit ledger (ADR-0017).
-- entry_hash is the SHA-256 of an entry's fields plus previous_hash;
-- previous_hash is the previous entry's entry_hash for the same
-- (subject, metric), or 'GENESIS' for the first chained entry
-- (see ledger/LedgerHashChain). Rows written before the chain existed
-- (including the V1 opening-balance seed) keep NULL hashes and are
-- skipped by verification — the chain is judged from the first hashed
-- entry. No existing row is modified: the ledger stays append-only.
ALTER TABLE credit_ledger ADD COLUMN IF NOT EXISTS previous_hash VARCHAR(64);
ALTER TABLE credit_ledger ADD COLUMN IF NOT EXISTS entry_hash VARCHAR(64);
