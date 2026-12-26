-- Tomato Live V007 Schema Migration (Phase 6 & Phase 7 — SQLite / Turso libSQL compatible)
-- Adds:
--   1. Optional nullable customer delivery coordinates (delivery_latitude, delivery_longitude) on orders
--      (NEVER hardcoded fake coordinates; ETA clearly reports unavailable when absent)
--   2. order_delay_classifications table storing evidence-backed delay reason classifications

ALTER TABLE orders ADD COLUMN delivery_latitude REAL;
ALTER TABLE orders ADD COLUMN delivery_longitude REAL;

CREATE TABLE IF NOT EXISTS order_delay_classifications (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    category TEXT NOT NULL
        CHECK (category IN (
            'RESTAURANT_PREPARATION_DELAY',
            'RIDER_UNAVAILABLE',
            'DISPATCH_DELAY',
            'RIDER_LOCATION_STALE',
            'TRAFFIC_OR_TRAVEL_DELAY',
            'PAYMENT_DELAY',
            'UNKNOWN'
        )),
    confidence REAL NOT NULL CHECK (confidence >= 0.0 AND confidence <= 1.0),
    evidence_json TEXT NOT NULL,
    summary TEXT NOT NULL,
    source TEXT NOT NULL DEFAULT 'DETERMINISTIC'
        CHECK (source IN ('DETERMINISTIC', 'LLM_ASSISTED')),
    classified_at TEXT NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_order_delay_classifications_order_time
    ON order_delay_classifications (order_id, classified_at DESC);

CREATE INDEX IF NOT EXISTS idx_order_delay_classifications_category
    ON order_delay_classifications (category, classified_at DESC);
