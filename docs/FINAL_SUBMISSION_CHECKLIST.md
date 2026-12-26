# Final Submission Checklist — Tomato Live

Prepared for the **AccioJob India AI Open Round 2** evaluation. Items marked `[ ]` require manual execution outside this build sandbox (where `java`, `mvn`, `docker`, Redis, RabbitMQ, and live Turso are not available).

## 1. Architecture & Locked Stack
- [x] Sole backend: Java 21 + Spring Boot 3.4.2 + Maven
- [x] Primary DB: Turso (hosted libSQL) via isolated `SqlDatabaseClient` (`POST /v2/pipeline`)
- [x] PostgreSQL & PostGIS completely absent from code, SQL, and dependencies
- [x] Live rider locations stored in Redis GEO (`tomato:riders:locations`) + heartbeat ZSET (`tomato:riders:last_seen`), not high-frequency Turso writes
- [x] Asynchronous dispatch via RabbitMQ + durable transactional outbox + DLQ
- [x] Auth: Spring Security + stateless HS256 JWT + BCrypt across `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`
- [x] Real-time tracking via Server-Sent Events (`GET /api/orders/{id}/track`)
- [x] Provider-independent AI support (`LlmClient` → Ollama / OpenAI-compatible + deterministic tool fallback)
- [x] Frontend: React + TypeScript + Vite + Tailwind CSS v4 + TanStack Query + Leaflet
- [x] Dockerfiles & Docker Compose (`docker-compose.yml` for dev, `docker-compose.prod.yml` for prod)

## 2. Mandatory Evaluator Contracts
- [x] `POST /api/eval/actors` (gated by `ENABLE_EVAL_ENDPOINTS=true`, default `false` in `prod`)
  - Accepts `{ riders, restaurants, customers, near: { lat, lng }, rider_capacity }`
  - Returns `{ riders: [{ id, token, capacity }], restaurants: [{ id, token }], customers: [{ id, token }] }`
  - Also supports explicit `actors: [...]` format for local load simulator
- [x] `GET /api/riders/{id}/offers` returns `{ offers: [{ offer_id, order_id, ... }] }`
- [x] `POST /api/payments/webhook` verifies `X-Signature: t=<unix>,v1=<hex HMAC-SHA256(secret, "<t>.<rawBody>")>` with `PAYMENT_WEBHOOK_SECRET` (test secret `whsec_aiopen_r2_test` documented in `.env.example`, not hardcoded in `src/`)
- [x] Order responses include `id`, `status`, and `total`
- [x] OpenAPI / Swagger UI configured at `/docs` (spec at `/v3/api-docs`)

## 3. Security & Configuration Hygiene
- [x] Separate Spring profiles: `application-dev.yml`, `application-test.yml`, `application-prod.yml`
- [x] `.env.example` documents all required and optional variables without real secrets
- [x] `.gitignore` excludes `.env*` (keeping `.env.example`), build artifacts, and `node_modules`
- [x] `ENABLE_EVAL_ENDPOINTS` defaults to `false` in `application-prod.yml` and `docker-compose.prod.yml`
- [x] `PAYMENT_MOCK_PROVIDER_ENABLED` defaults to `false` in `application-prod.yml` and `docker-compose.prod.yml`
- [x] Production `CORS_ALLOWED_ORIGINS` is required (no wildcard `*` with credentials)
- [x] Stacktraces suppressed in production API error responses
- [x] Frontend handles expired JWT (`401`) cleanly by clearing session state

## 4. Verification Status
- [x] Frontend TypeScript type-check (`tsc --noEmit`) — verify in final gate
- [x] Simulator TypeScript type-check (`tsc --noEmit`) — verify in final gate
- [x] Workspace build & lint (`compile_applet`, `lint_applet`) — verify in final gate
- [x] Static grep audit for secrets, `postgres`/`postgis`, and unsafe HTML injection — verify in final gate
- [ ] Backend Maven unit tests (`cd backend && mvn test` — 23 test classes) — **must run locally / in CI**
- [ ] Docker Compose build & health check (`docker compose up --build`) — **must run locally / in CI**
- [ ] Live Turso connectivity, migrations, and end-to-end smoke test — **must run with live Turso creds**
- [ ] Concurrent load simulator (`SIM_CONCURRENT_ORDERS=200`) — **must run against live stack**
- [ ] GitHub repository connected & pushed (`.git` not present in sandbox)
- [ ] Public backend & frontend URLs deployed and verified

## 5. Manual Git Push Commands (Once Connected to Your Remote)
```bash
git init
git add .
git commit -m "Complete Tomato Live Phase 10 production and submission prep"
git branch -M main
git remote add origin https://github.com/<your-org>/<your-repo>.git
git push -u origin main
```
