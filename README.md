# Tomato Live

Production-style real-time food delivery and intelligent dispatch platform built for the **AccioJob India AI Open Round 2** evaluation.

---

## 1. Overview

Tomato Live supports four role-based workflows (**CUSTOMER**, **RESTAURANT**, **RIDER**, **ADMIN**) from order creation through HMAC-verified payment, asynchronous dispatch, atomic rider capacity reservation, live Server-Sent Events (SSE) tracking, and AI-assisted customer support backed by authorized read-only tools.

### Locked Technology Stack

| Layer | Technology |
| --- | --- |
| **Backend (sole API)** | Java 21 + Spring Boot 3.4.2 + Maven |
| **Primary Relational DB** | Turso (hosted libSQL) via isolated `SqlDatabaseClient` (`POST /v2/pipeline` HTTP API) |
| **Live Rider Locations** | Redis 7 GEO (`tomato:riders:locations`) + heartbeat ZSET (`tomato:riders:last_seen`) |
| **Async Dispatch Queue** | RabbitMQ 3.13 (durable exchanges/queues, retry, dead-letter queue) + transactional outbox |
| **Auth & Security** | Spring Security + stateless HS256 JWT + BCrypt + HMAC-SHA256 webhooks |
| **Real-Time Tracking** | Server-Sent Events (`GET /api/orders/{id}/track`) + Haversine ETA engine |
| **AI Customer Support** | Provider-independent `LlmClient` (local Ollama or OpenAI-compatible) + deterministic fallback |
| **API Documentation** | OpenAPI 3 / Swagger UI (`springdoc-openapi-starter-webmvc-ui` 2.8.4 at `/docs`) |
| **Frontend** | React + TypeScript + Vite + Tailwind CSS v4 + TanStack Query + Leaflet |
| **Deployment** | Docker & Docker Compose (`dev` and `prod` profiles, Nginx reverse proxy with SSE buffering off) |

> **No PostgreSQL, PostGIS, or Node.js backend:** The backend is exclusively Java 21 + Spring Boot and persists relational records exclusively in Turso (libSQL). High-frequency GPS updates go to Redis GEO, never directly to Turso.

---

## 2. Architecture

```text
+-----------------------------------------------------------------------+
|  Frontend (React + TypeScript + Vite + Tailwind + Leaflet)            |
|  Customer | Restaurant | Rider | Admin | Live SSE Map | AI Support    |
+--------------------------------+--------------------------------------+
                                 | HTTP / REST + SSE (/api/orders/:id/track)
                                 | (Nginx proxy in prod with proxy_buffering off)
                                 v
+-----------------------------------------------------------------------+
|  Backend API — Java 21 + Spring Boot 3.4.2 (port 8080)                |
|  - Security & HS256 JWT (4 roles + ownership enforcement)             |
|  - Order State Machine & Idempotency-Key deduplication                |
|  - Payment Mock Provider + HMAC-SHA256 Webhook Verification           |
|  - Rider Location Ingestion & 60s Offline Sweeper                     |
|  - Dispatch Engine (Outbox Relay + RabbitMQ Consumer + Offer Expiry)  |
|  - Atomic Rider Capacity Reservation & Offer Acceptance               |
|  - SSE Tracking Hub & Haversine ETA Engine                            |
|  - AI Support Tool Calling (LlmClient -> Ollama / OpenAI-compatible)  |
|  - Swagger UI (/docs) & OpenAPI (/v3/api-docs)                        |
+-----------+-------------------------+---------------------+-----------+
            |                         |                     |
            | HTTPS /v2/pipeline      | Lettuce (RESP)      | AMQP
            v                         v                     v
+-----------------------+  +--------------------+  +--------------------+
|  Turso (libSQL)       |  |  Redis 7           |  |  RabbitMQ 3.13     |
|  Users, Restaurants,  |  |  GEOSET locations  |  |  dispatch exchange |
|  Riders, Menu, Orders,|  |  ZSET last_seen    |  |  dispatch queue    |
|  Payments, Webhooks,  |  |  60s offline check |  |  retry + DLQ       |
|  Offers, Outbox,      |  +--------------------+  +--------------------+
|  History, Delays      |
+-----------------------+
```

---

## 3. Major Features

