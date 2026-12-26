# Tomato Live — Requirement Checklist

> **Honesty Note on Verification Environment:** This sandbox container includes `node`, `bun`, and `npm`, and does **not** include `java`, `mvn`, `gradle`, `redis-server`, `rabbitmq-server`, `docker`, or live `TURSO_DATABASE_URL` / `TURSO_AUTH_TOKEN` secrets. Items marked **Implemented (unverified in sandbox runtime)** have complete source code written and require running `mvn test` and `docker compose up --build` on a machine with Java 21, Docker, and Turso credentials.

| # | Requirement | Status | Key Location |
| --- | --- | --- | --- |
| 1 | Monorepo structure (`frontend/`, `backend/`, `infrastructure/`, `simulator/`, `docs/`) | Implemented | Root repository |
| 2 | Java 21 + Spring Boot 3.4.2 sole backend (zero Node backend) | Implemented (needs `mvn`) | `backend/pom.xml` |
| 3 | Turso (libSQL) isolated `SqlDatabaseClient` via Hrana v2 `POST /v2/pipeline` (zero PostgreSQL/PostGIS) | Implemented (needs live Turso creds) | `backend/src/main/java/com/tomatolive/db/turso/` |
| 4 | SQLite/libSQL migrations (`V001`–`V003`) with SHA-256 checksums & FK-safe table rebuild | Implemented (needs live Turso creds) | `backend/src/main/resources/db/migration/` |
| 5 | All 4 roles (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`) + stateless HS256 JWT + BCrypt | Implemented (needs `mvn test`) | `security/`, `auth/AuthController.java` |
| 6 | Order state machine (`CREATED` → `PENDING_ASSIGNMENT` → `PREPARING` → `READY_FOR_PICKUP` → `ASSIGNED` → `PICKED_UP` → `DELIVERED` / `CANCELLED`) | Implemented + unit test written | `domain/OrderStateMachine.java` |
| 7 | Idempotent order creation (`Idempotency-Key`) + atomic offer redemption | Implemented (needs `mvn test`) | `orders/OrderController.java` |
| 8 | Rider location ingestion in Redis GEO + heartbeat ZSET (never stored in Turso) | Implemented (needs Redis) | `geo/RiderGeoLocationService.java` |
| 9 | Scheduled rider offline detection (60s timeout, 15s sweep) | Implemented (needs Redis) | `geo/RiderOfflineDetectionScheduler.java` |
| 10 | RabbitMQ async dispatch exchange, queue, and dead-letter queue | Implemented (needs RabbitMQ) | `dispatch/DispatchMessagingConfig.java` |
| 11 | Concurrency-safe rider assignment & capacity reservation (`BEGIN IMMEDIATE`) | Implemented + race test written | `repository/OrderAssignmentRepository.java`, `DispatchRaceConditionTest.java` |
| 12 | 30-second offer expiry, tentative capacity hold, late acceptance rejection, auto re-queue | Implemented + unit test written | `dispatch/DispatchOfferService.java`, `DispatchOfferExpiryScheduler.java` |
| 13 | SSE real-time tracking (`/api/v1/orders/{id}/stream`) + Haversine ETA (`/eta`) | Implemented + unit test written | `sse/OrderEventHub.java`, `geo/EtaCalculator.java`, `orders/OrderEtaController.java` |
| 14 | HMAC-SHA256 payment webhook verification + deduplication + outbox | Implemented + unit test written | `payments/PaymentWebhookController.java`, `WebhookSignatureVerifier.java` |
| 15 | Provider-independent AI tool-calling assistant (6 authorized tools including `get_order_eta`) | Implemented (needs `mvn test`) | `ai/TomatoToolRegistry.java`, `AssistantController.java` |
| 16 | All 4 React + TypeScript + Vite dashboards (Customer, Restaurant, Rider, Admin) | Implemented + `tsc` verified | `frontend/src/App.tsx` |
| 17 | TypeScript end-to-end simulator + deployment docs | Implemented + `tsc` verified | `simulator/src/index.ts`, `docs/deployment.md` |

## Phase 2 — Authentication & Order Management Checklist
- [x] `V004__phase2_orders_and_profiles.sql` migration (`users.phone`, `users.default_address`, `orders.delivery_fee_cents`, `order_items.item_name_snapshot`, widened `orders`/`order_status_history` CHECK constraints, `idx_idempotency_keys_scope_status`)
- [x] Four roles (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`) with BCrypt hashing & stateless HS256 JWT
- [x] Profile view/update (`GET/PUT /api/v1/auth/profile`) & password change (`POST /api/v1/auth/change-password`)
- [x] Admin safe user overview (`GET /api/v1/admin/users`, never exposes password hashes)
- [x] `POST /api/orders` returning exact `{ id, status: "PLACED", total }` + server-calculated `subtotal`, `deliveryFee`, item snapshots
- [x] `GET /api/orders` & `GET /api/orders/{id}` with strict ownership & role access checks
- [x] `POST /api/orders/{id}/status` enforcing `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` + documented cancellation rules & `order_status_history`
- [x] `Idempotency-Key` support (unique constraint, canonical SHA-256 hash, replay `201`, conflict `422`, concurrent duplicate safety)
- [x] Frontend updated with Profile & Password modal, Admin user table, delivery fee preview, and Phase 2 order lifecycle actions
- [x] Phase 2 unit & concurrency tests written (`AuthControllerTest`, `Phase2OrderControllerTest`, updated `OrderStateMachineTest`)
- [ ] Live `mvn test` & Turso `V004` execution (requires local Java 21 / Maven / `TURSO_DATABASE_URL` / `TURSO_AUTH_TOKEN` — unavailable in this sandbox)

