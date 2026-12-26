# Tomato Live — API Contract

All endpoints are served exclusively by the **Java 21 + Spring Boot 3.4.x** backend.

## Health & Readiness
- `GET /api/v1/health` — Public liveness payload (`status`, `service`, `timestamp`).
- `GET /api/v1/health/db` — Turso (libSQL) connectivity check (`200 UP` / `503 DOWN`).
- `GET /actuator/health` — Spring Boot Actuator health endpoint.

## Authentication (Spring Security + Stateless HS256 JWT)
- `POST /api/v1/auth/register` — Creates `CUSTOMER`, `RESTAURANT`, or `RIDER` account (BCrypt hash in Turso, atomic profile creation) and returns Bearer JWT. (`ADMIN` accounts are never self-registered.)
- `POST /api/v1/auth/login` — Verifies credentials and returns Bearer JWT.
- `GET /api/v1/auth/me` — Returns authenticated user summary including role and `customerId`/`restaurantId`/`riderId`.

## Catalog & Offers (Public Read)
- `GET /api/v1/restaurants?openOnly=false` — Lists restaurants.
- `GET /api/v1/restaurants/{restaurantId}` — Returns restaurant details and available menu items.
- `GET /api/v1/restaurants/search/menu?q=&vegetarian=&maxPriceCents=` — Parameterized menu search.
- `GET /api/v1/offers` — Lists currently active promotional offers.
- `GET /api/v1/offers/{code}/preview?subtotalCents=` — Previews discount eligibility.

## Orders, ETA & Real-Time SSE Tracking (JWT Required)
- `POST /api/v1/orders` — Idempotent checkout (`Idempotency-Key` header), atomic offer redemption, creates `CREATED` order + `PENDING` payment + initial history entry.
- `GET /api/v1/orders` — Lists orders scoped to caller role (`CUSTOMER`, `RIDER`, or `ADMIN`).
- `GET /api/v1/orders/{orderId}` — Returns order detail, payment record, and immutable status history (`CUSTOMER` owner, `RESTAURANT` owner, assigned `RIDER`, or `ADMIN`).
- `GET /api/v1/orders/{orderId}/eta` — Live distance & ETA in minutes computed from static restaurant pickup coordinates and live **Redis GEO** rider coordinates.
- `GET /api/v1/orders/{orderId}/stream` — Server-Sent Events stream (`connected`, `order.status`, `dispatch.offer`, `dispatch.offer.rejected`, `dispatch.offer.expired`, `dispatch.pending`, `rider.location`). Supports `Authorization: Bearer` or `?access_token=` on `/stream` paths only.

## Payments Webhook (HMAC-SHA256 Verified)
- `POST /api/v1/payments/webhook` — Verifies `X-Tomato-Signature` against `PAYMENT_WEBHOOK_SECRET` using constant-time comparison, deduplicates `eventId`, marks payment `SUCCEEDED`, transitions order to `PENDING_ASSIGNMENT`, inserts `dispatch_events` outbox row, and publishes async dispatch event to RabbitMQ.

## Restaurant Portal (`ROLE_RESTAURANT` or `ROLE_ADMIN`)
- `GET /api/v1/restaurant-portal/me` — Returns restaurant profile scoped to authenticated `restaurantId` (or `?restaurantId=` for `ADMIN`).
- `GET /api/v1/restaurant-portal/orders` — Lists incoming kitchen orders for the restaurant.
- `POST /api/v1/restaurant-portal/orders/{orderId}/preparing` — Transitions order via `OrderStateMachine` to `PREPARING` and broadcasts SSE update.
- `POST /api/v1/restaurant-portal/orders/{orderId}/ready` — Transitions order via `OrderStateMachine` to `READY_FOR_PICKUP` and broadcasts SSE update.
- `POST /api/v1/restaurant-portal/status?open=true|false` — Toggles restaurant open/closed status.

## Rider Operations (`ROLE_RIDER` or `ROLE_ADMIN`)
- `GET /api/v1/riders/me` — Reads rider capacity/status from Turso.
- `POST /api/v1/riders/status` — Toggles `AVAILABLE` / `OFFLINE` (removes Redis GEO entry when offline).
- `POST /api/v1/riders/location` — Stores live GPS coordinates **exclusively in Redis GEO** + heartbeat ZSET (`tomato:riders:last_seen`), then broadcasts coordinates + live `distanceKm`/`etaMinutes` over SSE.
- `POST /api/v1/riders/orders/{orderId}/pickup` — Transitions `ASSIGNED` -> `PICKED_UP`.
- `POST /api/v1/riders/orders/{orderId}/deliver` — Atomically marks `DELIVERED`, completes assignment, releases capacity reservation, and decrements `active_orders`.

