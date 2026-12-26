# Architecture Walkthrough — Tomato Live

This document walks through the core engineering decisions and end-to-end data flows in Tomato Live.

## 1. End-to-End Request Lifecycle

1. **Identity & Access (`Spring Security` + `JwtService`)**
   - Users register/login via `/api/v1/auth/*` with BCrypt-hashed passwords and receive a stateless HS256 JWT containing user ID, role (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), and linked profile ID (`customerId`, `restaurantId`, or `riderId`).
   - Every protected route enforces both role authorization and resource ownership so users cannot read or mutate another user's orders, payments, locations, or offers.

2. **Order Creation & Idempotency**
   - Customers submit orders with an `Idempotency-Key` header.
   - Server loads authoritative menu prices from Turso, computes `total` server-side, stores a request payload hash, and inserts the order in `CREATED` status inside a transaction.
   - Replaying the same `Idempotency-Key` with the same payload returns the original order instead of creating a duplicate; replaying with a different payload returns a conflict error.

3. **Payment & Webhook Security**
   - A mock payment provider supports local checkout (`PAYMENT_MOCK_PROVIDER_ENABLED=true` in `dev`, `false` in `prod`).
   - `POST /api/payments/webhook` validates the raw request body using `X-Signature: t=<unix>,v1=<hex HMAC-SHA256(secret, "<t>.<rawBody>")>` with constant-time comparison and a configurable replay tolerance (`PAYMENT_WEBHOOK_TOLERANCE_SECONDS`).
   - Event IDs are persisted uniquely in `webhook_events` to guarantee idempotent processing.
   - Successful payment inserts a `dispatch_events` outbox row (including `updated_at`) atomically, and publishes to RabbitMQ post-commit inside a safe `try/catch` so broker hiccups never cause HTTP 500 — the scheduled outbox relay retries automatically.

4. **Live Location & Offline Detection (Redis GEO)**
   - Riders send GPS coordinates to `POST /api/riders/{id}/location`.
   - Positions go straight into Redis GEO (`tomato:riders:locations`) and timestamps into a Redis sorted set (`tomato:riders:last_seen`).
   - A scheduled sweeper checks `last_seen` against `RIDER_OFFLINE_THRESHOLD_MS` (default `60000` ms) and marks stale riders `OFFLINE`.
   - Turso receives only sparse location history when movement exceeds distance or time thresholds, keeping high-frequency telemetry off the relational DB.

5. **Asynchronous Dispatch & Concurrency Safety**
   - When an order becomes `READY`, a dispatch event flows through the transactional outbox into RabbitMQ (`dispatch` exchange/queue with retry and DLQ).
   - `DispatchConsumerWorker` guards against invalid/blank `orderId`s, queries Redis GEO for eligible `AVAILABLE` riders within `DISPATCH_SEARCH_RADIUS_KM`, checks remaining capacity, and creates timed `delivery_offers` (30-second expiry).
   - On offer acceptance, conditional atomic SQL updates check both offer validity/expiry and rider capacity (`active_orders_count < max_capacity`) in the same write path, preventing double-assignment and capacity overruns under concurrent accepts.
   - Late accepts after expiration or after another rider wins are rejected cleanly.

6. **Real-Time Tracking (SSE) & ETA Engine**
   - `GET /api/orders/{id}/track` opens a Server-Sent Events stream guarded by JWT ownership checks.
   - In production, Nginx disables response buffering (`proxy_buffering off`) so events flush immediately.
   - The ETA engine computes Haversine straight-line distance divided by configured average speed (`ETA_AVG_SPEED_KMH`) scaled by `ETA_DELAY_MULTIPLIER`, applying delta hysteresis (`ETA_MIN_BROADCAST_DELTA_KM`) to avoid noisy UI churn.
   - Periodic SSE heartbeat comments (`SSE_HEARTBEAT_MS`) keep proxies from dropping idle connections.

7. **AI Customer Support & Delay Classification**
   - `POST /api/support/ask` validates length and rate limits (`SUPPORT_MAX_QUESTION_LENGTH`, `SUPPORT_RATE_LIMIT_PER_MIN`), verifies order ownership, and executes authorized read-only tools (order status, tracking snapshot, delay classification).
   - Those grounded tool outputs are passed to the provider-independent `LlmClient` (local Ollama or OpenAI-compatible HTTP API).
   - If no LLM key/endpoint is available, the service returns an honest deterministic summary built strictly from the live tool outputs.

## 2. Database Isolation Pattern (Turso / libSQL)

All relational persistence goes through `SqlDatabaseClient` (`backend/src/main/java/com/tomatolive/db/`), which talks to Turso's HTTP `/v2/pipeline` API using parameterized SQL statements (`SqlStatement`, `SqlParameter`). Because repositories depend on this narrow interface rather than vendor-specific drivers or PostgreSQL types, migrating to another SQL engine later only requires swapping the `SqlDatabaseClient` implementation and SQL dialect migrations.

## 3. Production Hardening

- **Profiles:** `dev`, `test`, and `prod` YAML profiles cleanly separate defaults.
- **Graceful Shutdown:** Spring Boot waits up to 20s for in-flight requests/streams to complete cleanly.
- **Evaluator Gate:** `EvalActorsController` is conditionally registered only when `tomato.eval.enabled=true` (`ENABLE_EVAL_ENDPOINTS=true`), disabled by default in `prod`.
- **Health Checks:** `/api/v1/health` (liveness) and `/api/v1/health/db` (Turso readiness) are used by Docker Compose and container orchestrators.
