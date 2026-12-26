package com.tomatolive.orders;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.OrderStatusHistoryRecord;
import com.tomatolive.domain.PaymentRecord;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.domain.RiderRecord;
import com.tomatolive.domain.RiderStatus;
import com.tomatolive.domain.UserRole;
import com.tomatolive.geo.EtaEngineService;
import com.tomatolive.geo.RiderLocationStore;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.OrderStatusHistoryRepository;
import com.tomatolive.repository.PaymentRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.repository.RiderCapacityRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Phase 6 Real-Time Order Tracking controller providing:
 *   - GET /api/orders/{id}/track (authenticated SSE stream with ownership check,
 *     initial database/Redis snapshot, location, status, eta, delivery_update, heartbeat)
 *   - GET /api/orders/{id}/tracking-snapshot (REST view for initial render & timeline hydration)
 */
@RestController
@RequestMapping("/api/orders")
public class OrderTrackingController {

    private final SqlDatabaseClient db;
    private final OrderRepository orderRepository;
    private final RestaurantRepository restaurantRepository;
    private final PaymentRepository paymentRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final RiderCapacityRepository riderCapacityRepository;
    private final RiderLocationStore locationStore;
    private final EtaEngineService etaEngine;
    private final OrderEventHub eventHub;
    private final Duration staleThreshold;

