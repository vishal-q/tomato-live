package com.tomatolive.geo;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Selectively persists significant rider location checkpoints to Turso (libSQL).
 * Routine high-frequency 5-second GPS pings are ALWAYS ignored here and live only in Redis GEO.
 */
@Service
public class SelectiveLocationHistoryService {

    private static final Logger log = LoggerFactory.getLogger(SelectiveLocationHistoryService.class);

    private final SqlDatabaseClient db;
    private final double minDistanceMeters;
    private final Duration minInterval;
    private final ConcurrentHashMap<String, RecordedPoint> lastRecorded = new ConcurrentHashMap<>();

    public SelectiveLocationHistoryService(
            SqlDatabaseClient db,
            @Value("${tomato.rider.history-min-distance-m:250}") double minDistanceMeters,
            @Value("${tomato.rider.history-min-interval-ms:300000}") long minIntervalMs
    ) {
        this.db = db;
        this.minDistanceMeters = Math.max(50.0, minDistanceMeters);
        this.minInterval = Duration.ofMillis(Math.max(30_000L, minIntervalMs));
    }

    /**
     * Persists a location snapshot ONLY if the rider moved significantly or sufficient time elapsed.
     *
     * @return true if a selective snapshot was written to Turso, false if skipped
     */
    public boolean recordIfSignificant(
            String riderId,
            double latitude,
            double longitude,
            Double accuracyMeters,
            Instant now
    ) {
        RecordedPoint previous = lastRecorded.get(riderId);
        String reason = null;
        if (previous == null) {
            reason = "PERIODIC_SNAPSHOT";
        } else {
            double movedMeters = haversineMeters(previous.latitude(), previous.longitude(), latitude, longitude);
            Duration elapsed = Duration.between(previous.recordedAt(), now);
            if (movedMeters >= minDistanceMeters) {
                reason = "SIGNIFICANT_MOVE";
            } else if (!elapsed.minus(minInterval).isNegative()) {
                reason = "PERIODIC_SNAPSHOT";
            }
        }
        if (reason == null) {
            return false;
        }
        return persist(riderId, latitude, longitude, accuracyMeters, reason, now);
    }

    public boolean recordEventSnapshot(
            String riderId,
            double latitude,
            double longitude,
            Double accuracyMeters,
            String reason,
            Instant now
    ) {
        return persist(riderId, latitude, longitude, accuracyMeters, reason, now);
    }

    private boolean persist(
            String riderId,
            double latitude,
            double longitude,
            Double accuracyMeters,
            String reason,
            Instant now
    ) {
        try {
            db.execute(SqlStatement.of("""
                    INSERT INTO rider_location_history (
                        id, rider_id, latitude, longitude, accuracy_meters, reason, recorded_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(riderId),
                    SqlParameter.real(latitude),
                    SqlParameter.real(longitude),
                    SqlParameter.real(accuracyMeters),
                    SqlParameter.text(reason),
                    SqlParameter.text(now.toString())
            ));
            lastRecorded.put(riderId, new RecordedPoint(latitude, longitude, now));
            return true;
        } catch (RuntimeException ex) {
            // Selective history must never break live Redis location ingestion
            log.debug("Skipped selective history write for rider {}: {}", riderId, ex.getMessage());
            return false;
        }
    }

    static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        double earthRadiusMeters = 6_371_000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2.0) * Math.sin(dLon / 2.0);
        return earthRadiusMeters * 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
    }

    private record RecordedPoint(double latitude, double longitude, Instant recordedAt) {}
}
