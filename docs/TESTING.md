# Testing Guide & Honest Results (Phase 9)

## Verification Environment Notice

This workspace sandbox provides **Node.js v22.24.0** and **npm 10.9.9**. It does **not** have `java`, `mvn`, `gradle`, `docker`, `redis-server`, `rabbitmq-server`, or live `TURSO_DATABASE_URL` / `TURSO_AUTH_TOKEN` credentials installed.

Accordingly, Java/Maven test suites are written and statically reviewed against exact method signatures, but **have not been executed in this sandbox**.

## Backend Test Inventory (JUnit 5 + Mockito + AssertJ)

Location: `backend/src/test/java/com/tomatolive/` (23 test classes total)

| Test Class | Coverage Area | Status in Sandbox |
| --- | --- | --- |
| `auth/AuthControllerTest.java` | Registration, login, profile update, password change, role checks | Written (not executed — no `mvn`) |
| `security/JwtServiceTest.java` | HS256 JWT generation, expiration, signature validation | Written (not executed — no `mvn`) |
| `domain/OrderStateMachineTest.java` | Legal/illegal order transitions & cancellation rules | Written (not executed — no `mvn`) |
| `domain/OfferRecordTest.java` | Promo offer calculations & rules | Written (not executed — no `mvn`) |
| `orders/Phase2OrderControllerTest.java` | `POST /api/orders`, `Idempotency-Key`, ownership, status updates | Written (not executed — no `mvn`) |
| `orders/Phase6TrackingAndEtaTest.java` | Haversine ETA, hysteresis, SSE `/track`, Redis outage, offline/stale rider | Written (not executed — no `mvn`) |
| `payments/WebhookSignatureVerifierTest.java` | HMAC-SHA256 verification & constant-time compare | Written (not executed — no `mvn`) |
| `payments/Phase3PaymentSecurityTest.java` | Timestamp tolerance, replay protection, unpaid gate | Written (not executed — no `mvn`) |
| `payments/Phase9PaymentWebhookHardeningTest.java` | `updated_at` outbox fix, RabbitMQ outage resilience, body tampering | Written (not executed — no `mvn`) |
| `geo/EtaCalculatorTest.java` | Straight-line distance & ETA math | Written (not executed — no `mvn`) |
| `geo/RiderLocationServiceTest.java` | Redis GEO updates, bounds validation, offline detection | Written (not executed — no `mvn`) |
| `dispatch/DispatchOfferServiceTest.java` | 30s expiry, late acceptance rejection, capacity release | Written (not executed — no `mvn`) |
| `dispatch/DispatchRaceConditionTest.java` | Multi-threaded single-order race & `max_capacity = 1` race | Written (not executed — no `mvn`) |
| `dispatch/HundredConcurrentAcceptRaceTest.java` | 100-thread concurrent offer acceptance race | Written (not executed — no `mvn`) |
| `dispatch/Phase5DispatchEngineTest.java` | Unpaid rejection, duplicate message idempotency, Redis fallback | Written (not executed — no `mvn`) |
| `dispatch/Phase9ConcurrencyReliabilityTest.java` | 2-worker order race, offline rider skip, malformed payload, outbox crash retry | Written (not executed — no `mvn`) |
| `repository/OrderAssignmentRepositoryTest.java` | Atomic assignment & conditional updates | Written (not executed — no `mvn`) |
| `support/Phase7SupportAndDelayTest.java` | Delay classification (7 rules), tool grounding, prompt injection, rate limiting, LLM fallback | Written (not executed — no `mvn`) |
| `eval/EvalActorsControllerTest.java` | `POST /api/eval/actors` idempotency, batch limit, no plaintext passwords | Written (not executed — no `mvn`) |
| `db/turso/TursoPropertiesTest.java` | Rejects PostgreSQL URLs, validates Turso env configuration | Written (not executed — no `mvn`) |
| `db/turso/TursoLiveIntegrationTest.java` | Live Turso connectivity (requires `TURSO_*` env vars) | Written (skipped without live creds) |
| `health/HealthControllerTest.java` | `/api/v1/health` response | Written (not executed — no `mvn`) |
| `health/DatabaseHealthControllerTest.java` | `/api/v1/health/db` UP/DOWN handling | Written (not executed — no `mvn`) |

## Commands to Run Locally

```bash
# Backend unit & concurrency tests
cd backend && mvn clean test

# Backend package (JAR build)
cd backend && mvn package -DskipTests

# Frontend checks (verified in sandbox)
npm run typecheck --prefix frontend
npm run lint --prefix frontend
npm run build --prefix frontend

# Simulator build
npm run build --prefix simulator
```

## Evaluator Endpoints Preserved

- `POST /api/eval/actors` — gated by `ENABLE_EVAL_ENDPOINTS=true` (idempotent actor provisioning)
- `GET /api/riders/{id}/offers` — owner or `ADMIN`
- `POST /api/payments/webhook` — raw-body HMAC-SHA256 via `X-Signature: t=<unix>,v1=<hex>`

## Swagger / OpenAPI URL

- Interactive Swagger UI: `http://localhost:8080/docs`
- OpenAPI JSON spec: `http://localhost:8080/v3/api-docs`
