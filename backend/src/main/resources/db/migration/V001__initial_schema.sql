-- Tomato Live V001 Initial Schema (SQLite / Turso libSQL compatible)
--
-- Architecture guarantees:
--   * No PostgreSQL-specific types (no UUID, TIMESTAMPTZ, JSONB, SERIAL, or PostGIS).
--   * No high-frequency GPS coordinates or location history stored in Turso.
--     Live rider coordinates and nearest-rider queries belong exclusively in Redis GEO.
--   * Optimistic version columns + CHECK constraints enable atomic conditional updates
--     for order assignment and concurrency-safe rider capacity reservations.

CREATE TABLE IF NOT EXISTS restaurants (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    address TEXT NOT NULL,
    is_open INTEGER NOT NULL DEFAULT 1 CHECK (is_open IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS menu_items (
    id TEXT PRIMARY KEY,
    restaurant_id TEXT NOT NULL,
    name TEXT NOT NULL,
    price_cents INTEGER NOT NULL CHECK (price_cents >= 0),
    currency TEXT NOT NULL DEFAULT 'USD',
    is_available INTEGER NOT NULL DEFAULT 1 CHECK (is_available IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (restaurant_id) REFERENCES restaurants (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_menu_items_restaurant_available
    ON menu_items (restaurant_id)
    WHERE is_available = 1;

CREATE TABLE IF NOT EXISTS customers (
    id TEXT PRIMARY KEY,
    email TEXT NOT NULL UNIQUE,
    display_name TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

-- Rider profile and concurrency-safe capacity state only.
-- DO NOT add latitude/longitude/location history columns to this table.
CREATE TABLE IF NOT EXISTS riders (
    id TEXT PRIMARY KEY,
    display_name TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'OFFLINE'
        CHECK (status IN ('OFFLINE', 'AVAILABLE', 'BUSY', 'SUSPENDED')),
    active_orders INTEGER NOT NULL DEFAULT 0 CHECK (active_orders >= 0),
    max_capacity INTEGER NOT NULL DEFAULT 1 CHECK (max_capacity >= 1),
    version INTEGER NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    CHECK (active_orders <= max_capacity)
);

CREATE INDEX IF NOT EXISTS idx_riders_available_capacity
    ON riders (status, active_orders, max_capacity)
    WHERE status = 'AVAILABLE';

CREATE TABLE IF NOT EXISTS orders (
    id TEXT PRIMARY KEY,
    customer_id TEXT NOT NULL,
    restaurant_id TEXT NOT NULL,
    assigned_rider_id TEXT,
    status TEXT NOT NULL DEFAULT 'CREATED'
        CHECK (status IN (
            'CREATED',
            'PENDING_ASSIGNMENT',
            'ASSIGNED',
            'PICKED_UP',
            'DELIVERED',
            'CANCELLED'
        )),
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

CREATE INDEX IF NOT EXISTS idx_orders_pending_assignment
    ON orders (created_at)
    WHERE status = 'PENDING_ASSIGNMENT';

CREATE INDEX IF NOT EXISTS idx_orders_customer_created
    ON orders (customer_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_orders_rider_active
    ON orders (assigned_rider_id, status)
    WHERE assigned_rider_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS order_items (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    menu_item_id TEXT NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    unit_price_cents INTEGER NOT NULL CHECK (unit_price_cents >= 0),
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    FOREIGN KEY (menu_item_id) REFERENCES menu_items (id)
);

CREATE INDEX IF NOT EXISTS idx_order_items_order
    ON order_items (order_id);

-- Active & historical order assignments (only one ACTIVE assignment per order)
CREATE TABLE IF NOT EXISTS order_assignments (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    rider_id TEXT NOT NULL,
    status TEXT NOT NULL
        CHECK (status IN ('ASSIGNED', 'RELEASED', 'COMPLETED')),
    assigned_at TEXT NOT NULL,
    released_at TEXT,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    FOREIGN KEY (rider_id) REFERENCES riders (id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_order_assignments_active_order
    ON order_assignments (order_id)
    WHERE status = 'ASSIGNED';

CREATE INDEX IF NOT EXISTS idx_order_assignments_rider
    ON order_assignments (rider_id, status);

-- Concurrency-safe rider capacity reservations tied to order assignment attempts
CREATE TABLE IF NOT EXISTS rider_capacity_reservations (
    id TEXT PRIMARY KEY,
    rider_id TEXT NOT NULL,
    order_id TEXT NOT NULL,
    status TEXT NOT NULL
        CHECK (status IN ('RESERVED', 'COMMITTED', 'RELEASED', 'EXPIRED')),
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (rider_id) REFERENCES riders (id),
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_rider_capacity_active_order
    ON rider_capacity_reservations (order_id)
    WHERE status IN ('RESERVED', 'COMMITTED');

CREATE INDEX IF NOT EXISTS idx_rider_capacity_rider_status
    ON rider_capacity_reservations (rider_id, status, expires_at);

-- Idempotency keys for safe retries of mutating API requests
CREATE TABLE IF NOT EXISTS idempotency_keys (
    idempotency_key TEXT PRIMARY KEY,
    request_scope TEXT NOT NULL,
    request_hash TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'FAILED')),
    response_code INTEGER,
    response_body TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    expires_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_idempotency_expires_at
    ON idempotency_keys (expires_at);

-- Transactional outbox for asynchronous RabbitMQ dispatch publishing
CREATE TABLE IF NOT EXISTS dispatch_events (
    id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    event_type TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    created_at TEXT NOT NULL,
    published_at TEXT,
    FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_dispatch_events_pending
    ON dispatch_events (status, created_at)
    WHERE status = 'PENDING';
