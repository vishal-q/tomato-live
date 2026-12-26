package com.tomatolive.geo;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Configurable Haversine straight-line ETA engine.
 * Explicitly labels distance as STRAIGHT_LINE_HAVERSINE and does NOT claim real-time traffic data.
 */
@Service
public class HaversineEtaEngineService implements EtaEngineService {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private final double avgSpeedKmh;
    private final double delayMultiplier;
    private final Duration staleThreshold;
    private final double minBroadcastDistanceDeltaKm;

    public HaversineEtaEngineService(
            @Value("${tomato.eta.avg-speed-kmh:24.0}") double avgSpeedKmh,
            @Value("${tomato.eta.delay-multiplier:1.25}") double delayMultiplier,
            @Value("${tomato.rider.offline-threshold-ms:60000}") long staleThresholdMs,
            @Value("${tomato.eta.min-broadcast-delta-km:0.08}") double minBroadcastDistanceDeltaKm
    ) {
        this.avgSpeedKmh = Math.max(5.0, avgSpeedKmh);
        this.delayMultiplier = Math.max(1.0, delayMultiplier);
        this.staleThreshold = Duration.ofMillis(Math.max(10_000L, staleThresholdMs));
        this.minBroadcastDistanceDeltaKm = Math.max(0.01, minBroadcastDistanceDeltaKm);
    }

    @Override
    public EtaResult calculate(
            Double riderLat,
            Double riderLng,
            Double targetLat,
            Double targetLng,
            Instant locationUpdatedAt,
            Instant now
    ) {
        if (riderLat == null || riderLng == null
                || !Double.isFinite(riderLat) || !Double.isFinite(riderLng)) {
            return EtaResult.unavailable("Rider live coordinates are unavailable", now, locationUpdatedAt, false);
        }
        if (targetLat == null || targetLng == null
                || !Double.isFinite(targetLat) || !Double.isFinite(targetLng)) {
            return EtaResult.unavailable("Destination coordinates are unavailable", now, locationUpdatedAt, false);
        }
        if (locationUpdatedAt == null) {
            return EtaResult.unavailable("Rider location timestamp is missing", now, null, true);
        }
        boolean stale = Duration.between(locationUpdatedAt, now).compareTo(staleThreshold) > 0;
        if (stale) {
            return EtaResult.unavailable(
                    "Rider location is stale; waiting for a fresh GPS ping",
                    now, locationUpdatedAt, true);
        }

        double straightLineKm = haversineKm(riderLat, riderLng, targetLat, targetLng);
        double baseMinutes = (straightLineKm / avgSpeedKmh) * 60.0;
        double adjustedMinutes = baseMinutes * delayMultiplier;
        int etaMinutes = (int) Math.max(1, Math.ceil(adjustedMinutes));

        return new EtaResult(
                true,
                etaMinutes,
                straightLineKm,
                "STRAIGHT_LINE_HAVERSINE",
                "Estimated using straight-line Haversine distance with configurable delay factor (no live traffic provider integrated)",
                now,
                locationUpdatedAt,
                false,
                false
        );
    }

    @Override
    public boolean shouldBroadcast(Optional<EtaResult> previous, EtaResult next) {
        if (previous.isEmpty()) {
            return true;
        }
        EtaResult prev = previous.get();
        if (prev.available() != next.available() || prev.staleLocation() != next.staleLocation()) {
            return true;
        }
        if (!next.available()) {
            return false;
        }
        if (!next.minutes().equals(prev.minutes())) {
            return true;
        }
        double distDelta = Math.abs((next.distanceKm() == null ? 0.0 : next.distanceKm())
                - (prev.distanceKm() == null ? 0.0 : prev.distanceKm()));
        return distDelta >= minBroadcastDistanceDeltaKm;
    }

    public static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2.0) * Math.sin(dLon / 2.0);
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
        return Math.round(EARTH_RADIUS_KM * c * 100.0) / 100.0;
    }
}