## 30-Second Dispatch Offers (`ROLE_RIDER` or `ROLE_ADMIN`)
- `GET /api/v1/dispatch/offers/pending` — Lists active non-expired (`expires_at > now`) 30-second offers for the rider.
- `POST /api/v1/dispatch/offers/{offerId}/accept` — Atomically validates `PENDING` and `expires_at > now` inside `BEGIN IMMEDIATE`; strictly rejects late acceptances after 30 seconds.
- `POST /api/v1/dispatch/offers/{offerId}/reject` — Releases reserved rider capacity atomically and re-queues dispatch to RabbitMQ.

## Admin Operations (`ROLE_ADMIN`)
- `GET /api/v1/admin/overview` — Aggregated counts, active orders, rider capacity overview, and pending 30-second dispatch offers.

## AI Tool-Calling Assistant (JWT Required)
- `POST /api/v1/assistant/chat` — Provider-independent LLM tool calling (`search_menu_items`, `list_active_offers`, `validate_offer`, `get_my_recent_orders`, `get_order_status`, `get_order_eta`).

## Evaluation Endpoints (`ENABLE_EVAL_ENDPOINTS=true` + `ROLE_ADMIN`)
- `GET /api/v1/eval/status` — Confirms eval mode, dialect (`libsql`), and DB reachability.
- `POST /api/v1/eval/seed` — Idempotently seeds sample restaurant, menu items, and offer `TOMATO20`.
- `POST /api/v1/eval/sign-webhook` — Signs raw webhook JSON with `PAYMENT_WEBHOOK_SECRET` for local evaluation.

## Phase 2 Profile, Password & Order Management Endpoints
- `GET /api/v1/auth/profile` — Returns authenticated user profile (never exposes password hash).
- `PUT /api/v1/auth/profile` — Updates caller's own `displayName`, `phone`, and `defaultAddress`.
- `POST /api/v1/auth/change-password` — Verifies current password via BCrypt and persists new BCrypt hash.
- `GET /api/v1/admin/users` — Lists safe user summaries (`ROLE_ADMIN` only).
- `POST /api/orders` — Creates a Phase 2 order (`status: "PLACED"`, server-calculated `subtotal`, `deliveryFee`, `total`) with `Idempotency-Key` support and immutable item name/price snapshots. Returns `{ "id", "status", "total", ... }`.
- `GET /api/orders` — Lists orders scoped to caller role.
- `GET /api/orders/{id}` — Returns full order details, item snapshots, and status history (enforces strict ownership/role access).
- `POST /api/orders/{id}/status` — Enforces exact sequence `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` plus cancellation rules (`CUSTOMER`: `PLACED → CANCELLED`; `RESTAURANT`: `PLACED → ACCEPTED`, `ACCEPTED → READY`, cancel before `READY`; `RIDER`: `READY → PICKED_UP`, `PICKED_UP → DELIVERED`; `ADMIN`: all legal transitions). Persists every change in `order_status_history`.

## Phase 3 Payment Integration & Webhook Security Endpoints
- `POST /api/payments/webhook` — Exact evaluation webhook contract. Verifies `X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>` over `<t>.<exact raw request body>` using `PAYMENT_WEBHOOK_SECRET` (constant-time check + configurable timestamp tolerance). Deduplicates `id` in `webhook_events`, checks exact order existence & amount match, enforces `PaymentStateMachine`, records `payment_transactions` atomically. Rejects invalid/forged/expired (`401`), duplicate/replayed (`409`), wrong amount (`422`), unknown order (`404`), unsupported event type (`400`).
- `POST /api/payments/initiate` — Creates or retries (`FAILED → PENDING`) a payment record for an order owned by the authenticated caller.
- `GET /api/payments/order/{orderId}` — Returns payment status, provider reference, and chronological `payment_transactions` ledger.
- `GET /api/payments/history` — Lists authenticated caller's payment history.
- `POST /api/payments/mock/simulate` — Dev/test mock provider (`PAYMENT_MOCK_PROVIDER_ENABLED=true`): signs payload server-side with `X-Signature` (never exposes secret to frontend) and routes through the exact same `Phase3PaymentService.processWebhook` pipeline.
- Unpaid gate: `POST /api/orders/{id}/status` rejects `PLACED → ACCEPTED` with `402 Payment Required` unless `payments.status` is `SUCCESS` or `SUCCEEDED`.

## Phase 4 Rider Location Management Endpoints
- `POST /api/riders/{id}/location` — Strict owner (`RIDER` matching `id`) or `ADMIN`. Request body: `{ "lat": 22.3072, "lng": 73.1812, "accuracyMeters": 12.5? }`. Validates finite bounds (`lat` in `[-90, 90]`, `lng` in `[-180, 180]`), writes strictly to Redis GEO key `tomato:riders:locations` (configurable via `REDIS_RIDER_GEO_KEY`) and heartbeat ZSET `tomato:riders:last_seen`, selectively persists checkpoints to `rider_location_history` (never routine 5s pings), and fans out live coordinates + ETA over SSE. Returns `503` cleanly if Redis GEO is unreachable. Never auto-promotes `UNAVAILABLE`, `SUSPENDED`, `BUSY`, or full-capacity riders.
- `POST /api/riders/{id}/availability` — Strict owner or `ADMIN`. Switches rider status among `AVAILABLE`, `UNAVAILABLE`, `OFFLINE`, `BUSY` (`SUSPENDED` restricted to `ADMIN`). Removes Redis GEO entry when moving `OFFLINE` or `UNAVAILABLE`.

