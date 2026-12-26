package com.tomatolive.geo;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically detects riders whose Redis heartbeat has expired, removes them from
 * Redis GEO, and marks their Turso availability status OFFLINE so stale riders stop
 * receiving dispatch offers.
 */
@Component
public class RiderOfflineDetectionScheduler {

    private static final Logger log = LoggerFactory.getLogger(RiderOfflineDetectionScheduler.class);

    private final RiderLocationStore geoService;
    private final SqlDatabaseClient db;
    private final Duration offlineThreshold;

    public RiderOfflineDetectionScheduler(
            RiderLocationStore geoService,
            SqlDatabaseClient db,
            @Value("${tomato.rider.offline-threshold-ms:60000}") long thresholdMs
    ) {
        this.geoService = geoService;
        this.db = db;
        this.offlineThreshold = Duration.ofMillis(thresholdMs);
    }

    @Scheduled(fixedDelayString = "${tomato.rider.offline-check-ms:15000}")
    public int markStaleRidersOffline() {
        Instant now = Instant.now();
        Instant cutoff = now.minus(offlineThreshold);
        Set<String> staleRiderIds;
        try {
            staleRiderIds = geoService.findStaleRiders(cutoff);
        } catch (RuntimeException ex) {
            log.debug("Redis unavailable during stale rider detection: {}", ex.getMessage());
            return 0;
        }
        int markedOffline = 0;
        for (String riderId : staleRiderIds) {
            try {
                geoService.removeLocation(riderId);
            } catch (RuntimeException ex) {
                log.debug("Failed removing stale Redis location for rider {}: {}", riderId, ex.getMessage());
            }
            // Only flip AVAILABLE -> OFFLINE (never alter active_orders or assigned deliveries).
            // Riders who are BUSY keep their active delivery intact; UNAVAILABLE/SUSPENDED remain unchanged.
            var res = db.execute(SqlStatement.of("""
                    UPDATE riders
                    SET status = 'OFFLINE',
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND status = 'AVAILABLE'
                    """, SqlParameter.text(now.toString()), SqlParameter.text(riderId)));
            if (res.affectedRowCount() == 1L) {
                markedOffline++;
                log.info("Marked stale rider {} OFFLINE after {}s heartbeat timeout (active deliveries preserved)",
                        riderId, offlineThreshold.toSeconds());
            }
        }
        return markedOffline;
    }
}
