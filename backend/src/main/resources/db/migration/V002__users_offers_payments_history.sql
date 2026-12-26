-- Tomato Live V002 Additive Schema Migration (SQLite / Turso libSQL compatible)
-- Adds: users (JWT auth), offers & redemptions, payments, order_status_history,
--       and optional order discount/offer columns + restaurant pickup coordinates.
--
-- IMPORTANT: High-frequency rider GPS updates remain strictly in Redis GEO.
-- Static restaurant pickup coordinates live here for nearest-rider dispatch radius queries.

CREATE TABLE IF NOT EXISTS users (
    id TEXT PRIMARY KEY,
    email TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    display_name TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('CUSTOMER', 'RIDER', 'ADMIN')),
    customer_id TEXT,
    rider_id TEXT,
    is_active INTEGER NOT NULL DEFAULT 1 CHECK (is_active IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (customer_id) REFERENCES customers (id),
    FOREIGN KEY (rider_id) REFERENCES riders (id)
);

CREATE INDEX IF NOT EXISTS idx_users_role ON users (role);

CREATE TABLE IF NOT EXISTS offers (
    id TEXT PRIMARY KEY,
    code TEXT NOT NULL UNIQUE,
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    discount_type TEXT NOT NULL CHECK (discount_type IN ('PERCENT', 'FIXED_CENTS')),
    discount_value INTEGER NOT NULL CHECK (discount_value > 0),
    min_order_cents INTEGER NOT NULL DEFAULT 0 CHECK (min_order_cents >= 0),
    max_discount_cents INTEGER CHECK (max_discount_cents IS NULL OR max_discount_cents >= 0),
    usage_limit INTEGER CHECK (usage_limit IS NULL OR usage_limit > 0),
    used_count INTEGER NOT NULL DEFAULT 0 CHECK (used_count >= 0),
    is_active INTEGER NOT NULL DEFAULT 1 CHECK (is_active IN (0, 1)),
    valid_from TEXT NOT NULL,
    valid_until TEXT NOT NULL,
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    CHECK (usage_limit IS NULL OR used_count <= usage_limit)
);

CREATE INDEX IF NOT EXISTS idx_offers_active_code
    ON offers (code)
    WHERE is_active = 1;

CREATE TABLE IF NOT EXISTS offer_redemptions (
    id TEXT PRIMARY KEY,
    offer_id TEXT NOT NULL,
    order_id TEXT NOT NULL UNIQUE,
    customer_id TEXT NOT NULL,
    discount_cents INTEGER NOT NULL CHECK (discount_cents >= 0),
    redeemed_at TEXT NOT NULL,
    FOREIGN KEY (offer_id) REFERENCES offers (id),
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    FOREIGN KEY (customer_id) REFERENCES customers (id)
);

CREATE INDEX IF NOT EXISTS idx_offer_redemptions_offer
    ON offer_redemptions (offer_id);

CREATE TABLE IF NOT EXISTS payments (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL UNIQUE,
    provider_payment_id TEXT UNIQUE,
    webhook_event_id TEXT UNIQUE,
    amount_cents INTEGER NOT NULL CHECK (amount_cents >= 0),
    currency TEXT NOT NULL DEFAULT 'USD',
    status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED', 'REFUNDED')),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_payments_status
    ON payments (status, updated_at);

CREATE TABLE IF NOT EXISTS order_status_history (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    from_status TEXT,
    to_status TEXT NOT NULL
        CHECK (to_status IN (
            'CREATED',
            'PENDING_ASSIGNMENT',
            'ASSIGNED',
            'PICKED_UP',
            'DELIVERED',
            'CANCELLED'
        )),
    actor_role TEXT NOT NULL,
    actor_id TEXT,
    note TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_order_status_history_order_time
    ON order_status_history (order_id, created_at ASC);

-- Add discount/offer tracking columns to orders (SQLite/libSQL safe defaults)
ALTER TABLE orders ADD COLUMN subtotal_cents INTEGER NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN discount_cents INTEGER NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN offer_code TEXT;

-- Static restaurant pickup coordinates (NOT high-frequency rider GPS)
ALTER TABLE restaurants ADD COLUMN cuisine TEXT NOT NULL DEFAULT 'Contemporary';
ALTER TABLE restaurants ADD COLUMN pickup_latitude REAL NOT NULL DEFAULT 37.7749;
ALTER TABLE restaurants ADD COLUMN pickup_longitude REAL NOT NULL DEFAULT -122.4194;

-- Menu item metadata for discovery & AI tool calling
ALTER TABLE menu_items ADD COLUMN category TEXT NOT NULL DEFAULT 'Mains';
ALTER TABLE menu_items ADD COLUMN description TEXT NOT NULL DEFAULT '';
ALTER TABLE menu_items ADD COLUMN is_vegetarian INTEGER NOT NULL DEFAULT 0 CHECK (is_vegetarian IN (0, 1));
