# Known Limitations & Verification Gaps — Tomato Live

This document records honest technical limitations and environment gaps so evaluators have an accurate picture of what is implemented versus what still requires external runtime verification.

## 1. Functional & Architectural Limitations

- **ETA Approximation (Non-Traffic):** The ETA engine computes straight-line Haversine distance divided by `ETA_AVG_SPEED_KMH` with `ETA_DELAY_MULTIPLIER` and delta hysteresis. It does not integrate road-network routing or live traffic APIs.
- **Turso / libSQL Write Model:** Turso uses a single-writer HTTP `/v2/pipeline` model. Write-heavy bursts (e.g., concurrent order creation + offer acceptance) incur HTTPS round-trip latency and should be benchmarked against your chosen Turso region.
- **Single-Instance SSE Hub:** Live tracking SSE emitters are managed in-memory per backend instance. Running multiple horizontal backend replicas behind a load balancer would require adding Redis Pub/Sub (or sticky sessions) so GPS updates on replica A reach SSE subscribers on replica B.
- **In-Memory Rate Limiter on `/api/support/ask`:** Per-user support rate limiting is process-local; multi-replica deployments should back it with Redis counters.
- **Mock Payment Provider:** Payment checkout uses a local mock provider (disabled by default in `prod`). Real card settlement requires integrating a live PCI-compliant gateway alongside the existing HMAC webhook verifier.
- **Offline Map Tiles:** Leaflet uses OpenStreetMap raster tiles, which require internet connectivity; the UI shows an honest notice when tiles are unavailable.
- **AI Provider Dependency:** Rich natural-language replies require either a local Ollama instance or an OpenAI-compatible API key. Without one, `/api/support/ask` falls back transparently to a deterministic summary derived from live backend tool outputs.

## 2. Unexecuted Verification Items (Sandbox Limitations)

This development sandbox provides Node.js and npm only — **no Java 21, Maven, Docker, Redis, RabbitMQ, live Turso, or `.git` remote**. Therefore, the following items have **not** been executed here and must be run on a machine or CI runner with those tools:

- `cd backend && mvn test` (23 JUnit 5 test classes written, not executed in sandbox)
- `docker compose up --build` and `docker compose -f docker-compose.yml -f docker-compose.prod.yml up --build`
- Live Turso database migration execution and `/api/v1/health/db` verification
- End-to-end smoke test across real Redis GEO, RabbitMQ, SSE, and HMAC payment webhook
- Concurrent load test (`SIM_CONCURRENT_ORDERS=200` via `simulator/src/load-simulator.ts`) — **no throughput or 50,000 orders/day claim is made until measured against live infrastructure**
- Public cloud deployment and live backend/Swagger URL verification
- Git commit & push to GitHub (`.git` repository not present in sandbox)
