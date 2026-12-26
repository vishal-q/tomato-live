-- Tomato Live V004 Schema Migration (Phase 2 — SQLite / Turso libSQL compatible)
-- Adds:
--   1. Profile columns on users (phone, default_address)
--   2. Delivery fee column on orders + widened CHECK constraints supporting both Phase 1
--      and exact Phase 2 order lifecycle (PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED / CANCELLED)
--   3. Widened CHECK constraint on order_status_history
--   4. Item name snapshot column on order_items
--   5. Lookup index on idempotency_keys (request_scope, status)

PRAGMA foreign_keys = OFF;

ALTER TABLE users ADD COLUMN phone TEXT;
ALTER TABLE users ADD COLUMN default_address TEXT;

ALTER TABLE order_items ADD COLUMN item_name_snapshot TEXT NOT NULL DEFAULT '';

CREATE TABLE IF NOT EXISTS orders_v4 (
    id TEXT PRIMARY KEY,
    customer_id TEXT NOT NULL,
    restaurant_id TEXT NOT NULL,
    assigned_rider_id TEXT,
    status TEXT NOT NULL DEFAULT 'PLACED'
        CHECK (status IN (
            'CREATED',
            'PENDING_ASSIGNMENT',
            'PREPARING',
            'READY_FOR_PICKUP',
            'ASSIGNED',
            'PLACED',
            'ACCEPTED',
            'READY',
            'PICKED_UP',
            'DELIVERED',
            'CANCELLED'
        )),
    subtotal_cents INTEGER NOT NULL DEFAULT 0 CHECK (subtotal_cents >= 0),
    delivery_fee_cents INTEGER NOT NULL DEFAULT 0 CHECK (delivery_fee_cents >= 0),
    discount_cents INTEGER NOT NULL DEFAULT 0 CHECK (discount_cents >= 0),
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

INSERT INTO orders_v4 (
    id, customer_id, restaurant_id, assigned_rider_id, status,
    subtotal_cents, delivery_fee_cents, discount_cents, offer_code,
    total_cents, currency, delivery_address, version, created_at, updated_at
)
SELECT
    id, customer_id, restaurant_id, assigned_rider_id, status,
    subtotal_cents, 0, discount_cents, offer_code,
    total_cents, currency, delivery_address, version, created_at, updated_at
FROM orders;

DROP TABLE orders;
ALTER TABLE orders_v4 RENAME TO orders;

CREATE INDEX IF NOT EXISTS idx_orders_pending_assignment
    ON orders (created_at)
    WHERE status IN ('PENDING_ASSIGNMENT', 'READY_FOR_PICKUP', 'PLACED', 'READY');
CREATE INDEX IF NOT EXISTS idx_orders_customer_created
    ON orders (customer_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_orders_restaurant_status
    ON orders (restaurant_id, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_orders_rider_active
    ON orders (assigned_rider_id, status)
    WHERE assigned_rider_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS order_status_history_v4 (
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
            'PLACED',
            'ACCEPTED',
            'READY',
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

INSERT INTO order_status_history_v4 (
    id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
)
SELECT
    id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
FROM order_status_history;

DROP TABLE order_status_history;
ALTER TABLE order_status_history_v4 RENAME TO order_status_history;

CREATE INDEX IF NOT EXISTS idx_order_status_history_order_time
    ON order_status_history (order_id, created_at ASC);

CREATE INDEX IF NOT EXISTS idx_idempotency_keys_scope_status
    ON idempotency_keys (request_scope, status);

PRAGMA foreign_keys = ON;
