package com.tomatolive.riders;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.RiderRecord;
import com.tomatolive.domain.RiderStatus;
import com.tomatolive.domain.UserRole;
import com.tomatolive.geo.EtaCalculator;
import com.tomatolive.geo.RiderGeoLocationService;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.RiderCapacityRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Rider operations controller.
 * - Availability & capacity state live in Turso (libSQL).
 * - High-frequency GPS pings are stored strictly in Redis GEO and fanned out over SSE.
 */
@RestController
@RequestMapping("/api/v1/riders")
public class RiderController {

    private final SqlDatabaseClient db;
    private final RiderCapacityRepository riderCapacityRepository;
    private final OrderRepository orderRepository;
    private final RiderGeoLocationService geoService;
    private final EtaCalculator etaCalculator;
    private final OrderEventHub eventHub;

    public RiderController(
            SqlDatabaseClient db,
            RiderCapacityRepository riderCapacityRepository,
            OrderRepository orderRepository,
            RiderGeoLocationService geoService,
            EtaCalculator etaCalculator,
            OrderEventHub eventHub
    ) {
        this.db = db;
        this.riderCapacityRepository = riderCapacityRepository;
        this.orderRepository = orderRepository;
        this.geoService = geoService;
        this.etaCalculator = etaCalculator;
        this.eventHub = eventHub;
    }

