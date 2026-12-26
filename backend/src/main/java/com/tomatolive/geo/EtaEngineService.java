package com.tomatolive.geo;

import java.time.Instant;
import java.util.Optional;

/**
 * Provider-independent ETA calculation port.
 * Initial implementation uses Haversine straight-line distance with configurable speed
 * and delay factor; future implementations can delegate to a road-routing API without
 * altering controllers, SSE fan-out, or AI support tools.
 */
public interface EtaEngineService {

    /**
     * Computes an ETA estimate from live rider coordinates to the target destination.
     * Returns unavailable when required coordinates are missing or location data is stale.
     */
    EtaResult calculate(
            Double riderLat,
            Double riderLng,
            Double targetLat,
            Double targetLng,
            Instant locationUpdatedAt,
            Instant now
    );

    /**
     * Determines whether a new ETA update differs meaningfully enough from the previous
     * estimate to warrant broadcasting (avoids noisy oscillation on SSE).
     */
    boolean shouldBroadcast(Optional<EtaResult> previous, EtaResult next);

    record EtaResult(
            boolean available,
            Integer minutes,
            Double distanceKm,
            String distanceType,
            String reason,
            Instant calculatedAt,
            Instant locationUpdatedAt,
            boolean staleLocation,
            boolean trafficDataIncluded
    ) {
        public static EtaResult unavailable(String reason, Instant now, Instant locationUpdatedAt, boolean stale) {
            return new EtaResult(false, null, null, "STRAIGHT_LINE_HAVERSINE", reason, now, locationUpdatedAt, stale, false);
        }
    }
}