    public OrderTrackingController(
            SqlDatabaseClient db,
            OrderRepository orderRepository,
            RestaurantRepository restaurantRepository,
            PaymentRepository paymentRepository,
            OrderStatusHistoryRepository historyRepository,
            RiderCapacityRepository riderCapacityRepository,
            RiderLocationStore locationStore,
            EtaEngineService etaEngine,
            OrderEventHub eventHub,
            @Value("${tomato.rider.offline-threshold-ms:60000}") long staleThresholdMs
    ) {
        this.db = db;
        this.orderRepository = orderRepository;
        this.restaurantRepository = restaurantRepository;
        this.paymentRepository = paymentRepository;
        this.historyRepository = historyRepository;
        this.riderCapacityRepository = riderCapacityRepository;
        this.locationStore = locationStore;
        this.etaEngine = etaEngine;
        this.eventHub = eventHub;
        this.staleThreshold = Duration.ofMillis(Math.max(10_000L, staleThresholdMs));
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter trackOrderStream(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String orderId
    ) {
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        enforceOwnership(user, order);

        SseEmitter emitter = eventHub.subscribe(orderId);
        Instant now = Instant.now();

        // Hydrate immediately with authoritative database/Redis state on connect & reconnect
        eventHub.sendDirect(orderId, emitter, "status", Map.of("status", order.status().name()));

        TrackingSnapshot snap = buildSnapshot(order, now);
        if (snap.riderLocation() != null && !snap.riderLocation().stale()) {
            eventHub.sendDirect(orderId, emitter, "location", Map.of(
                    "lat", snap.riderLocation().lat(),
                    "lng", snap.riderLocation().lng(),
                    "updatedAt", snap.riderLocation().updatedAt().toString()
            ));
        }
        if (snap.eta().available() && snap.eta().minutes() != null && snap.eta().distanceKm() != null) {
            eventHub.sendDirect(orderId, emitter, "eta", Map.of(
                    "minutes", snap.eta().minutes(),
                    "distanceKm", snap.eta().distanceKm(),
                    "distanceType", snap.eta().distanceType()
            ));
        }
        eventHub.sendDirect(orderId, emitter, "delivery_update", Map.of(
                "message", statusMessage(order.status(), snap.riderOffline(), snap.riderLocation()),
                "timestamp", now.toString()
        ));
        return emitter;
    }

    @GetMapping("/{id}/tracking-snapshot")
    public TrackingSnapshot getTrackingSnapshot(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String orderId
    ) {
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        enforceOwnership(user, order);
        return buildSnapshot(order, Instant.now());
    }

    private TrackingSnapshot buildSnapshot(OrderRecord order, Instant now) {
        RestaurantRecord restaurant = restaurantRepository.findById(order.restaurantId()).orElse(null);
        PaymentRecord payment = paymentRepository.findByOrderId(order.id()).orElse(null);
        List<OrderStatusHistoryRecord> history = historyRepository.findByOrderId(order.id());

        // Read optional customer delivery coordinates (may be null; never invent fake coords)
        Double deliveryLat = null;
        Double deliveryLng = null;
        Optional<SqlRow> coordRow = db.execute(SqlStatement.of(
                "SELECT delivery_latitude, delivery_longitude FROM orders WHERE id = ?",
                SqlParameter.text(order.id())
        )).firstRow();
        if (coordRow.isPresent()) {
            SqlRow row = coordRow.get();
            if (!row.isNull("delivery_latitude") && !row.isNull("delivery_longitude")) {
                deliveryLat = row.getDouble("delivery_latitude");
                deliveryLng = row.getDouble("delivery_longitude");
            }
        }

        // Rider status & Redis GEO lookup (handles Redis unavailability safely)
        boolean riderOffline = false;
        String riderStatusLabel = null;
        RiderLocationView riderLocation = null;
        boolean redisAvailable = true;

        if (order.assignedRiderId() != null) {
            Optional<RiderRecord> riderOpt = riderCapacityRepository.findById(order.assignedRiderId());
            if (riderOpt.isPresent()) {
                RiderStatus st = riderOpt.get().status();
                riderStatusLabel = st.name();
                riderOffline = st == RiderStatus.OFFLINE || st == RiderStatus.UNAVAILABLE;
            }
            try {
                Optional<Point> posOpt = locationStore.getRiderCoordinates(order.assignedRiderId());
                Optional<Instant> seenOpt = locationStore.getLastSeen(order.assignedRiderId());
                if (posOpt.isPresent()) {
                    Instant updatedAt = seenOpt.orElse(null);
                    boolean stale = updatedAt == null
                            || Duration.between(updatedAt, now).compareTo(staleThreshold) > 0;
                    riderLocation = new RiderLocationView(
                            posOpt.get().getY(),
                            posOpt.get().getX(),
                            updatedAt,
                            stale
                    );
                }
            } catch (RuntimeException ex) {
                redisAvailable = false;
            }
        }

        // Use customer delivery coords once picked up; otherwise restaurant pickup coords
        Double targetLat = (order.status() == OrderStatus.PICKED_UP && deliveryLat != null)
                ? deliveryLat
                : (restaurant == null ? null : restaurant.pickupLatitude());
        Double targetLng = (order.status() == OrderStatus.PICKED_UP && deliveryLng != null)
                ? deliveryLng
                : (restaurant == null ? null : restaurant.pickupLongitude());

        EtaEngineService.EtaResult eta;
        if (!redisAvailable) {
            eta = EtaEngineService.EtaResult.unavailable(
                    "Live tracking store (Redis GEO) is temporarily unavailable", now, null, false);
        } else if (order.assignedRiderId() == null) {
            eta = EtaEngineService.EtaResult.unavailable("Waiting for a rider to be assigned", now, null, false);
        } else if (order.status() == OrderStatus.DELIVERED || order.status() == OrderStatus.CANCELLED) {
            eta = EtaEngineService.EtaResult.unavailable(
                    order.status() == OrderStatus.DELIVERED ? "Order has been delivered" : "Order was cancelled",
                    now, riderLocation == null ? null : riderLocation.updatedAt(), false);
        } else {
            eta = etaEngine.calculate(
                    riderLocation == null ? null : riderLocation.lat(),
                    riderLocation == null ? null : riderLocation.lng(),
                    targetLat,
                    targetLng,
                    riderLocation == null ? null : riderLocation.updatedAt(),
                    now
            );
        }

        RestaurantLocationView restView = restaurant == null
                ? null
                : new RestaurantLocationView(
                        restaurant.id(),
                        restaurant.name(),
                        restaurant.address(),
                        restaurant.pickupLatitude(),
                        restaurant.pickupLongitude());

        CoordsView deliveryView = (deliveryLat != null && deliveryLng != null)
                ? new CoordsView(deliveryLat, deliveryLng)
                : null;

        return new TrackingSnapshot(
                order.id(),
                order.status().name(),
                order.deliveryAddress(),
                order.assignedRiderId(),
                riderStatusLabel,
                riderOffline,
                redisAvailable,
                payment == null ? "UNPAID" : payment.status().name(),
                payment == null ? null : payment.updatedAt(),
                restView,
                deliveryView,
                riderLocation,
                eta,
                history,
                now
        );
    }

    private void enforceOwnership(AuthenticatedUser user, OrderRecord order) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() == UserRole.CUSTOMER) {
            String callerCustomerId = user.customerId() != null ? user.customerId() : user.userId();
            if (order.customerId().equals(callerCustomerId)) {
                return;
            }
        }
        if (user.role() == UserRole.RESTAURANT
                && user.restaurantId() != null
                && user.restaurantId().equals(order.restaurantId())) {
            return;
        }
        if (user.role() == UserRole.RIDER
                && user.riderId() != null
                && user.riderId().equals(order.assignedRiderId())) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not authorized to track this order");
    }

    public static String statusMessage(OrderStatus status, boolean riderOffline, RiderLocationView location) {
        if (riderOffline && (status == OrderStatus.READY || status == OrderStatus.ASSIGNED || status == OrderStatus.PICKED_UP)) {
            return "Your assigned rider appears offline; we are waiting for their next location update.";
        }
        if (location != null && location.stale()
                && (status == OrderStatus.ASSIGNED || status == OrderStatus.PICKED_UP)) {
            return "Your rider's latest location is stale. Tracking will resume when a fresh GPS ping arrives.";
        }
        return switch (status) {
            case PLACED, CREATED -> "Your order has been placed.";
            case ACCEPTED, PENDING_ASSIGNMENT -> "The restaurant has accepted your order.";
            case PREPARING -> "Your food is being prepared.";
            case READY, READY_FOR_PICKUP -> "Your order is ready for pickup.";
            case ASSIGNED -> "A rider has been assigned and is heading to the restaurant.";
            case PICKED_UP -> "Your rider has picked up your order.";
            case DELIVERED -> "Your order has been delivered.";
            case CANCELLED -> "Your order was cancelled.";
        };
    }

    public record CoordsView(double lat, double lng) {}

    public record RestaurantLocationView(String id, String name, String address, double lat, double lng) {}

    public record RiderLocationView(double lat, double lng, Instant updatedAt, boolean stale) {}

    public record TrackingSnapshot(
            String orderId,
            String status,
            String deliveryAddress,
            String assignedRiderId,
            String riderStatus,
            boolean riderOffline,
            boolean redisAvailable,
            String paymentStatus,
            Instant paymentUpdatedAt,
            RestaurantLocationView restaurant,
            CoordsView deliveryLocation,
            RiderLocationView riderLocation,
            EtaEngineService.EtaResult eta,
            List<OrderStatusHistoryRecord> timeline,
            Instant generatedAt
    ) {}
}
