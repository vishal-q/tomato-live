# Real-Time Order Tracking (Phase 6)

Tomato Live delivers real-time tracking from the Java 21 Spring Boot backend to the React frontend using **Server-Sent Events (SSE)** backed by authoritative **Turso (libSQL)** order state and live **Redis GEO** rider coordinates.

## Endpoints

- `GET /api/orders/{id}/track` (`text/event-stream`)
  - Authenticated via `Authorization: Bearer <jwt>` or `?access_token=<jwt>` (for browser `EventSource`).
  - Ownership enforced: only the owning `CUSTOMER`, owning `RESTAURANT`, assigned `RIDER`, or `ADMIN` may subscribe.
  - Emits an immediate hydration snapshot on connect and reconnect (`status`, fresh `location`, `eta`, `delivery_update`).
  - Sends periodic `heartbeat` events (`tomato.sse.heartbeat-ms`, default `20000` ms) with `reconnectTime(3000L)`.
- `GET /api/orders/{id}/tracking-snapshot` (`application/json`)
  - REST snapshot returning order status, payment status, restaurant coordinates, optional customer delivery coordinates (`null` if unset), Redis GEO rider location + staleness flag, ETA result, and full `order_status_history` timeline.
- `POST /api/orders/{id}/delivery-coordinates` (`application/json`)
  - Optional endpoint allowing the owning customer (or admin) to persist `{ lat, lng }` for their order so the map pin and `PICKED_UP` leg ETA use exact delivery coordinates.

## SSE Event Contracts

| Event | Payload |
| --- | --- |
| `connected` | `{ "orderId", "timestamp" }` |
| `status` | `{ "status": "ASSIGNED" }` |
| `location` | `{ "lat", "lng", "updatedAt" }` |
| `eta` | `{ "minutes", "distanceKm", "distanceType": "STRAIGHT_LINE_HAVERSINE" }` |
| `delivery_update` | `{ "message", "timestamp" }` |
| `heartbeat` | `{ "timestamp" }` |

Existing Phase 1 `/api/v1/orders/{id}/stream` remains preserved for backward compatibility.

## Failure & Edge-Case Handling

- **Multiple subscribers:** `OrderEventHub` stores listeners in `ConcurrentHashMap<String, CopyOnWriteArrayList<SseEmitter>>`.
- **Disconnect cleanup:** Emitters are removed via `onCompletion`, `onTimeout`, `onError`, and failed writes during broadcast or heartbeat.
- **Redis outage:** `/tracking-snapshot` catches Redis exceptions and returns `redisAvailable: false` with an honest ETA unavailable message while keeping Turso order state working.
- **Offline/stale rider:** Flags `riderOffline: true` or `stale: true` and pauses ETA broadcast until a fresh ping arrives.
- **No fake coordinates:** Delivery pins are omitted unless actually provided by the customer.
