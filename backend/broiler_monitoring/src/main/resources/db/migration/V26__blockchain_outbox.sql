-- V25 stored local wall-clock timestamps and demonstration hashes. Preserve those
-- records as legacy mock evidence: never retroactively present them as SHA-256/JCS anchors.
UPDATE batch_events SET schema_version = 'legacy-0', blockchain_status = 'MOCK',
    verification_status = 'NOT_CHECKED', error_code = 'LEGACY_SCHEMA',
    error_message = 'Историческая тестовая запись; требуется новое событие для регистрации по протоколу 1.0';

ALTER TABLE batch_events ALTER COLUMN occurred_at TYPE timestamptz
    USING occurred_at AT TIME ZONE 'UTC';
ALTER TABLE batch_events ALTER COLUMN registered_at TYPE timestamptz
    USING registered_at AT TIME ZONE 'UTC';
ALTER TABLE batch_events ALTER COLUMN verified_at TYPE timestamptz
    USING verified_at AT TIME ZONE 'UTC';
-- Historical wall-clock times are retained in UTC representation without claiming
-- that their original server time zone is known. Legacy events cannot be verified.
ALTER TABLE batch_events ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE batch_events DROP CONSTRAINT fk_batch_events_batch;
ALTER TABLE batch_events ADD CONSTRAINT fk_batch_events_batch
    FOREIGN KEY (batch_id) REFERENCES batches(id) ON DELETE RESTRICT;

CREATE TABLE blockchain_outbox (
    event_id uuid PRIMARY KEY REFERENCES batch_events(id) ON DELETE RESTRICT,
    event_hash varchar(64) NOT NULL CHECK (event_hash ~ '^[0-9a-f]{64}$'),
    mode varchar(16) NOT NULL CHECK (mode IN ('DISABLED', 'LOCAL', 'TESTNET')),
    chain_id bigint NOT NULL,
    contract_address varchar(255) NOT NULL,
    signed_transaction text,
    nonce numeric(78, 0),
    transaction_hash varchar(255),
    block_number bigint,
    block_hash varchar(255),
    attempt_count integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL,
    submitted_at timestamptz,
    version bigint NOT NULL DEFAULT 0
);
CREATE INDEX idx_blockchain_outbox_due ON blockchain_outbox(next_attempt_at);
CREATE UNIQUE INDEX uq_blockchain_reserved_nonce ON blockchain_outbox(chain_id, nonce)
    WHERE nonce IS NOT NULL;
