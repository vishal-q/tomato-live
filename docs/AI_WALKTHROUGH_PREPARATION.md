# AI Walkthrough Preparation — Tomato Live

Concise, honest answers to likely evaluator questions for the AccioJob India AI Open Round 2 technical walkthrough.

---

### 1. Why did you choose Java 21 + Spring Boot with Turso (libSQL)?
Java 21 + Spring Boot 3.4.2 provides strong type safety, Spring Security + JWT, mature RabbitMQ (`spring-amqp`) and Redis (`Lettuce`) integrations, and structured concurrency/scheduling. Turso (hosted libSQL) gives a lightweight serverless SQLite-compatible relational database with zero local DB setup for cloud deployments, accessed cleanly over HTTPS `/v2/pipeline` through our isolated `SqlDatabaseClient` interface so another SQL database can be swapped in later.

### 2. Why aren't rider GPS coordinates stored directly in Turso?
High-frequency GPS updates from active riders create heavy write contention, especially on a single-writer SQLite/libSQL database. Instead, live coordinates are pushed to Redis GEO (`tomato:riders:locations`) for O(log N) radius queries, and heartbeats go into a Redis ZSET (`tomato:riders:last_seen`). Turso only stores sparse location history when movement exceeds distance or time thresholds (`RIDER_HISTORY_MIN_DISTANCE_M`, `RIDER_HISTORY_MIN_INTERVAL_MS`).

### 3. How do you detect when a rider goes offline?
Every location update writes the rider's current Unix timestamp into the `tomato:riders:last_seen` Redis sorted set. A scheduled sweeper runs every `RIDER_OFFLINE_CHECK_MS` (default 15s) and marks any rider whose heartbeat is older than `RIDER_OFFLINE_THRESHOLD_MS` (default 60s) as `OFFLINE`, removing them from dispatch eligibility.

### 4. How does the payment webhook prevent spoofing and duplicate processing?
`POST /api/payments/webhook` reads the **raw** request body and verifies `X-Signature: t=<unix>,v1=<hex HMAC-SHA256(secret, "<t>.<rawBody>")>` using a constant-time comparison and a timestamp tolerance window (`PAYMENT_WEBHOOK_TOLERANCE_SECONDS`, default 300s) to block replay attacks. The webhook `id` is stored uniquely in `webhook_events`; replayed event IDs return safely without re-charging, re-transitioning the order, or emitting duplicate dispatch events.

### 5. What happens if RabbitMQ is temporarily down when a payment succeeds or an order is marked READY?
We use a transactional outbox pattern. The database state update and a `dispatch_events` outbox row are written in Turso first. The post-commit RabbitMQ publish is wrapped in a `try/catch` so the API does not fail with HTTP 500 if the broker blips. A scheduled outbox relay retries pending events up to `DISPATCH_MAX_OUTBOX_ATTEMPTS`, and poisoned messages route to a dead-letter queue (DLQ).

### 6. How do you guarantee no double-assignment and no rider capacity overrun under concurrent accepts?
Offer acceptance uses conditional atomic SQL updates in Turso rather than read-modify-write in Java memory. An acceptance succeeds only if the offer is still pending and unexpired, the order has not already been assigned, and the rider's `active_orders_count < max_capacity` at the exact moment of update. Competing accept requests see zero rows affected and receive a clean conflict response.

### 7. How are order creations made idempotent?
`POST /api/orders` requires/supports an `Idempotency-Key` header. We hash the canonical request payload and store `(key, payload_hash, order_id)` in Turso. Same key + same payload returns the existing order; same key + different payload is rejected so clients never silently receive mismatched orders.

### 8. How does real-time tracking work and why SSE instead of WebSockets?
Order tracking is primarily server-to-client push, so Server-Sent Events (`GET /api/orders/{id}/track`) fits cleanly over standard HTTP with lower overhead, native reconnect semantics, and simple JWT/ownership checks. In production Nginx we set `proxy_buffering off` so updates flush immediately, and send periodic heartbeat comments (`SSE_HEARTBEAT_MS`) to keep connections alive through proxies.

### 9. How is the ETA computed and stabilized?
The ETA engine uses the Haversine formula between rider and destination/pickup coordinates, divides by `ETA_AVG_SPEED_KMH` (default 24 km/h), and multiplies by `ETA_DELAY_MULTIPLIER` (default 1.25). We apply a minimum distance delta (`ETA_MIN_BROADCAST_DELTA_KM`, default 80m) before pushing updated ETAs so jittery GPS signals do not flicker the UI. We openly state this is not live road-traffic routing.

### 10. How does the AI customer support prevent hallucinations and unauthorized data leaks?
`POST /api/support/ask` enforces JWT auth and order ownership **before** running any read-only backend tools (order details, live tracking snapshot, delay classification). The LLM never queries the DB directly and receives only that user's scoped tool results. It works with local Ollama or any OpenAI-compatible provider via `LlmClient`. If no LLM key/host is configured, it returns an explicit deterministic answer strictly from the live tool outputs rather than inventing status updates.

### 11. How do you ensure production safety around evaluator and mock endpoints?
`POST /api/eval/actors` is conditionally loaded only when `ENABLE_EVAL_ENDPOINTS=true` (`@ConditionalOnProperty`), and `PAYMENT_MOCK_PROVIDER_ENABLED` controls mock checkout. Both default to `false` in `application-prod.yml` and `docker-compose.prod.yml`, where stacktraces are also hidden and explicit `CORS_ALLOWED_ORIGINS` is required.

### 12. What are the honest bottlenecks and what hasn't been benchmarked yet?
The main architectural bottlenecks are Turso's single-writer HTTP pipeline RTT under very high burst writes, single-node in-memory SSE emitter fan-out (horizontal scaling would need Redis pub/sub), and Haversine non-traffic ETA estimates. Also, because this build sandbox does not include Java, Maven, Docker, Redis, RabbitMQ, or live Turso, backend JUnit tests, Docker image builds, and the `SIM_CONCURRENT_ORDERS=200` load simulator must be run in an environment with those tools before quoting latency or throughput numbers.