- **Role-Based Auth & Ownership:** Registration, login, profile updates, password changes, BCrypt hashing, stateless HS256 JWT, strict role and resource-ownership checks across all four roles.
- **Orders & State Machine:** Server-side total calculation, `Idempotency-Key` deduplication with payload hash matching, validated transitions (`CREATED -> CONFIRMED -> PREPARING -> READY -> OUT_FOR_DELIVERY -> DELIVERED`, plus cancellation rules), and persisted status history.
- **Payments & Webhook Security:** Mock payment provider (disabled in `prod` by default), `X-Signature: t=<unix>,v1=<hex>` HMAC-SHA256 verification over `<timestamp>.<rawBody>`, replay tolerance window, durable `webhook_events` deduplication, and transactional outbox event creation.
- **Redis GEO & Rider Offline Detection:** High-frequency GPS writes go to Redis GEO and a heartbeat ZSET; a scheduled sweeper marks riders `OFFLINE` after 60 seconds without a heartbeat. Sparse movement history is written to Turso only when distance or interval thresholds are crossed.
- **Asynchronous Dispatch & Atomic Assignment:** Durable RabbitMQ dispatch with transactional outbox relay and DLQ. Eligible nearest riders are offered orders with a 30-second expiry. Conditional atomic SQL updates reserve rider capacity (`active_orders_count < max_capacity`) and prevent double-assignment or late acceptance races.
- **Live SSE Tracking & ETA:** `GET /api/orders/{id}/track` pushes real order timeline updates, rider GPS coordinates, and Haversine ETA estimates with stability hysteresis.
- **AI Customer Support & Delay Classification:** `POST /api/support/ask` runs authorized, read-only order/tracking/delay tools and calls a provider-independent LLM (Ollama or OpenAI-compatible). When no LLM key/server is configured, it returns an honest deterministic summary from live tool data without inventing facts.
- **Evaluator Provisioning Hook:** `POST /api/eval/actors` (strictly gated by `ENABLE_EVAL_ENDPOINTS=true`, default `false` in `prod`).

---

## 4. Local Setup

### Prerequisites

- **Java 21** (JDK) & **Maven 3.9+** (or use the backend Docker image)
- **Node.js 20+** & **npm** (for frontend and load simulator)
- **Docker** & **Docker Compose** (for Redis, RabbitMQ, and containerized runs)
- A **Turso** database (`TURSO_DATABASE_URL` and `TURSO_AUTH_TOKEN`)

### Step 1: Configure Environment

```bash
cp .env.example .env
```

Fill in at least the required values in `.env`:
- `TURSO_DATABASE_URL`
- `TURSO_AUTH_TOKEN`
- `JWT_SECRET` (32+ random bytes, e.g. `openssl rand -base64 48`)
- `PAYMENT_WEBHOOK_SECRET` (local eval value: `whsec_aiopen_r2_test`)
- `RABBITMQ_PASSWORD`

Never commit `.env` or real credentials.

### Step 2: Create a Turso Database

```bash
turso db create tomato-live
turso db show tomato-live --url
turso db tokens create tomato-live
```

Migrations in `backend/src/main/resources/db/migration/` execute automatically on backend startup when `TURSO_MIGRATIONS_ENABLED=true`.

### Step 3: Start Everything with Docker Compose (Development)

```bash
docker compose up --build
```

Services started:
- **Frontend:** `http://localhost:5173`
- **Backend API:** `http://localhost:8080`
- **Swagger UI:** `http://localhost:8080/docs`
- **OpenAPI JSON:** `http://localhost:8080/v3/api-docs`
- **Health:** `http://localhost:8080/api/v1/health`
- **Turso DB Readiness:** `http://localhost:8080/api/v1/health/db`
- **RabbitMQ Management UI:** `http://localhost:15672`

### Running Services Manually (Optional)

```bash
# 1. Start Redis & RabbitMQ only
docker compose up -d redis rabbitmq

# 2. Start Spring Boot backend (dev profile)
cd backend
SPRING_PROFILES_ACTIVE=dev mvn spring-boot:run

# 3. Start React frontend
cd frontend
npm install
npm run dev
```

### Running in Production Mode (Docker Compose Override)

```bash
# Ensure CORS_ALLOWED_ORIGINS, strong JWT_SECRET, Turso creds, and RabbitMQ password are set in .env
docker compose -f docker-compose.yml -f docker-compose.prod.yml up --build -d
```

In `prod` mode (`application-prod.yml` + `docker-compose.prod.yml`):
- `ENABLE_EVAL_ENDPOINTS` defaults to `false`
- `PAYMENT_MOCK_PROVIDER_ENABLED` defaults to `false`
- Stacktraces are hidden from API error responses
- Nginx serves the built React app and proxies `/api/`, `/docs`, `/swagger-ui/`, and `/v3/api-docs` with `proxy_buffering off` for SSE
- Graceful shutdown is enabled with a 20-second timeout