    @GetMapping("/me")
    public RiderRecord getProfile(@AuthenticationPrincipal AuthenticatedUser user) {
        String riderId = requireRiderId(user);
        return riderCapacityRepository.findById(riderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider profile not found"));
    }

    @PostMapping("/status")
    public RiderRecord updateStatus(
            @AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody StatusRequest request
    ) {
        String riderId = requireRiderId(user);
        Instant now = Instant.now();
        RiderStatus next = request.status() == RiderStatus.AVAILABLE ? RiderStatus.AVAILABLE : RiderStatus.OFFLINE;

        db.execute(SqlStatement.of("""
                UPDATE riders
                SET status = ?,
                    version = version + 1,
                    updated_at = ?
                WHERE id = ?
                """,
                SqlParameter.text(next.name()),
                SqlParameter.text(now.toString()),
                SqlParameter.text(riderId)
        ));

        if (next == RiderStatus.OFFLINE) {
            try {
                geoService.removeLocation(riderId);
            } catch (RuntimeException ignored) {
                // Redis outage should not prevent toggling offline status in Turso
            }
        }
        return riderCapacityRepository.findById(riderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rider profile not found"));
    }

    @PostMapping("/location")
    public Map<String, Object> updateLocation(
            @AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody LocationPingRequest request
    ) {
        String riderId = requireRiderId(user);
        // Stored exclusively in Redis GEO — NEVER written to Turso
        geoService.updateLocation(riderId, request.latitude(), request.longitude());

        Instant now = Instant.now();
        // Broadcast live coordinates + ETA to active orders assigned to this rider over SSE
        List<com.tomatolive.db.SqlRow> activeOrders = db.execute(SqlStatement.of("""
                SELECT o.id AS order_id, r.pickup_latitude, r.pickup_longitude
                FROM orders o
                JOIN restaurants r ON r.id = o.restaurant_id
                WHERE o.assigned_rider_id = ?
                  AND o.status IN ('ASSIGNED', 'PICKED_UP')
                """, SqlParameter.text(riderId))).rows();

        for (com.tomatolive.db.SqlRow row : activeOrders) {
            String orderId = row.getString("order_id");
            double pickupLat = row.getDouble("pickup_latitude");
            double pickupLon = row.getDouble("pickup_longitude");
            var est = etaCalculator.estimate(request.latitude(), request.longitude(), pickupLat, pickupLon, true);
            eventHub.publish(orderId, "rider.location", Map.of(
                    "riderId", riderId,
                    "latitude", request.latitude(),
                    "longitude", request.longitude(),
                    "distanceKm", est.distanceKm(),
                    "etaMinutes", est.etaMinutes(),
                    "timestamp", now.toString()
            ));
        }
        return Map.of("storedIn", "redis-geo", "broadcastOrders", activeOrders.size(), "timestamp", now.toString());
    }

    @PostMapping("/orders/{orderId}/pickup")
    public Map<String, Object> markPickedUp(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String orderId
    ) {
        String riderId = requireRiderId(user);
        Instant now = Instant.now();
        String nowIso = now.toString();

        boolean ok = db.inTransaction(tx -> {
            SqlResult updated = tx.execute(SqlStatement.of("""
                    UPDATE orders
                    SET status = 'PICKED_UP',
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND assigned_rider_id = ?
                      AND status = 'ASSIGNED'
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(orderId),
                    SqlParameter.text(riderId)
            ));
            if (updated.affectedRowCount() != 1L) {
                tx.rollback();
                return false;
            }
            tx.execute(SqlStatement.of("""
                    INSERT INTO order_status_history (
                        id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                    ) VALUES (?, ?, 'ASSIGNED', 'PICKED_UP', 'RIDER', ?, 'Order picked up from restaurant', ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(orderId),
                    SqlParameter.text(riderId),
                    SqlParameter.text(nowIso)
            ));
            return true;
        });

        if (!ok) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order cannot be marked picked up");
        }
        eventHub.publish(orderId, "order.status", Map.of(
                "orderId", orderId,
                "status", OrderStatus.PICKED_UP.name(),
                "riderId", riderId,
                "timestamp", nowIso
        ));
        return Map.of("orderId", orderId, "status", OrderStatus.PICKED_UP.name());
    }

    @PostMapping("/orders/{orderId}/deliver")
    public Map<String, Object> markDelivered(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String orderId
    ) {
        String riderId = requireRiderId(user);
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        if (!riderId.equals(order.assignedRiderId()) && user.role() != UserRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Order not assigned to this rider");
        }

        Instant now = Instant.now();
        String nowIso = now.toString();

        boolean ok = db.inTransaction(tx -> {
            SqlResult updated = tx.execute(SqlStatement.of("""
                    UPDATE orders
                    SET status = 'DELIVERED',
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND assigned_rider_id = ?
                      AND status IN ('ASSIGNED', 'PICKED_UP')
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(orderId),
                    SqlParameter.text(order.assignedRiderId())
            ));
            if (updated.affectedRowCount() != 1L) {
                tx.rollback();
                return false;
            }
            tx.execute(SqlStatement.of("""
                    UPDATE riders
                    SET active_orders = active_orders - 1,
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND active_orders > 0
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(order.assignedRiderId())
            ));
            tx.execute(SqlStatement.of("""
                    UPDATE order_assignments
                    SET status = 'COMPLETED',
                        released_at = ?
                    WHERE order_id = ?
                      AND status = 'ASSIGNED'
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(orderId)
            ));
            tx.execute(SqlStatement.of("""
                    UPDATE rider_capacity_reservations
                    SET status = 'RELEASED',
                        updated_at = ?
                    WHERE order_id = ?
                      AND status IN ('RESERVED', 'COMMITTED')
                    """,
                    SqlParameter.text(nowIso),
                    SqlParameter.text(orderId)
            ));
            tx.execute(SqlStatement.of("""
                    INSERT INTO order_status_history (
                        id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                    ) VALUES (?, ?, ?, 'DELIVERED', 'RIDER', ?, 'Order delivered; rider capacity released', ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(orderId),
                    SqlParameter.text(order.status().name()),
                    SqlParameter.text(riderId),
                    SqlParameter.text(nowIso)
            ));
            return true;
        });

        if (!ok) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order cannot be marked delivered");
        }
        eventHub.publish(orderId, "order.status", Map.of(
                "orderId", orderId,
                "status", OrderStatus.DELIVERED.name(),
                "riderId", order.assignedRiderId(),
                "timestamp", nowIso
        ));
        return Map.of("orderId", orderId, "status", OrderStatus.DELIVERED.name());
    }

    private String requireRiderId(AuthenticatedUser user) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (user.riderId() != null && !user.riderId().isBlank()) {
            return user.riderId();
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Rider profile required");
    }

    public record StatusRequest(@NotNull RiderStatus status) {}

    public record LocationPingRequest(
            @DecimalMin("-90.0") @DecimalMax("90.0") double latitude,
            @DecimalMin("-180.0") @DecimalMax("180.0") double longitude
    ) {}
}
