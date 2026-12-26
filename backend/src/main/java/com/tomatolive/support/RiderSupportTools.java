package com.tomatolive.support;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.geo.EtaEngineService;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Point;
import org.springframework.stereotype.Service;

/**
 * Controlled, ownership-enforced backend tools for live rider coordinates and ETA.
 * Never exposes private rider personal information (email, phone, internal IDs).
 */
@Service
public class RiderSupportTools {

    private final SqlDatabaseClient db;
    private final OrderSupportTools orderTools;
    private final RestaurantRepository restaurantRepository;
    private final RiderLocationStore locationStore;
    private final EtaEngineService etaEngine;
    private final Duration staleThreshold;

    public RiderSupportTools(
            SqlDatabaseClient db,
            OrderSupportTools orderTools,
            RestaurantRepository restaurantRepository,
            RiderLocationStore locationStore,
            EtaEngineService etaEngine,
            @Value("${tomato.rider.offline-threshold-ms:60000}") long staleThresholdMs
    ) {
        this.db = db;
        this.orderTools = orderTools;
        this.restaurantRepository = restaurantRepository;
        this.locationStore = locationStore;
        this.etaEngine = etaEngine;
        this.staleThreshold = Duration.ofMillis(Math.max(10_000L, staleThresholdMs));
    }

    public Map<String, Object> getRiderLocation(String orderId, AuthenticatedUser caller) {
        Optional<OrderRecord> orderOpt = orderTools.findAuthorizedOrder(orderId, caller);
        if (orderOpt.isEmpty()) {
            return Map.of("found", false, "error", "Order not found or not accessible");
        }
        OrderRecord order = orderOpt.get();
        if (order.assignedRiderId() == null) {
            return Map.of(
                    "found", true,
                    "available", false,
                    "reason", "No rider is currently assigned to this order."
            );
        }
        Instant now = Instant.now();
        try {
            Optional<Point> posOpt = locationStore.getRiderCoordinates(order.assignedRiderId());
            Optional<Instant> seenOpt = locationStore.getLastSeen(order.assignedRiderId());
            if (posOpt.isEmpty()) {
                return Map.of(
                        "found", true,
                        "available", false,
                        "stale", false,
                        "reason", "Your rider's latest location is currently unavailable. We will show updated tracking information when a new location ping arrives."
                );
            }
            Instant updatedAt = seenOpt.orElse(null);
            boolean stale = updatedAt == null || Duration.between(updatedAt, now).compareTo(staleThreshold) > 0;
            return Map.of(
                    "found", true,
                    "available", !stale,
                    "stale", stale,
                    "lat", posOpt.get().getY(),
                    "lng", posOpt.get().getX(),
                    "updatedAt", updatedAt == null ? "" : updatedAt.toString(),
                    "reason", stale ? "Your rider's latest location is stale; waiting for a fresh GPS ping." : "Live GPS coordinates from Redis GEO"
            );
        } catch (RuntimeException ex) {
            return Map.of(
                    "found", true,
                    "available", false,
                    "reason", "Live location tracking is temporarily unavailable."
            );
        }
    }

    public Map<String, Object> calculateETA(String orderId, AuthenticatedUser caller) {
        Optional<OrderRecord> orderOpt = orderTools.findAuthorizedOrder(orderId, caller);
        if (orderOpt.isEmpty()) {
            return Map.of("found", false, "error", "Order not found or not accessible");
        }
        OrderRecord order = orderOpt.get();
        if (order.assignedRiderId() == null) {
            return Map.of("found", true, "available", false, "reason", "No rider assigned yet.");
        }
        Instant now = Instant.now();
        Double riderLat = null;
        Double riderLng = null;
        Instant updatedAt = null;
        try {
            Optional<Point> posOpt = locationStore.getRiderCoordinates(order.assignedRiderId());
            if (posOpt.isPresent()) {
                riderLat = posOpt.get().getY();
                riderLng = posOpt.get().getX();
            }
            updatedAt = locationStore.getLastSeen(order.assignedRiderId()).orElse(null);
        } catch (RuntimeException ex) {
            return Map.of("found", true, "available", false, "reason", "Live location store is temporarily unavailable.");
        }

        Double targetLat = null;
        Double targetLng = null;
        Optional<SqlRow> coordRow = db.execute(SqlStatement.of(
                "SELECT delivery_latitude, delivery_longitude FROM orders WHERE id = ?",
                SqlParameter.text(order.id())
        )).firstRow();
        if (order.status() == OrderStatus.PICKED_UP
                && coordRow.isPresent()
                && !coordRow.get().isNull("delivery_latitude")
                && !coordRow.get().isNull("delivery_longitude")) {
            targetLat = coordRow.get().getDouble("delivery_latitude");
            targetLng = coordRow.get().getDouble("delivery_longitude");
        } else {
            Optional<RestaurantRecord> restOpt = restaurantRepository.findById(order.restaurantId());
            if (restOpt.isPresent()) {
                targetLat = restOpt.get().pickupLatitude();
                targetLng = restOpt.get().pickupLongitude();
            }
        }

        EtaEngineService.EtaResult eta = etaEngine.calculate(riderLat, riderLng, targetLat, targetLng, updatedAt, now);
        if (!eta.available()) {
            return Map.of(
                    "found", true,
                    "available", false,
                    "staleLocation", eta.staleLocation(),
                    "reason", eta.reason()
            );
        }
        return Map.of(
                "found", true,
                "available", true,
                "minutes", eta.minutes(),
                "distanceKm", eta.distanceKm(),
                "distanceType", eta.distanceType(),
                "trafficDataIncluded", eta.trafficDataIncluded()
        );
    }
}