---

## 5. Environment Variables

| Variable | Required | Default | Purpose |
| --- | --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | No | `dev` | `dev`, `test`, or `prod` |
| `BACKEND_PORT` | No | `8080` | Spring Boot HTTP port |
| `TURSO_DATABASE_URL` | **Yes** | — | Hosted libSQL URL (`libsql://...`) |
| `TURSO_AUTH_TOKEN` | **Yes** | — | Turso database auth token |
| `TURSO_MIGRATIONS_ENABLED` | No | `true` | Auto-run libSQL migrations on startup |
| `JWT_SECRET` | **Yes** | — | HS256 signing secret (≥ 32 bytes) |
| `JWT_EXPIRATION_SECONDS` | No | `86400` | Token TTL in seconds |
| `CORS_ALLOWED_ORIGINS` | Prod | `http://localhost:5173,http://localhost:3000` | Comma-separated exact allowed origins |
| `PAYMENT_WEBHOOK_SECRET` | **Yes** | — | HMAC-SHA256 secret (`whsec_aiopen_r2_test` for local eval) |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | No | `300` | Max timestamp skew for replay protection |
| `PAYMENT_MOCK_PROVIDER_ENABLED` | No | `true` (`false` in `prod`) | Enables local mock payment checkout |
| `ENABLE_EVAL_ENDPOINTS` | No | `true` (`false` in `prod`) | Gates `POST /api/eval/actors` |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | Yes | `localhost` / `6379` / `""` | Redis GEO connection |
| `REDIS_RIDER_GEO_KEY` | No | `tomato:riders:locations` | Redis GEO key for rider positions |
| `REDIS_RIDER_HEARTBEAT_KEY` | No | `tomato:riders:last_seen` | ZSET key for heartbeat timestamps |
| `RIDER_OFFLINE_THRESHOLD_MS` | No | `60000` | Mark rider offline after 60s silence |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` / `RABBITMQ_USER` / `RABBITMQ_PASSWORD` | **Yes** | `localhost` / `5672` / `tomato_mq` / — | RabbitMQ AMQP connection |
| `DISPATCH_SEARCH_RADIUS_KM` | No | `10.0` | Max candidate radius for dispatch |
| `DISPATCH_MAX_CANDIDATES` | No | `20` | Max nearest riders considered |
| `ETA_AVG_SPEED_KMH` / `ETA_DELAY_MULTIPLIER` | No | `24.0` / `1.25` | Haversine ETA calculation parameters |
| `SSE_HEARTBEAT_MS` | No | `20000` | Keep-alive comment interval for SSE |
| `LLM_PROVIDER` / `LLM_BASE_URL` / `LLM_MODEL` / `LLM_API_KEY` | No | `openai-compatible` / OpenAI / `gpt-4o-mini` / `""` | Optional AI provider (set `ollama` for local LLM) |
| `SUPPORT_RATE_LIMIT_PER_MIN` / `SUPPORT_MAX_QUESTION_LENGTH` | No | `20` / `500` | Abuse protection on `/api/support/ask` |
| `VITE_API_BASE_URL` | No | `http://localhost:8080` | Backend base URL used by Vite frontend |

---

## 6. Key API & Evaluator Contracts

Interactive OpenAPI documentation is served at **`/docs`** (JSON spec at **`/v3/api-docs`**).

- **Evaluator Actor Provisioning** (`ENABLE_EVAL_ENDPOINTS=true`):
  `POST /api/eval/actors`
  ```json
  {
    "riders": 3,
    "restaurants": 1,
    "customers": 2,
    "near": { "lat": 22.3072, "lng": 73.1812 },
    "rider_capacity": 2
  }
  ```
  Returns `{ "riders": [{ "id", "token", "capacity" }], "restaurants": [{ "id", "token" }], "customers": [{ "id", "token" }] }`.
- **Rider Offers:** `GET /api/riders/{id}/offers` → `{ "offers": [{ "offer_id", "order_id", ... }] }`
- **Payment Webhook:** `POST /api/payments/webhook`
  Header: `X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw_body>")>`
  Body: `{ "id": "evt_1", "type": "payment.succeeded", "data": { "order_id": "...", "amount": 1500 } }`
- **SSE Live Tracking:** `GET /api/orders/{id}/track` (requires JWT of owning customer, assigned rider, restaurant, or admin; supports `Authorization: Bearer` header or query fallback where enabled).
- **AI Support:** `POST /api/support/ask` with `{ "orderId": "...", "question": "Where is my order?" }`.

