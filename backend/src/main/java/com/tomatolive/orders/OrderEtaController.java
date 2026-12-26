package com.tomatolive.orders;

import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.domain.UserRole;
import com.tomatolive.geo.EtaCalculator;
import com.tomatolive.geo.RiderGeoLocationService;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Live ETA endpoint combining static restaurant pickup coordinates with live Redis GEO rider coordinates.
 */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderEtaController {

    private final OrderRepository orderRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderGeoLocationService geoService;
    private final EtaCalculator etaCalculator;

    public OrderEtaController(
            OrderRepository orderRepository,
            RestaurantRepository restaurantRepository,
            RiderGeoLocationService geoService,
            EtaCalculator etaCalculator
    ) {
        this.orderRepository = orderRepository;
        this.restaurantRepository = restaurantRepository;
        this.geoService = geoService;
        this.etaCalculator = etaCalculator;
    }

    @GetMapping("/{orderId}/eta")
    public Map<String, Object> getOrderEta(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String orderId
    ) {
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        enforceAccess(user, order);

        RestaurantRecord restaurant = restaurantRepository.findById(order.restaurantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found"));

        if (order.assignedRiderId() == null) {
            return Map.of(
                    "orderId", orderId,
                    "status", order.status().name(),
                    "etaAvailable", false,
                    "message", "No rider assigned yet",
                    "timestamp", Instant.now().toString()
            );
        }

        Optional<Point> riderPos = geoService.getRiderCoordinates(order.assignedRiderId());
        if (riderPos.isEmpty()) {
            return Map.of(
                    "orderId", orderId,
                    "status", order.status().name(),
                    "riderId", order.assignedRiderId(),
                    "etaAvailable", false,
                    "message", "Waiting for live rider GPS location",
                    "timestamp", Instant.now().toString()
            );
        }

        Point point = riderPos.get();
        EtaCalculator.EtaEstimate estimate = etaCalculator.estimate(
                point.getY(), point.getX(),
                restaurant.pickupLatitude(), restaurant.pickupLongitude(),
                true
        );

        return Map.of(
                "orderId", orderId,
                "status", order.status().name(),
                "riderId", order.assignedRiderId(),
                "etaAvailable", true,
                "riderLatitude", point.getY(),
                "riderLongitude", point.getX(),
                "distanceKm", estimate.distanceKm(),
                "etaMinutes", estimate.etaMinutes(),
                "source", "redis-geo",
                "timestamp", Instant.now().toString()
        );
    }

    private void enforceAccess(AuthenticatedUser user, OrderRecord order) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() == UserRole.CUSTOMER
                && order.customerId().equals(user.customerId() != null ? user.customerId() : user.userId())) {
            return;
        }
        if (user.role() == UserRole.RESTAURANT && order.restaurantId().equals(user.restaurantId())) {
            return;
        }
        if (user.role() == UserRole.RIDER && order.assignedRiderId() != null && order.assignedRiderId().equals(user.riderId())) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
