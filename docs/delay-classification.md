# Delay Classification Engine (Phase 7)

`com.tomatolive.support.DelayClassificationService` performs deterministic, evidence-backed delay attribution using authoritative **Turso (libSQL)** records and live **Redis GEO** freshness.

## Supported Categories

| Category | Evidence Rule |
| --- | --- |
| `PAYMENT_DELAY` | Order is `PLACED`/`CREATED` and payment is `FAILED` or still unpaid after >= 3 min. |
| `RIDER_LOCATION_STALE` | Assigned/picked-up order whose rider's Redis heartbeat exceeds freshness threshold. |
| `RIDER_UNAVAILABLE` | Unassigned ready order with `NO_ELIGIBLE_RIDERS` error or >= 2 expired/rejected offers. |
| `DISPATCH_DELAY` | Unassigned order ready >= 5 min, dispatch job `FAILED`, or >= 1 expired/rejected offer. |
| `RESTAURANT_PREPARATION_DELAY` | Order accepted >= 20 min ago and not yet marked `READY`. |
| `TRAFFIC_OR_TRAVEL_DELAY` | Order `PICKED_UP` >= 25 min ago and not yet delivered (no live traffic feed connected). |
| `UNKNOWN` | Returned whenever evidence is insufficient (low confidence `0.25`). |

## Persistence

Every classification is persisted to Turso table `order_delay_classifications` (migration `V007__phase6_phase7_tracking_delays.sql`) with:
- `id`, `order_id`, `category`, `confidence`, `evidence_json`, `summary`, `source` (`'DETERMINISTIC'`), `classified_at`.

## Admin Endpoints

- `GET /api/v1/admin/delays?limit=50` — lists recent persisted delay classifications (`ADMIN` only).
- `POST /api/v1/admin/delays/{orderId}/classify` — runs a fresh evidence-backed classification for the given order and persists it (`ADMIN` only).
