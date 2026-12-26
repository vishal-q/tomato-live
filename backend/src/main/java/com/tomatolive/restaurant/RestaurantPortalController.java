package com.tomatolive.restaurant;

import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.domain.OrderRecord;
import com.tomatolive.domain.OrderStateMachine;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.domain.UserRole;
import com.tomatolive.repository.OrderRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Restaurant (Merchant) dashboard APIs scoped strictly to the authenticated restaurant_id.
 */
@RestController
@RequestMapping("/api/v1/restaurant-portal")
public class RestaurantPortalController {

    private final SqlDatabaseClient db;
    private final RestaurantRepository restaurantRepository;
    private final OrderRepository orderRepository;
    private final OrderEventHub eventHub;

    public RestaurantPortalController(
            SqlDatabaseClient db,
            RestaurantRepository restaurantRepository,
            OrderRepository orderRepository,
            OrderEventHub eventHub
    ) {
        this.db = db;
        this.restaurantRepository = restaurantRepository;
        this.orderRepository = orderRepository;
        this.eventHub = eventHub;
    }

    @GetMapping("/me")
    public RestaurantRecord getMyRestaurant(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) String restaurantId
    ) {
        String id = resolveRestaurantId(user, restaurantId);
        return restaurantRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found"));
    }

    @GetMapping("/orders")
    public List<Map<String, Object>> listRestaurantOrders(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) String restaurantId
    ) {
        String id = resolveRestaurantId(user, restaurantId);
        SqlResult result = db.execute(SqlStatement.of("""
                SELECT id, customer_id, assigned_rider_id, status, total_cents, currency,
                       delivery_address, version, created_at, updated_at
                FROM orders
                WHERE restaurant_id = ?
                ORDER BY created_at DESC
                LIMIT 100
                """, SqlParameter.text(id)));
        return result.rows().stream().map(r -> r.values()).toList();
    }

    @PostMapping("/orders/{orderId}/preparing")
    public Map<String, Object> startPreparing(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String orderId
    ) {
        return transitionOrder(user, orderId, OrderStatus.PREPARING, "Kitchen started preparing order");
    }

    @PostMapping("/orders/{orderId}/ready")
    public Map<String, Object> markReadyForPickup(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String orderId
    ) {
        return transitionOrder(user, orderId, OrderStatus.READY_FOR_PICKUP, "Order ready for rider pickup");
    }

    @PostMapping("/status")
    public RestaurantRecord setOpenStatus(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam boolean open,
            @RequestParam(required = false) String restaurantId
    ) {
        String id = resolveRestaurantId(user, restaurantId);
        db.execute(SqlStatement.of("""
                UPDATE restaurants
                SET is_open = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                SqlParameter.bool(open),
                SqlParameter.text(Instant.now().toString()),
                SqlParameter.text(id)
        ));
        return restaurantRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found"));
    }

    private Map<String, Object> transitionOrder(
            AuthenticatedUser user,
            String orderId,
            OrderStatus targetStatus,
            String note
    ) {
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        if (user.role() != UserRole.ADMIN && !order.restaurantId().equals(user.restaurantId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Order does not belong to this restaurant");
        }
        if (!OrderStateMachine.canTransition(order.status(), targetStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Illegal transition from " + order.status() + " to " + targetStatus);
        }

        Instant now = Instant.now();
        String nowIso = now.toString();
        boolean updated = db.inTransaction(tx -> {
            SqlResult res = tx.execute(SqlStatement.of("""
                    UPDATE orders
                    SET status = ?,
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                      AND status = ?
                      AND version = ?
                    """,
                    SqlParameter.text(targetStatus.name()),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(orderId),
                    SqlParameter.text(order.status().name()),
                    SqlParameter.integer(order.version())
            ));
            if (res.affectedRowCount() != 1L) {
                tx.rollback();
                return false;
            }
            tx.execute(SqlStatement.of("""
                    INSERT INTO order_status_history (
                        id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(orderId),
                    SqlParameter.text(order.status().name()),
                    SqlParameter.text(targetStatus.name()),
                    SqlParameter.text(user.role().name()),
                    SqlParameter.text(user.userId()),
                    SqlParameter.text(note),
                    SqlParameter.text(nowIso)
            ));
            return true;
        });

        if (!updated) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order was updated concurrently; retry");
        }

        eventHub.publish(orderId, "order.status", Map.of(
                "orderId", orderId,
                "status", targetStatus.name(),
                "note", note,
                "timestamp", nowIso
        ));
        return Map.of("orderId", orderId, "status", targetStatus.name());
    }

    private String resolveRestaurantId(AuthenticatedUser user, String requestedId) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (user.role() == UserRole.ADMIN && requestedId != null && !requestedId.isBlank()) {
            return requestedId;
        }
        if (user.restaurantId() != null && !user.restaurantId().isBlank()) {
            return user.restaurantId();
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Restaurant profile required");
    }
}