## Phase 3 — Payment Integration & Webhook Security Checklist
- [x] `V005__phase3_payments_webhooks.sql` migration (`payments` extended with `SUCCESS` & `processed_at`, plus `payment_transactions` and `webhook_events`)
- [x] `PaymentStateMachine` enforcing legal `PENDING`, `SUCCESS`, `FAILED`, `REFUNDED` transitions
- [x] Raw-body `POST /api/payments/webhook` with `X-Signature: t=<unix>,v1=<hex>` constant-time HMAC-SHA256 verification and configurable timestamp tolerance
- [x] Replay/duplicate protection (`webhook_events` PK uniqueness), amount match validation, unknown order rejection, unsupported event rejection, atomic rollback
- [x] Unpaid order gate blocking `PLACED → ACCEPTED` with `402 Payment Required` until payment is verified
- [x] Mock provider server-side simulation (`POST /api/payments/mock/simulate`) and standalone script (`simulator/src/webhook-simulator.ts`) — secret never exposed to frontend
- [x] Frontend payment summary, pending/processing/success/failure states, retry on failure, transaction ledger, and payment history table
- [x] Phase 3 unit & concurrency tests written (`Phase3PaymentSecurityTest`)
- [ ] Live `mvn clean compile`, `mvn test`, `mvn package`, and Turso `V005` execution (requires Java 21 / Maven / Turso credentials locally)

## Phase 4 — Rider Location Management Checklist
- [x] `V006__phase4_phase5_location_dispatch.sql` migration (`UNAVAILABLE` rider status, `rider_location_history` selective table)
- [x] `RiderLocationStore` interface isolating Redis GEO operations; default key `tomato:riders:locations` (configurable via `REDIS_RIDER_GEO_KEY`)
- [x] `POST /api/riders/{id}/location` (`{ lat, lng }`) with finite range validation, strict rider ownership check (anti-spoofing), Redis `GEOADD` + heartbeat ZSET, and graceful `503` on Redis outage
- [x] `SelectiveLocationHistoryService` writing only significant moves (>= 250m) or periodic snapshots (>= 5m) — zero routine 5s GPS writes to Turso
- [x] `RiderOfflineDetectionScheduler` marking stale `AVAILABLE` riders `OFFLINE` after 60s while preserving active deliveries intact
- [x] `POST /api/riders/{id}/availability` preventing `UNAVAILABLE`/`SUSPENDED`/full-capacity riders from being auto-promoted by GPS pings
- [x] Frontend `RiderLocationPanel.tsx` with Geolocation API 5s polling when `AVAILABLE`, accuracy/timestamp/status display, inline SVG map preview, tab visibility handling, and honest error states
- [x] Phase 4 unit tests written (`RiderLocationServiceTest`)

