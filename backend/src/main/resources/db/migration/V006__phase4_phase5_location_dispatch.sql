-- Tomato Live V006 Schema Migration (Phase 4 & Phase 5 — SQLite / Turso libSQL compatible)
-- Adds:
--   1. UNAVAILABLE status on riders table (default max_capacity = 2 preserved)
--   2. CANCELLED status and attempt_number on dispatch_offers table
--   3. Metrics & retry tracking columns on dispatch_events transactional outbox table
--   4. Selective rider_location_history table (significant moves/events ONLY — never 5s GPS pings)

PRAGMA foreign_keys = OFF;

-- 1. Rebuild riders table to support UNAVAILABLE status alongside OFFLINE/AVAILABLE/BUSY/SUSPENDED
CREATE TABLE IF NOT EXISTS riders_v6 (
    id TEXT PRIMARY KEY,
    display_name TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'OFFLINE'
        CHECK (status IN ('OFFLINE', 'AVAILABLE', 'BUSY', 'UNAVAILABLE', 'SUSPENDED')),
    active_orders INTEGER NOT NULL DEFAULT 0 CHECK (active_orders >= 0),
    max_capacity INTEGER NOT NULL DEFAULT 2 CHECK (max_capacity >= 1),
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    CHECK (active_orders <= max_capacity)
);

INSERT INTO riders_v6 (
    id, display_name, status, active_orders, max_capacity, version, created_at, updated_at
)
SELECT
    id, display_name, status, active_orders, max_capacity, version, created_at, updated_at
FROM riders;

DROP TABLE riders;
ALTER TABLE riders_v6 RENAME TO riders;

CREATE INDEX IF NOT EXISTS idx_riders_available_capacity
    ON riders (status, active_orders, max_capacity)
    WHERE status = 'AVAILABLE';

-- 2. Rebuild dispatch_offers to add CANCELLED state and attempt_number tracking
CREATE TABLE IF NOT EXISTS dispatch_offers_v6 (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    rider_id TEXT NOT NULL,
    reservation_id TEXT,
    distance_km REAL NOT NULL DEFAULT 0,
    attempt_number INTEGER NOT NULL DEFAULT 1 CHECK (attempt_number >= 1),
    status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'CANCELLED')),
    expires_at TEXT NOT NULL,
    responded_at TEXT,
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at TEXT NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    FOREIGN KEY (rider_id) REFERENCES riders (id)
);

INSERT INTO dispatch_offers_v6 (
    id, order_id, rider_id, reservation_id, distance_km, attempt_number,
    status, expires_at, responded_at, version, created_at
)
SELECT
    id, order_id, rider_id, reservation_id, distance_km, 1,
    status, expires_at, responded_at, version, created_at
FROM dispatch_offers;

DROP TABLE dispatch_offers;
ALTER TABLE dispatch_offers_v6 RENAME TO dispatch_offers;

CREATE UNIQUE INDEX IF NOT EXISTS uq_dispatch_offers_pending_order
    ON dispatch_offers (order_id)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_dispatch_offers_expiry
    ON dispatch_offers (status, expires_at)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_dispatch_offers_rider_pending
    ON dispatch_offers (rider_id, status, expires_at)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_dispatch_offers_order_rider
    ON dispatch_offers (order_id, rider_id, status);

-- 3. Rebuild dispatch_events transactional outbox with job lifecycle & latency metrics columns
CREATE TABLE IF NOT EXISTS dispatch_events_v6 (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    event_type TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'PUBLISHED', 'ASSIGNED', 'FAILED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    last_error TEXT,
    created_at TEXT NOT NULL,
    published_at TEXT,
    dispatched_at TEXT,
    assigned_at TEXT,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

INSERT INTO dispatch_events_v6 (
    id, order_id, event_type, payload_json, status, attempts, last_error,
    created_at, published_at, dispatched_at, assigned_at, updated_at
)
SELECT
    id, order_id, event_type, payload_json, status, attempts, NULL,
    created_at, published_at, published_at, NULL, COALESCE(published_at, created_at)
FROM dispatch_events;

DROP TABLE dispatch_events;
ALTER TABLE dispatch_events_v6 RENAME TO dispatch_events;

CREATE INDEX IF NOT EXISTS idx_dispatch_events_pending
    ON dispatch_events (status, created_at)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_dispatch_events_order
    ON dispatch_events (order_id, created_at DESC);

-- 4. Selective rider location history ONLY (significant movement, periodic snapshots, state events).
--    High-frequency 5-second GPS pings MUST stay exclusively in Redis GEO.
CREATE TABLE IF NOT EXISTS rider_location_history (
    id TEXT PRIMARY KEY,
    rider_id TEXT NOT NULL,
    latitude REAL NOT NULL CHECK (latitude >= -90.0 AND latitude <= 90.0),
    longitude REAL NOT NULL CHECK (longitude >= -180.0 AND longitude <= 180.0),
    accuracy_meters REAL,
    reason TEXT NOT NULL DEFAULT 'SIGNIFICANT_MOVE'
        CHECK (reason IN ('SIGNIFICANT_MOVE', 'PERIODIC_SNAPSHOT', 'STATUS_CHANGE', 'PICKUP', 'DELIVERY')),
    recorded_at TEXT NOT NULL,
    FOREIGN KEY (rider_id) REFERENCES riders (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_rider_location_history_rider_time
    ON rider_location_history (rider_id, recorded_at DESC);

PRAGMA foreign_keys = ON;
