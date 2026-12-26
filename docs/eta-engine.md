# ETA Engine (Phase 6)

Tomato Live isolates ETA computation behind the provider-independent `com.tomatolive.geo.EtaEngineService` interface.

## Current Implementation: `HaversineEtaEngineService`

- Computes straight-line great-circle distance using the Haversine formula.
- Converts distance to estimated minutes with configurable average speed and delay multiplier:
  - `ETA_AVG_SPEED_KMH` (default `24.0`)
  - `ETA_DELAY_MULTIPLIER` (default `1.25`)
  - `ETA_MIN_BROADCAST_DELTA_KM` (default `0.08`)
  - `RIDER_OFFLINE_THRESHOLD_MS` (default `60000`)
- Formula: `ceil(((distanceKm / avgSpeedKmh) * 60) * delayMultiplier)`, minimum `1` minute when available.

## Honesty & Transparency Guarantees

Every `EtaResult` explicitly includes:
- `distanceType`: `"STRAIGHT_LINE_HAVERSINE"`
- `trafficDataIncluded`: `false`
- `staleLocation`: `true` when the rider's Redis heartbeat exceeds the freshness threshold
- `available`: `false` (with a factual `reason`) whenever rider coordinates, destination coordinates, or timestamp are missing or stale.

## Leg Selection

- Before pickup (`READY`, `ASSIGNED`): computes distance from rider to restaurant pickup coordinates.
- After pickup (`PICKED_UP`): computes distance from rider to customer delivery coordinates when persisted, otherwise falls back to restaurant coordinates.

## Broadcast Stability (Hysteresis)

`shouldBroadcast(previous, next)` suppresses noisy SSE `eta` events when GPS jitter moves the rider less than `ETA_MIN_BROADCAST_DELTA_KM` and the rounded minute value has not changed.

## Future Road-Routing Integration

To plug in a real routing engine with live traffic data, implement `EtaEngineService` as a Spring bean without changing controllers, SSE streams, or AI support tools.
