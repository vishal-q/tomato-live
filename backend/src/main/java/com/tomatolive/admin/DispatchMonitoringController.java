package com.tomatolive.admin;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.geo.RiderLocationStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin dispatch observability endpoint computing real metrics directly from Turso (libSQL)
 * and Redis GEO. Returns zero fabricated values.
 */
@RestController
@RequestMapping("/api/v1/admin/dispatch")
@PreAuthorize("hasRole('ADMIN')")
public class DispatchMonitoringController {

    private final SqlDatabaseClient db;
    private final RiderLocationStore locationStore;
    private final Duration offlineThreshold;

    public DispatchMonitoringController(
            SqlDatabaseClient db,
            RiderLocationStore locationStore,
            @Value("${tomato.rider.offline-threshold-ms:60000}") long offlineThresholdMs
    ) {
        this.db = db;
        this.locationStore = locationStore;
        this.offlineThreshold = Duration.ofMillis(Math.max(10_000L, offlineThresholdMs));
    }

    @GetMapping("/metrics")
    public DispatchMetricsResponse getDispatchMetrics() {
        Instant now = Instant.now();
        String nowIso = now.toString();
        Instant freshCutoff = now.minus(offlineThreshold);

        // Dispatch jobs (transactional outbox lifecycle)
        Optional<SqlRow> jobStats = db.execute(SqlStatement.of("""
                SELECT
                    COUNT(*) AS total_jobs,
                    SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END) AS pending_jobs,
                    SUM(CASE WHEN status = 'PUBLISHED' THEN 1 ELSE 0 END) AS published_jobs,
                    SUM(CASE WHEN status = 'ASSIGNED' THEN 1 ELSE 0 END) AS assigned_jobs,
                    SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END) AS failed_jobs
                FROM dispatch_events
                """)).firstRow();
        long totalDispatchJobs = longVal(jobStats, "total_jobs");
        long pendingDispatchJobs = longVal(jobStats, "pending_jobs");
        long publishedDispatchJobs = longVal(jobStats, "published_jobs");
        long assignedDispatchJobs = longVal(jobStats, "assigned_jobs");
        long failedDispatchJobs = longVal(jobStats, "failed_jobs");

        // Offer breakdown
        Optional<SqlRow> offerStats = db.execute(SqlStatement.of("""
                SELECT
                    SUM(CASE WHEN status = 'PENDING' AND expires_at > ? THEN 1 ELSE 0 END) AS active_offers,
                    SUM(CASE WHEN status = 'ACCEPTED' THEN 1 ELSE 0 END) AS accepted_offers,
                    SUM(CASE WHEN status = 'EXPIRED' THEN 1 ELSE 0 END) AS expired_offers,
                    SUM(CASE WHEN status = 'REJECTED' THEN 1 ELSE 0 END) AS rejected_offers,
                    SUM(CASE WHEN status = 'CANCELLED' THEN 1 ELSE 0 END) AS cancelled_offers
                FROM dispatch_offers
                """, SqlParameter.text(nowIso))).firstRow();
        long activeOffers = longVal(offerStats, "active_offers");
        long successfulAssignments = longVal(offerStats, "accepted_offers");
        long expiredOffers = longVal(offerStats, "expired_offers");
        long rejectedOffers = longVal(offerStats, "rejected_offers");
        long cancelledOffers = longVal(offerStats, "cancelled_offers");

        // Unassigned READY orders
        long unassignedReadyOrders = longVal(db.execute(SqlStatement.of("""
                SELECT COUNT(*) AS cnt
                FROM orders
                WHERE status IN ('READY', 'READY_FOR_PICKUP', 'PENDING_ASSIGNMENT')
                  AND assigned_rider_id IS NULL
                """)).firstRow(), "cnt");

        // Rider status & capacity utilization
        Optional<SqlRow> riderStats = db.execute(SqlStatement.of("""
                SELECT
                    SUM(CASE WHEN status = 'AVAILABLE' THEN 1 ELSE 0 END) AS available_riders,
                    SUM(CASE WHEN status = 'BUSY' THEN 1 ELSE 0 END) AS busy_riders,
                    SUM(CASE WHEN status = 'UNAVAILABLE' THEN 1 ELSE 0 END) AS unavailable_riders,
                    SUM(CASE WHEN status = 'OFFLINE' THEN 1 ELSE 0 END) AS offline_riders,
                    SUM(active_orders) AS total_active_orders,
                    SUM(max_capacity) AS total_capacity
                FROM riders
                """)).firstRow();
        long availableRiders = longVal(riderStats, "available_riders");
        long busyRiders = longVal(riderStats, "busy_riders");
        long unavailableRiders = longVal(riderStats, "unavailable_riders");
        long offlineRiders = longVal(riderStats, "offline_riders");
        long totalActiveOrders = longVal(riderStats, "total_active_orders");
        long totalRiderCapacity = longVal(riderStats, "total_capacity");
        double capacityUtilizationPercent = totalRiderCapacity <= 0L
                ? 0.0
                : Math.round((totalActiveOrders * 10000.0) / totalRiderCapacity) / 100.0;

        // Average dispatch time across assigned dispatch_events (created_at -> assigned_at)
        List<SqlRow> completedJobs = db.execute(SqlStatement.of("""
                SELECT created_at, assigned_at
                FROM dispatch_events
                WHERE assigned_at IS NOT NULL
                ORDER BY assigned_at DESC
                LIMIT 200
                """)).rows();
        long totalLatencyMs = 0L;
        int latencySamples = 0;
        for (SqlRow row : completedJobs) {
            try {
                Instant created = Instant.parse(row.getString("created_at"));
                Instant assigned = Instant.parse(row.getString("assigned_at"));
                long ms = Duration.between(created, assigned).toMillis();
                if (ms >= 0L) {
                    totalLatencyMs += ms;
                    latencySamples++;
                }
            } catch (RuntimeException ignored) {
                // Skip malformed timestamp rows
            }
        }
        double avgDispatchTimeMs = latencySamples == 0 ? 0.0 : Math.round((totalLatencyMs * 100.0) / latencySamples) / 100.0;

        // Redis GEO health & live counts
        boolean redisAvailable = true;
        long redisTrackedRiders = 0L;
        long redisFreshRiders = 0L;
        try {
            redisTrackedRiders = locationStore.countTrackedRiders();
            redisFreshRiders = locationStore.countFreshRiders(freshCutoff);
        } catch (RuntimeException ex) {
            redisAvailable = false;
        }

        return new DispatchMetricsResponse(
                totalDispatchJobs,
                pendingDispatchJobs,
                publishedDispatchJobs,
                assignedDispatchJobs,
                failedDispatchJobs,
                successfulAssignments,
                expiredOffers + rejectedOffers + failedDispatchJobs,
                activeOffers,
                expiredOffers,
                rejectedOffers,
                cancelledOffers,
                avgDispatchTimeMs,
                unassignedReadyOrders,
                availableRiders,
                busyRiders,
                unavailableRiders,
                offlineRiders,
                totalActiveOrders,
                totalRiderCapacity,
                capacityUtilizationPercent,
                redisTrackedRiders,
                redisFreshRiders,
                redisAvailable,
                now
        );
    }

    private static long longVal(Optional<SqlRow> rowOpt, String col) {
        if (rowOpt.isEmpty()) {
            return 0L;
        }
        SqlRow row = rowOpt.get();
        Object raw = row.get(col);
        if (raw == null) {
            return 0L;
        }
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(raw.toString());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    public record DispatchMetricsResponse(
            long totalDispatchJobs,
            long pendingDispatchJobs,
            long publishedDispatchJobs,
            long assignedDispatchJobs,
            long failedDispatchJobs,
            long successfulAssignments,
            long failedAssignments,
            long activeOffers,
            long expiredOffers,
            long rejectedOffers,
            long cancelledOffers,
            double avgDispatchTimeMs,
            long unassignedReadyOrders,
            long availableRiders,
            long busyRiders,
            long unavailableRiders,
            long offlineRiders,
            long totalActiveOrders,
            long totalRiderCapacity,
            double capacityUtilizationPercent,
            long redisTrackedRiders,
            long redisFreshRiders,
            boolean redisAvailable,
            Instant generatedAt
    ) {}
}
