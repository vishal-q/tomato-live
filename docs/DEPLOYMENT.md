# Deployment & Docker Verification Guide (Phase 9)

See also [`docs/deployment.md`](deployment.md) for Turso CLI setup and simulator commands.

## Docker Compose Services (`docker-compose.yml`)

| Service | Image / Build | Port | Health Check |
| --- | --- | --- | --- |
| `redis` | `redis:7-alpine` | `6379` | `redis-cli ping` |
| `rabbitmq` | `rabbitmq:3.13-management-alpine` | `5672`, `15672` | `rabbitmq-diagnostics -q ping` |
| `backend` | `./backend/Dockerfile` (Java 21 JRE Alpine) | `8080` | `wget -qO- http://localhost:8080/api/v1/health` |
| `frontend` | `./frontend/Dockerfile` (`dev` target, Vite) | `5173` | Depends on `backend` |

## Phase 9 Compose Fixes Applied

- Fixed `REDIS_RIDER_GEO_KEY` default from `tomato:riders:geo` to `tomato:riders:locations` to match `application.yml` and `.env.example`.
- Wired missing Phase 4–7 environment variables (`REDIS_RIDER_HEARTBEAT_KEY`, `RIDER_*`, `DISPATCH_*`, `ETA_*`, `SSE_HEARTBEAT_MS`, `SUPPORT_*`) into `backend.environment`.
- Added an explicit HTTP health check to the `backend` service.

## Required Environment Variables (`.env`)

Never commit `.env` with real credentials. Copy `.env.example` to `.env` and populate:
- `TURSO_DATABASE_URL`, `TURSO_AUTH_TOKEN`
- `JWT_SECRET` (minimum 32 random bytes)
- `PAYMENT_WEBHOOK_SECRET`
- `RABBITMQ_PASSWORD`
- Set `ENABLE_EVAL_ENDPOINTS=false` in production (use `true` only for local/evaluation runs).
- Optional AI config: `LLM_PROVIDER=ollama` (`http://localhost:11434/v1`, no key required) or OpenAI-compatible host + `LLM_API_KEY`.

## Startup & Health Verification

```bash
cp .env.example .env
# Edit .env with real Turso URL/token, strong JWT_SECRET, RABBITMQ_PASSWORD, PAYMENT_WEBHOOK_SECRET
docker compose up --build -d

curl http://localhost:8080/api/v1/health
curl http://localhost:8080/api/v1/health/db
curl http://localhost:8080/v3/api-docs | head -c 200
# Swagger UI: http://localhost:8080/docs
```

## Verification Status in This Sandbox

- `docker` is **not installed** in this sandbox, so `docker compose build` / live container startup, Redis connectivity, RabbitMQ connectivity, and Turso migrations (`V001`–`V007`) must be executed on your local Docker host.