### Local Ollama Setup (Optional)

```bash
ollama pull llama3.1
# Set in .env:
# LLM_PROVIDER=ollama
# LLM_BASE_URL=http://localhost:11434/v1
# LLM_MODEL=llama3.1
```

---

## 7. Testing & Load Simulation

Run the backend unit & contract test suite (23 JUnit 5 test classes):

```bash
cd backend
mvn test
```

Run frontend and simulator TypeScript checks & builds:

```bash
cd frontend && npm run typecheck && npm run build
cd simulator && npm run build
```

Run the concurrent load simulator against a running stack:

```bash
SIMULATOR_TARGET_URL=http://localhost:8080 \
PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test \
SIM_CONCURRENT_ORDERS=200 \
npm --prefix simulator run start
```

> **Note:** In this hosted build sandbox, `java`, `mvn`, `docker`, Redis, RabbitMQ, and live Turso are not installed, so backend JUnit tests, Docker builds, and live end-to-end/load runs must be executed on your local machine or CI runner before claiming runtime pass results.

---

## 8. Deployment Overview

To deploy publicly:
1. Create a hosted **Turso** database (`turso db create`), copy URL & token.
2. Provision managed **Redis** (Upstash/Redis Cloud/Railway) and **RabbitMQ** (CloudAMQP/Railway).
3. Deploy the Java 21 Spring Boot backend (`/backend/Dockerfile`) to **Render**, **Railway**, **Fly.io**, or a Docker VPS with `SPRING_PROFILES_ACTIVE=prod`, all required env vars, and exact `CORS_ALLOWED_ORIGINS`.
4. Build and serve `/frontend` (via `/frontend/Dockerfile` `prod` target with Nginx, or static hosting with `VITE_API_BASE_URL` pointing at the public backend URL).
5. Enable `ENABLE_EVAL_ENDPOINTS=true` only during evaluator runs, then set it back to `false`.

See [`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md) for detailed deployment checklists.

---

## 9. Documentation Index

- [`docs/architecture.md`](docs/architecture.md) — System boundaries and data separation
- [`docs/api-contract.md`](docs/api-contract.md) — Full REST & SSE contract
- [`docs/database-turso.md`](docs/database-turso.md) — Turso HTTP pipeline, migrations & transaction design
- [`docs/live-tracking.md`](docs/live-tracking.md) — SSE tracking stream design
- [`docs/eta-engine.md`](docs/eta-engine.md) — Haversine ETA & hysteresis
- [`docs/ai-support.md`](docs/ai-support.md) — Provider-independent LLM tool calling
- [`docs/delay-classification.md`](docs/delay-classification.md) — Deterministic delay categories
- [`docs/CONCURRENCY.md`](docs/CONCURRENCY.md) — Atomic capacity reservation & offer races
- [`docs/TESTING.md`](docs/TESTING.md) — Test matrix and verification commands
- [`docs/PERFORMANCE.md`](docs/PERFORMANCE.md) — Target throughput & bottleneck analysis
- [`docs/SECURITY.md`](docs/SECURITY.md) — Security controls & audit checklist
- [`docs/DEPLOYMENT.md`](docs/DEPLOYMENT.md) — Deployment runbook
- [`docs/FINAL_SUBMISSION_CHECKLIST.md`](docs/FINAL_SUBMISSION_CHECKLIST.md) — Submission readiness checklist
- [`docs/ARCHITECTURE_WALKTHROUGH.md`](docs/ARCHITECTURE_WALKTHROUGH.md) — Deep-dive walkthrough
- [`docs/AI_WALKTHROUGH_PREPARATION.md`](docs/AI_WALKTHROUGH_PREPARATION.md) — Technical Q&A preparation
- [`docs/DEMO_SCRIPT.md`](docs/DEMO_SCRIPT.md) — End-to-end demo script
- [`docs/KNOWN_LIMITATIONS.md`](docs/KNOWN_LIMITATIONS.md) — Honest limitations & unverified sandbox items

---

## 10. Known Limitations

- ETA uses straight-line Haversine distance with a configurable speed/delay multiplier rather than live road routing or traffic feeds.
- Turso/libSQL uses a single-writer HTTP `/v2/pipeline` model; high-concurrency bursts require careful connection timeouts and benchmarking against your target Turso region.
- No live production URLs or benchmark numbers are claimed until deployed and measured against real infrastructure.
- See [`docs/KNOWN_LIMITATIONS.md`](docs/KNOWN_LIMITATIONS.md) for full details.
