# End-to-End Demo Script — Tomato Live

Target duration: **5–7 minutes**. Assumes Docker Compose stack is running locally with valid Turso credentials (`ENABLE_EVAL_ENDPOINTS=true`, `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test`).

## 0. Pre-Flight (30 seconds)
1. Confirm services are healthy:
   - `GET http://localhost:8080/api/v1/health` → `UP`
   - `GET http://localhost:8080/api/v1/health/db` → Turso connected
2. Open:
   - Frontend: `http://localhost:5173`
   - Swagger UI: `http://localhost:8080/docs`
   - RabbitMQ UI: `http://localhost:15672`

## 1. Provision Actors (Optional Eval Hook) — 30 seconds
Show `POST /api/eval/actors` in Swagger UI (`/docs`):
```json
{
  "riders": 2,
  "restaurants": 1,
  "customers": 1,
  "near": { "lat": 22.3072, "lng": 73.1812 },
  "rider_capacity": 2
}
```
Point out that tokens are returned without exposing passwords, and this endpoint is disabled by default in `prod`.

## 2. Customer Places Order (Idempotent) — 45 seconds
1. Log in as a **Customer** on `http://localhost:5173`.
2. Select a restaurant menu item and place an order (note the `Idempotency-Key` header prevents duplicates on retry).
3. Show the created order (`id`, `status: CREATED`, server-computed `total`).

## 3. Payment & HMAC Webhook — 45 seconds
1. Trigger the mock payment flow or send a signed `POST /api/payments/webhook` with `X-Signature: t=<unix>,v1=<hex HMAC-SHA256>`.
2. Re-send the exact same webhook event ID to show idempotent deduplication (no duplicate payment or dispatch event).

## 4. Restaurant Marks Order Ready → Async Dispatch — 60 seconds
1. Switch to the **Restaurant** role, accept/prepare, and mark the order `READY`.
2. Explain that `dispatch_events` outbox → RabbitMQ → `DispatchConsumerWorker` queries Redis GEO (`tomato:riders:locations`) for eligible `AVAILABLE` riders within radius and capacity.
3. Point out the message flowing in RabbitMQ UI.

## 5. Rider Location Push & Atomic Offer Acceptance — 60 seconds
1. Switch to the **Rider** role and send live GPS coordinates (`POST /api/riders/{id}/location`).
2. Check pending offers (`GET /api/riders/{id}/offers`).
3. Accept the offer before the 30-second expiry window.
4. Highlight that conditional atomic SQL updates prevent double-assignment and capacity overruns even if two riders accept simultaneously.

## 6. Live SSE Tracking Map & ETA — 60 seconds
1. Switch back to the **Customer** view and open the **Live Tracking** panel.
2. Push 2–3 updated rider GPS coordinates moving toward the destination.
3. Show the Leaflet marker, timeline events, and Haversine ETA updating in real time over SSE (`/api/orders/{id}/track`).

## 7. AI Customer Support — 45 seconds
1. Open the **AI Support** panel for the active order and ask: *"Where is my order and why might it be delayed?"*
2. Expand the tool-evidence section to show the real scoped backend data (`order`, `tracking`, `delay`) passed to `LlmClient` (or honest deterministic fallback when no LLM key/Ollama is configured).

## 8. Mark Delivered & Admin Delay View — 30 seconds
1. Rider marks the order `DELIVERED` — show capacity released and final SSE status update.
2. Open the **Admin** delay panel to view deterministic delay classifications.
