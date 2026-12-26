-- Tomato Live V005 Schema Migration (Phase 3 — Payment Integration & Webhook Security)
-- SQLite / Turso libSQL compatible.
-- Preserves existing payments table data while adding:
--   1. SUCCESS status alongside SUCCEEDED (Phase 1 compatibility), plus processed_at column
--   2. payment_transactions audit ledger
--   3. webhook_events replay/duplicate protection table with UNIQUE event ID

PRAGMA foreign_keys = OFF;

CREATE TABLE IF NOT EXISTS payments_v5 (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL UNIQUE,
    provider_payment_id TEXT UNIQUE,
    webhook_event_id TEXT UNIQUE,
    amount_cents INTEGER NOT NULL CHECK (amount_cents >= 0),
    currency TEXT NOT NULL DEFAULT 'USD',
    status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'SUCCESS', 'SUCCEEDED', 'FAILED', 'REFUNDED')),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    processed_at TEXT,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

INSERT INTO payments_v5 (
    id, order_id, provider_payment_id, webhook_event_id,
    amount_cents, currency, status, created_at, updated_at, processed_at
)
SELECT
    id, order_id, provider_payment_id, webhook_event_id,
    amount_cents, currency, status, created_at, updated_at,
    CASE WHEN status IN ('SUCCEEDED', 'FAILED', 'REFUNDED') THEN updated_at ELSE NULL END
FROM payments;

DROP TABLE payments;
ALTER TABLE payments_v5 RENAME TO payments;

CREATE INDEX IF NOT EXISTS idx_payments_status
    ON payments (status, updated_at);

CREATE TABLE IF NOT EXISTS payment_transactions (
    id TEXT PRIMARY KEY,
    payment_id TEXT NOT NULL,
    order_id TEXT NOT NULL,
    provider_reference TEXT,
    webhook_event_id TEXT,
    event_type TEXT NOT NULL,
    amount_cents INTEGER NOT NULL CHECK (amount_cents >= 0),
    currency TEXT NOT NULL DEFAULT 'USD',
    status TEXT NOT NULL
        CHECK (status IN ('PENDING', 'SUCCESS', 'SUCCEEDED', 'FAILED', 'REFUNDED')),
    raw_summary TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    processed_at TEXT,
    FOREIGN KEY (payment_id) REFERENCES payments (id) ON DELETE CASCADE,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_payment_transactions_payment
    ON payment_transactions (payment_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_payment_transactions_order
    ON payment_transactions (order_id, created_at DESC);

CREATE TABLE IF NOT EXISTS webhook_events (
    event_id TEXT PRIMARY KEY,
    event_type TEXT NOT NULL,
    order_id TEXT,
    amount_cents INTEGER,
    signature_timestamp INTEGER NOT NULL,
    payload_sha256 TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'PROCESSED'
        CHECK (status IN ('PROCESSED', 'REJECTED')),
    created_at TEXT NOT NULL,
    processed_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_webhook_events_order
    ON webhook_events (order_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_webhook_events_type_time
    ON webhook_events (event_type, processed_at DESC);

PRAGMA foreign_keys = ON;