## Phase 5 Intelligent Dispatch Engine Endpoints
- Trigger: Transitioning a paid (`SUCCESS`/`SUCCEEDED`) order `ACCEPTED → READY` via `POST /api/orders/{id}/status` atomically inserts a `PENDING` row in `dispatch_events` (transactional outbox) and publishes asynchronously to RabbitMQ post-commit (never runs rider discovery synchronously in HTTP request threads). `DispatchOutboxRelayScheduler` retries pending events if RabbitMQ recovers from a temporary outage.
- `GET /api/riders/{id}/offers` — Strict owner or `ADMIN`. Response envelope: `{ "offers": [ { "offer_id": "...", "order_id": "...", "rider_id": "...", "distance_km": 1.2, "status": "PENDING", "expires_at": "...", "created_at": "..." } ] }`.
- `POST /api/riders/{id}/offers/{offerId}/accept` — Strict owner or `ADMIN`. Atomic `BEGIN IMMEDIATE` acceptance validating `PENDING`, `expires_at > now`, eligible rider status, capacity bounds, and unassigned eligible order (`READY` stays `READY` with `assigned_rider_id` set; Phase 1 orders transition to `ASSIGNED`). Repeated acceptance by the winning rider is idempotent. Returns `404`, `403`, or `409` on invalid/expired/duplicate/cancelled/already-assigned/full-capacity attempts.
- `POST /api/riders/{id}/offers/{offerId}/reject` — Strict owner or `ADMIN`. Atomically marks offer `REJECTED`, releases tentative rider capacity reservation, excludes that rider for subsequent retries of the order, and re-enqueues dispatch asynchronously via transactional outbox + RabbitMQ.
- `GET /api/v1/admin/dispatch/metrics` — `ROLE_ADMIN`. Real Turso + Redis GEO metrics (`totalDispatchJobs`, `pendingDispatchJobs`, `publishedDispatchJobs`, `assignedDispatchJobs`, `failedDispatchJobs`, `successfulAssignments`, `failedAssignments`, `activeOffers`, `expiredOffers`, `rejectedOffers`, `cancelledOffers`, `avgDispatchTimeMs`, `unassignedReadyOrders`, rider status counts, `capacityUtilizationPercent`, `redisTrackedRiders`, `redisFreshRiders`, `redisAvailable`).

## Phase 6 Real-Time Tracking & ETA Endpoints
- `GET /api/orders/{id}/track` — `text/event-stream` SSE endpoint (JWT via `Authorization: Bearer` or `?access_token=`). Ownership enforced (`CUSTOMER` owner, `RESTAURANT` owner, assigned `RIDER`, or `ADMIN`). Hydrates immediately with `status`, fresh `location`, `eta`, and `delivery_update`; sends periodic `heartbeat` events (`20s` default) with `reconnectTime(3000L)`.
- `GET /api/orders/{id}/tracking-snapshot` — Ownership enforced JSON view returning order status, payment status, restaurant coordinates, optional customer delivery coordinates (`null` if unset), Redis GEO rider location + `stale` flag, `redisAvailable`, `riderOffline`, `EtaResult` (`distanceType: "STRAIGHT_LINE_HAVERSINE"`, `trafficDataIncluded: false`), and full `order_status_history` timeline.
- `POST /api/orders/{id}/delivery-coordinates` — Optional customer/admin endpoint persisting `{ "lat", "lng" }` for accurate delivery map pin and `PICKED_UP` leg ETA.

## Phase 7 AI Customer Support & Delay Classification Endpoints
- `POST /api/support/ask` — Authenticated JWT endpoint accepting `{ "question": "...", "orderId": "..."? }`. Derives identity strictly from JWT principal, validates order ownership before invoking tools/LLM, enforces sliding-window rate limiting (`20/min`, HTTP `429`), input cap (`500` chars), and prompt-injection protection. Returns `{ "reply", "provider", "grounded", "llmGenerated", "orderId", "toolCalls", "delayCategory", "rateLimitRemaining", "timestamp" }`. Degrades to verified deterministic tool-grounded answers when AI provider is unconfigured or unavailable.
- `GET /api/v1/admin/delays?limit=50` — `ROLE_ADMIN`. Lists persisted `order_delay_classifications` rows from Turso.
- `POST /api/v1/admin/delays/{orderId}/classify` — `ROLE_ADMIN`. Runs deterministic evidence-backed delay classification for an order and persists the result.

