-- Tomato Live V003 Schema Migration (SQLite / Turso libSQL compatible)
-- Adds:
--   1. RESTAURANT (merchant) role support on users (table rebuild for CHECK constraint)
--   2. PREPARING / READY_FOR_PICKUP order states (table rebuild for CHECK constraint)
--   3. dispatch_offers table enforcing 30-second offer expiry & single active offer per order
--
-- High-frequency rider GPS & heartbeats remain strictly in Redis GEO / Redis ZSET.

PRAGMA foreign_keys = OFF;

CREATE TABLE IF NOT EXISTS users_v3 (
    id TEXT PRIMARY KEY,
    email TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    display_name TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    customer_id TEXT,
    restaurant_id TEXT,
    rider_id TEXT,
    is_active INTEGER NOT NULL DEFAULT 1 CHECK (is_active IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (customer_id) REFERENCES customers (id),
    FOREIGN KEY (restaurant_id) REFERENCES restaurants (id),
    FOREIGN KEY (rider_id) REFERENCES riders (id)
);

INSERT INTO users_v3 (
    id, email, password_hash, display_name, role, customer_id, restaurant_id, rider_id,
    is_active, created_at, updated_at
)
SELECT
    id, email, password_hash, display_name, role, customer_id, NULL, rider_id,
    is_active, created_at, updated_at
FROM users;

DROP TABLE users;
ALTER TABLE users_v3 RENAME TO users;
CREATE INDEX IF NOT EXISTS idx_users_role ON users (role);

CREATE TABLE IF NOT EXISTS orders_v3 (
    id TEXT PRIMARY KEY,
    customer_id TEXT NOT NULL,
    restaurant_id TEXT NOT NULL,
    assigned_rider_id TEXT,
    status TEXT NOT NULL DEFAULT 'CREATED'
        CHECK (status IN (
            'CREATED',
            'PENDING_ASSIGNMENT',
            'PREPARING',
            'READY_FOR_PICKUP',
            'ASSIGNED',
            'PICKED_UP',
            'DELIVERED',
            'CANCELLED'
        )),
    subtotal_cents INTEGER NOT NULL DEFAULT 0,
    discount_cents INTEGER NOT NULL DEFAULT 0,
    offer_code TEXT,
    total_cents INTEGER NOT NULL CHECK (total_cents >= 0),
    currency TEXT NOT NULL DEFAULT 'USD',
    delivery_address TEXT NOT NULL,
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (customer_id) REFERENCES customers (id),
    FOREIGN KEY (restaurant_id) REFERENCES restaurants (id),
    FOREIGN KEY (assigned_rider_id) REFERENCES riders (id)
);

INSERT INTO orders_v3 (
    id, customer_id, restaurant_id, assigned_rider_id, status,
    subtotal_cents, discount_cents, offer_code,
    total_cents, currency, delivery_address, version, created_at, updated_at
)
SELECT
    id, customer_id, restaurant_id, assigned_rider_id, status,
    subtotal_cents, discount_cents, offer_code,
    total_cents, currency, delivery_address, version, created_at, updated_at
FROM orders;

DROP TABLE orders;
ALTER TABLE orders_v3 RENAME TO orders;
CREATE INDEX IF NOT EXISTS idx_orders_pending_assignment
    ON orders (created_at)
    WHERE status IN ('PENDING_ASSIGNMENT', 'READY_FOR_PICKUP');
CREATE INDEX IF NOT EXISTS idx_orders_customer_created
    ON orders (customer_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_orders_restaurant_status
    ON orders (restaurant_id, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_orders_rider_active
    ON orders (assigned_rider_id, status)
    WHERE assigned_rider_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS order_status_history_v3 (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    from_status TEXT,
    to_status TEXT NOT NULL
        CHECK (to_status IN (
            'CREATED',
            'PENDING_ASSIGNMENT',
            'PREPARING',
            'READY_FOR_PICKUP',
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

INSERT INTO order_status_history_v3 (
    id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
)
SELECT
    id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
FROM order_status_history;

DROP TABLE order_status_history;
ALTER TABLE order_status_history_v3 RENAME TO order_status_history;
CREATE INDEX IF NOT EXISTS idx_order_status_history_order_time
    ON order_status_history (order_id, created_at ASC);

-- 30-second rider dispatch offers with optimistic locking & single active offer per order
CREATE TABLE IF NOT EXISTS dispatch_offers (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    rider_id TEXT NOT NULL,
    reservation_id TEXT,
    distance_km REAL NOT NULL DEFAULT 0,
    status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED')),
    expires_at TEXT NOT NULL,
    responded_at TEXT,
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at TEXT NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    FOREIGN KEY (rider_id) REFERENCES riders (id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_dispatch_offers_pending_order
    ON dispatch_offers (order_id)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_dispatch_offers_expiry
    ON dispatch_offers (status, expires_at)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_dispatch_offers_rider_pending
    ON dispatch_offers (rider_id, status, expires_at)
    WHERE status = 'PENDING';

PRAGMA foreign_keys = ON;
