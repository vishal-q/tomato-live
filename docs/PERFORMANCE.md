# Performance & Load Testing Guide (Phase 9)

## Honest Claim Statement

**No live throughput claim is made until executed against a running Docker Compose stack with Turso, Redis GEO, and RabbitMQ.** This sandbox lacks Java, Maven, Docker, Redis, RabbitMQ, and live Turso credentials, so live benchmark numbers have **not** been fabricated.

## Challenge Workload Targets

| Metric | Target | Notes |
| --- | --- | --- |
| Average daily throughput | `50,000 orders/day` (`~34.72 orders/min` average) | Reported as `meets50kPerDayAvgThroughput` only when measured rate >= `34.72/min` with error rate `< 1%` |
| Simultaneous order burst | `200 concurrent POST /api/orders` | Supported via `SIM_CONCURRENT_ORDERS=200` |
| Active rider GPS load | `100 riders`, ping every `5s` (`~20 req/s` to Redis GEO) | Never written to Turso on routine pings |
| Simultaneous SSE clients | Configurable `SIM_SSE_CONNECTIONS` (default `25`) | Measures real time-to-first-event delivery |
| Double assignments | Strictly `0` | Enforced in Turso via `BEGIN IMMEDIATE` + partial UNIQUE index |

## Reproducible Commands

Ensure `docker compose up --build` is running with `ENABLE_EVAL_ENDPOINTS=true` and valid Turso credentials:

```bash
cd simulator
npm run build

# Sustained load (100 riders, 300 orders over 120s, 25 SSE clients)
SIMULATOR_TARGET_URL=http://localhost:8080 \
SIM_RIDERS=100 SIM_ORDERS=300 SIM_DURATION_SECONDS=120 SIM_SSE_CONNECTIONS=25 \
npm run simulate:load

# Burst test (200 simultaneous order creations)
SIMULATOR_TARGET_URL=http://localhost:8080 \
SIM_RIDERS=100 SIM_CONCURRENT_ORDERS=200 SIM_SSE_CONNECTIONS=50 \
npm run simulate:load
```

## Measured Metrics Output by `simulator/src/load-simulator.ts`

- `throughput.measuredOrdersPerMin` vs `targetDailyEquivalentOrdersPerMin` (`34.72`)
- `reliability.assignmentSuccessRatePct`, `doubleAssignments`, `unassignedOrders`, `gpsPingErrors`, `sseErrors`, `errorRatePct`
- `latencies` (count, avg, **p50**, **p95**, **p99**):
  - `orderCreateApi` (`POST /api/orders`)
  - `redisGeoLocationUpdate` (`POST /api/riders/:id/location`)
  - `offerAcceptApi` (`POST /api/riders/:id/offers/:offerId/accept`)
  - `dispatchToAssignment` (`READY` → accepted)
  - `sseFirstEventDelivery` (`GET /api/orders/:id/track`)
- `backendMetrics` snapshot from `GET /api/v1/admin/dispatch/metrics` (Turso + Redis GEO live counters).

## Expected Bottlenecks to Monitor Locally

1. **Turso HTTP Pipeline RTT:** Each `BEGIN IMMEDIATE` transaction makes an HTTPS round-trip to the hosted libSQL region. Co-locate backend and Turso region to minimize dispatch p95.
2. **Single-writer SQLite/libSQL lock contention:** High concurrent burst writes serialize at the primary writer; transactional outbox keeps HTTP request threads decoupled from dispatch searches.
3. **Mock/dev BCrypt actor seeding:** Run `POST /api/eval/actors` once before timing measurements so BCrypt hashing doesn't skew API latency.