## Phase 5 — Intelligent Dispatch Engine Checklist
- [x] `V006__phase4_phase5_location_dispatch.sql` migration (`CANCELLED` offer status, `attempt_number`, `dispatch_events` lifecycle & latency columns)
- [x] RabbitMQ durable topology + TTL retry queue + DLX/DLQ + persistent messages (`DispatchMessagingConfig`, `DispatchEventPublisher`)
- [x] Async dispatch triggered on `ACCEPTED → READY` (payment verified) via transactional outbox row + post-commit RabbitMQ publish (never synchronous in HTTP thread)
- [x] `DispatchOutboxRelayScheduler` retrying `PENDING` dispatch events after broker recovery and marking `FAILED` after max attempts
- [x] `DispatchConsumerWorker` filtering stale GPS (>60s), excluding previously rejected/expired riders, enforcing duplicate message idempotency, verifying payment, and handling Redis outages gracefully
- [x] `GET /api/riders/{id}/offers` returning `{ "offers": [ { "offer_id", "order_id", ... } ] }`
- [x] `POST /api/riders/{id}/offers/{offerId}/accept` atomic, idempotent, DB-expiry-checked, keeping Phase 2 `READY` status with `assigned_rider_id` set
- [x] `cancelPendingOffersForOrder` cancelling pending offers and releasing tentative capacity on order cancellation
- [x] `GET /api/v1/admin/dispatch/metrics` + `AdminDispatchMetricsPanel.tsx` displaying real Turso & Redis GEO observability metrics
- [x] Phase 5 unit tests (`Phase5DispatchEngineTest`) + **100-concurrent-acceptance race test** (`HundredConcurrentAcceptRaceTest`) written
- [x] Real-API load simulator (`simulator/src/load-simulator.ts`, `npm run simulate:load`) supporting 100 riders / 300 orders over 2 minutes
- [ ] Live `mvn clean compile`, `mvn test`, `mvn package`, Redis GEO, RabbitMQ, Turso `V006`, Docker Compose, and load simulation execution (requires local Java 21 / Maven / Redis / RabbitMQ / Docker / Turso credentials — unavailable in this sandbox)

## Phase 6 — Real-Time Tracking & ETA Engine Checklist
- [x] `V007__phase6_phase7_tracking_delays.sql` migration (nullable `orders.delivery_latitude` & `orders.delivery_longitude`)
- [x] Provider-independent `EtaEngineService` + `HaversineEtaEngineService` (`STRAIGHT_LINE_HAVERSINE`, `trafficDataIncluded=false`, broadcast hysteresis)
- [x] `GET /api/orders/{id}/track` SSE stream with JWT auth (`Authorization` or `?access_token=`), ownership enforcement, immediate DB/Redis hydration, exact events (`location`, `status`, `eta`, `delivery_update`), and scheduled `heartbeat`
- [x] `GET /api/orders/{id}/tracking-snapshot` REST view with Redis outage protection and stale/offline rider detection
- [x] `POST /api/orders/{id}/delivery-coordinates` optional customer delivery pin endpoint
- [x] `LiveTrackingPanel.tsx` using **TanStack Query** + **Leaflet** (OpenStreetMap tiles with offline error state, real markers only, dashed straight-line route polyline, complete order timeline, completion/cancellation banners, reconnect status)
- [x] Phase 6 automated tests written (`Phase6TrackingAndEtaTest`)

## Phase 7 — AI Customer Support & Delay Classification Checklist
- [x] `V007__phase6_phase7_tracking_delays.sql` migration (`order_delay_classifications` table with indexes & CHECK constraints)
- [x] `DelayClassificationService` covering all 7 categories (`RESTAURANT_PREPARATION_DELAY`, `RIDER_UNAVAILABLE`, `DISPATCH_DELAY`, `RIDER_LOCATION_STALE`, `TRAFFIC_OR_TRAVEL_DELAY`, `PAYMENT_DELAY`, `UNKNOWN`)
- [x] Ownership-enforced, PII-free tool suite (`OrderSupportTools`, `RiderSupportTools`, `SupportToolRegistry` allow-list of 7 tools)
- [x] Provider-independent `LLMProvider` + `ConfigurableLlmProvider` supporting local **Ollama** (no key required) and hosted OpenAI-compatible APIs
- [x] `POST /api/support/ask` with principal-derived identity, pre-tool ownership check, rate limiting (`20/min`, HTTP `429`), input length cap (`500`), prompt-injection guard, and deterministic tool-grounded fallback
- [x] Admin delay endpoints (`GET /api/v1/admin/delays`, `POST /api/v1/admin/delays/{orderId}/classify`)
- [x] `SupportChatPanel.tsx` and `AdminDelayPanel.tsx` wired into `App.tsx`
- [x] Phase 7 automated tests written (`Phase7SupportAndDelayTest`)
- [ ] Live `mvn clean compile`, `mvn test`, `mvn package`, Turso `V007`, Redis GEO, RabbitMQ, Ollama/LLM, and Docker Compose verification (unavailable in this sandbox)

