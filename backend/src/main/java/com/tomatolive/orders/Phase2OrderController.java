package com.tomatolive.orders;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.db.SqlDatabaseClient;
import com.tomatolive.db.SqlParameter;
import com.tomatolive.db.SqlResult;
import com.tomatolive.db.SqlRow;
import com.tomatolive.db.SqlStatement;
import com.tomatolive.dispatch.DispatchEventPublisher;
import com.tomatolive.dispatch.DispatchOfferService;
import com.tomatolive.domain.IdempotencyRecord;
import com.tomatolive.domain.MenuItemRecord;
import com.tomatolive.domain.OrderStateMachine;
import com.tomatolive.domain.OrderStatus;
import com.tomatolive.domain.OrderStatusHistoryRecord;
import com.tomatolive.domain.RestaurantRecord;
import com.tomatolive.domain.UserRole;
import com.tomatolive.repository.IdempotencyRepository;
import com.tomatolive.repository.OrderStatusHistoryRepository;
import com.tomatolive.repository.RestaurantRepository;
import com.tomatolive.security.AuthenticatedUser;
import com.tomatolive.sse.OrderEventHub;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Phase 2 Order Management API enforcing:
 *   - Exact required endpoints: POST /api/orders, GET /api/orders/{id}, POST /api/orders/{id}/status
 *   - Exact required response fields: { id, status, total } plus additive fields
 *   - Strict state machine: PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED (+ cancellation rules)
 *   - Role & ownership authorization on every read and status transition
 *   - Atomic Idempotency-Key support with payload hashing and conflict rejection
 *   - Immutable item price/name snapshots and server-calculated subtotal, deliveryFee, total
 */
@RestController
@RequestMapping("/api/orders")
public class Phase2OrderController {

    private final SqlDatabaseClient db;
    private final RestaurantRepository restaurantRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final OrderEventHub eventHub;
    private final ObjectMapper objectMapper;
    private final long defaultDeliveryFeeCents;
    private final DispatchEventPublisher dispatchPublisher;
    private final DispatchOfferService dispatchOfferService;

    @Autowired
    public Phase2OrderController(
            SqlDatabaseClient db,
            RestaurantRepository restaurantRepository,
            IdempotencyRepository idempotencyRepository,
            OrderStatusHistoryRepository historyRepository,
            OrderEventHub eventHub,
            ObjectMapper objectMapper,
            @Value("${tomato.orders.delivery-fee-cents:399}") long defaultDeliveryFeeCents,
            DispatchEventPublisher dispatchPublisher,
            DispatchOfferService dispatchOfferService
    ) {
        this.db = db;
        this.restaurantRepository = restaurantRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.historyRepository = historyRepository;
        this.eventHub = eventHub;
        this.objectMapper = objectMapper;
        this.defaultDeliveryFeeCents = Math.max(0L, defaultDeliveryFeeCents);
        this.dispatchPublisher = dispatchPublisher;
        this.dispatchOfferService = dispatchOfferService;
    }

    // Preserved constructor overload for Phase 2 unit tests without dispatch broker
    public Phase2OrderController(
            SqlDatabaseClient db,
            RestaurantRepository restaurantRepository,
            IdempotencyRepository idempotencyRepository,
            OrderStatusHistoryRepository historyRepository,
            OrderEventHub eventHub,
            ObjectMapper objectMapper,
            long defaultDeliveryFeeCents
    ) {
        this(db, restaurantRepository, idempotencyRepository, historyRepository,
                eventHub, objectMapper, defaultDeliveryFeeCents, null, null);
    }

    @PostMapping
    public ResponseEntity<?> createOrder(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreatePhase2OrderRequest request
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        if (user.role() != UserRole.CUSTOMER && user.role() != UserRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only customers can place orders");
        }

        String customerId = user.customerId() != null ? user.customerId() : user.userId();
        String normalizedKey = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim();
        String scope = "POST /api/orders:" + customerId;
        String requestHash = canonicalRequestHash(customerId, request);
        Instant now = Instant.now();

        if (normalizedKey != null) {
            boolean claimed = idempotencyRepository.tryClaim(
                    normalizedKey, scope, requestHash, Duration.ofHours(24), now);
            if (!claimed) {
                Optional<IdempotencyRecord> existing = idempotencyRepository.findByKey(normalizedKey);
                if (existing.isPresent()) {
                    IdempotencyRecord record = existing.get();
                    if (!scope.equals(record.requestScope()) || !requestHash.equals(record.requestHash())) {
                        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                                "Idempotency-Key already used with a different request payload");
                    }
                    if ("COMPLETED".equals(record.status()) && record.responseCode() != null) {
                        return ResponseEntity.status(record.responseCode())
                                .contentType(MediaType.APPLICATION_JSON)
                                .body(record.responseBody());
                    }
                    if ("IN_PROGRESS".equals(record.status())) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "Order request with this Idempotency-Key is currently being processed");
                    }
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Previous request with this Idempotency-Key failed; use a new key");
                }
            }
        }

        try {
            Phase2OrderResponse created = persistOrder(customerId, request, user, now);
            String json = objectMapper.writeValueAsString(created);
            if (normalizedKey != null) {
                idempotencyRepository.markCompleted(normalizedKey, HttpStatus.CREATED.value(), json, now);
            }
            eventHub.publish(created.id(), "order.status", Map.of(
                    "orderId", created.id(),
                    "status", created.status().name(),
                    "timestamp", now.toString()
            ));
            return ResponseEntity.status(HttpStatus.CREATED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(json);
        } catch (ResponseStatusException rse) {
            if (normalizedKey != null) {
                idempotencyRepository.markFailed(normalizedKey, now);
            }
            throw rse;
        } catch (RuntimeException | JsonProcessingException ex) {
            if (normalizedKey != null) {
                idempotencyRepository.markFailed(normalizedKey, now);
            }
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create order");
        }
    }

    @GetMapping
    public List<Phase2OrderResponse> listOrders(@AuthenticationPrincipal AuthenticatedUser user) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        SqlResult result;
        if (user.role() == UserRole.ADMIN) {
            result = db.execute(SqlStatement.of("""
                    SELECT id, customer_id, restaurant_id, assigned_rider_id, status,
                           subtotal_cents, delivery_fee_cents, total_cents, currency,
                           delivery_address, version, created_at, updated_at
                    FROM orders
                    ORDER BY created_at DESC
                    LIMIT 100
                    """));
        } else if (user.role() == UserRole.RESTAURANT && user.restaurantId() != null) {
            result = db.execute(SqlStatement.of("""
                    SELECT id, customer_id, restaurant_id, assigned_rider_id, status,
                           subtotal_cents, delivery_fee_cents, total_cents, currency,
                           delivery_address, version, created_at, updated_at
                    FROM orders
                    WHERE restaurant_id = ?
                    ORDER BY created_at DESC
                    LIMIT 100
                    """, SqlParameter.text(user.restaurantId())));
        } else if (user.role() == UserRole.RIDER && user.riderId() != null) {
            result = db.execute(SqlStatement.of("""
                    SELECT id, customer_id, restaurant_id, assigned_rider_id, status,
                           subtotal_cents, delivery_fee_cents, total_cents, currency,
                           delivery_address, version, created_at, updated_at
                    FROM orders
                    WHERE assigned_rider_id = ?
                       OR EXISTS (
                           SELECT 1 FROM dispatch_offers dof
                           WHERE dof.order_id = orders.id
                             AND dof.rider_id = ?
                             AND dof.status = 'PENDING'
                             AND dof.expires_at > ?
                       )
                    ORDER BY created_at DESC
                    LIMIT 100
                    """,
                    SqlParameter.text(user.riderId()),
                    SqlParameter.text(user.riderId()),
                    SqlParameter.text(Instant.now().toString())));
        } else {
            String customerId = user.customerId() != null ? user.customerId() : user.userId();
            result = db.execute(SqlStatement.of("""
                    SELECT id, customer_id, restaurant_id, assigned_rider_id, status,
                           subtotal_cents, delivery_fee_cents, total_cents, currency,
                           delivery_address, version, created_at, updated_at
                    FROM orders
                    WHERE customer_id = ?
                    ORDER BY created_at DESC
                    LIMIT 100
                    """, SqlParameter.text(customerId)));
        }
        return result.rows().stream()
                .map(row -> mapOrderResponse(row, List.of(), List.of()))
                .toList();
    }

    @GetMapping("/{id}")
    public Phase2OrderResponse getOrder(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String orderId
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        SqlRow row = findOrderRow(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        enforceReadAccess(user, row);

        List<OrderItemSnapshot> items = findOrderItems(orderId);
        List<OrderStatusHistoryRecord> history = historyRepository.findByOrderId(orderId);
        return mapOrderResponse(row, items, history);
    }

    @PostMapping("/{id}/delivery-coordinates")
    public Map<String, Object> saveDeliveryCoordinates(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String orderId,
            @Valid @RequestBody DeliveryCoordinatesRequest request
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        SqlRow row = findOrderRow(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        enforceReadAccess(user, row);
        if (!Double.isFinite(request.lat()) || request.lat() < -90.0 || request.lat() > 90.0
                || !Double.isFinite(request.lng()) || request.lng() < -180.0 || request.lng() > 180.0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Coordinates must be finite and in valid ranges");
        }
        Instant now = Instant.now();
        db.execute(SqlStatement.of("""
                UPDATE orders
                SET delivery_latitude = ?,
                    delivery_longitude = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                SqlParameter.real(request.lat()),
                SqlParameter.real(request.lng()),
                SqlParameter.text(now.toString()),
                SqlParameter.text(orderId)
        ));
        return Map.of(
                "orderId", orderId,
                "lat", request.lat(),
                "lng", request.lng(),
                "updatedAt", now.toString()
        );
    }

    public record DeliveryCoordinatesRequest(
            @NotNull Double lat,
            @NotNull Double lng
    ) {}

    @PostMapping("/{id}/status")
    public Phase2OrderResponse updateOrderStatus(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable("id") String orderId,
            @Valid @RequestBody UpdateOrderStatusRequest request
    ) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        SqlRow row = findOrderRow(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

        OrderStatus currentStatus = OrderStatus.valueOf(row.getString("status"));
        OrderStatus targetStatus = request.status();
        long currentVersion = row.getLong("version");
        String customerId = row.getString("customer_id");
        String restaurantId = row.getString("restaurant_id");
        String assignedRiderId = row.getString("assigned_rider_id");

        // 1. Validate legal state machine transition
        if (!OrderStateMachine.canTransition(currentStatus, targetStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Illegal order transition from " + currentStatus + " to " + targetStatus);
        }

        // 2. Validate role permission for this transition
        if (!OrderStateMachine.isRoleAuthorized(user.role(), currentStatus, targetStatus)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Role " + user.role() + " is not permitted to transition order from "
                            + currentStatus + " to " + targetStatus);
        }

        // 3. Validate resource ownership
        enforceStatusOwnership(user, customerId, restaurantId, assignedRiderId, currentStatus, targetStatus);

        Instant now = Instant.now();
        String nowIso = now.toString();
        String note = request.note() == null || request.note().isBlank()
                ? "Status changed to " + targetStatus.name()
                : request.note().trim();
        String claimingRiderId = (user.role() == UserRole.RIDER
                && targetStatus == OrderStatus.PICKED_UP
                && assignedRiderId == null)
                ? user.riderId()
                : assignedRiderId;

        // Prepare async dispatch event strictly when transitioning ACCEPTED -> READY
        DispatchEventPublisher.OrderDispatchEvent pendingDispatchEvent = null;
        if (currentStatus == OrderStatus.ACCEPTED && targetStatus == OrderStatus.READY) {
            Optional<RestaurantRecord> restOpt = restaurantRepository.findById(restaurantId);
            if (restOpt.isPresent()) {
                RestaurantRecord rest = restOpt.get();
                pendingDispatchEvent = new DispatchEventPublisher.OrderDispatchEvent(
                        UUID.randomUUID().toString(),
                        orderId,
                        rest.id(),
                        rest.pickupLatitude(),
                        rest.pickupLongitude(),
                        now
                );
            }
        }
        final DispatchEventPublisher.OrderDispatchEvent dispatchEventToOutbox = pendingDispatchEvent;
        final String dispatchPayloadJson;
        try {
            dispatchPayloadJson = dispatchEventToOutbox == null
                    ? null
                    : objectMapper.writeValueAsString(dispatchEventToOutbox);
        } catch (JsonProcessingException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Failed to serialize dispatch outbox event");
        }

        boolean updated = db.inTransaction(tx -> {
            // Mandatory Phase 3 gate: an unpaid order must NEVER be accepted by a restaurant
            if (currentStatus == OrderStatus.PLACED && targetStatus == OrderStatus.ACCEPTED) {
                Optional<SqlRow> payRow = tx.execute(SqlStatement.of(
                        "SELECT status FROM payments WHERE order_id = ?",
                        SqlParameter.text(orderId)
                )).firstRow();
                String payStatus = payRow.map(r -> r.getString("status")).orElse("UNPAID");
                if (!"SUCCESS".equals(payStatus) && !"SUCCEEDED".equals(payStatus)) {
                    tx.rollback();
                    throw new ResponseStatusException(HttpStatus.PAYMENT_REQUIRED,
                            "Order cannot be accepted until payment is verified (current payment status: "
                                    + payStatus + ")");
                }
            }

            // Extra Phase 5 safety gate: never dispatch an unpaid READY order
            if (currentStatus == OrderStatus.ACCEPTED && targetStatus == OrderStatus.READY) {
                Optional<SqlRow> payRow = tx.execute(SqlStatement.of(
                        "SELECT status FROM payments WHERE order_id = ?",
                        SqlParameter.text(orderId)
                )).firstRow();
                String payStatus = payRow.map(r -> r.getString("status")).orElse("UNPAID");
                if (!"SUCCESS".equals(payStatus) && !"SUCCEEDED".equals(payStatus)) {
                    tx.rollback();
                    throw new ResponseStatusException(HttpStatus.PAYMENT_REQUIRED,
                            "Order cannot be marked READY for dispatch until payment is verified (status: "
                                    + payStatus + ")");
                }
            }

            SqlResult res;
            if (claimingRiderId != null && assignedRiderId == null) {
                res = tx.execute(SqlStatement.of("""
                        UPDATE orders
                        SET status = ?,
                            assigned_rider_id = ?,
                            version = version + 1,
                            updated_at = ?
                        WHERE id = ?
                          AND status = ?
                          AND version = ?
                          AND assigned_rider_id IS NULL
                        """,
                        SqlParameter.text(targetStatus.name()),
                        SqlParameter.text(claimingRiderId),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(orderId),
                        SqlParameter.text(currentStatus.name()),
                        SqlParameter.integer(currentVersion)
                ));
            } else {
                res = tx.execute(SqlStatement.of("""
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
                        SqlParameter.text(currentStatus.name()),
                        SqlParameter.integer(currentVersion)
                ));
            }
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
                    SqlParameter.text(currentStatus.name()),
                    SqlParameter.text(targetStatus.name()),
                    SqlParameter.text(user.role().name()),
                    SqlParameter.text(user.userId()),
                    SqlParameter.text(note),
                    SqlParameter.text(nowIso)
            ));

            // Transactional outbox write: persist READY dispatch event atomically with order update
            if (dispatchEventToOutbox != null && dispatchPayloadJson != null) {
                tx.execute(SqlStatement.of("""
                        INSERT INTO dispatch_events (
                            id, order_id, event_type, payload_json, status, attempts, created_at, updated_at
                        ) VALUES (?, ?, 'ORDER_DISPATCH_REQUESTED', ?, 'PENDING', 0, ?, ?)
                        """,
                        SqlParameter.text(dispatchEventToOutbox.eventId()),
                        SqlParameter.text(orderId),
                        SqlParameter.text(dispatchPayloadJson),
                        SqlParameter.text(nowIso),
                        SqlParameter.text(nowIso)
                ));
            }

            // On DELIVERED or CANCELLED, release committed rider capacity cleanly
            if (targetStatus == OrderStatus.DELIVERED && assignedRiderId != null) {
                tx.execute(SqlStatement.of("""
                        UPDATE riders
                        SET active_orders = active_orders - 1,
                            version = version + 1,
                            updated_at = ?
                        WHERE id = ? AND active_orders > 0
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(assignedRiderId)
                ));
                tx.execute(SqlStatement.of("""
                        UPDATE order_assignments
                        SET status = 'COMPLETED', released_at = ?
                        WHERE order_id = ? AND status = 'ASSIGNED'
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(orderId)
                ));
                tx.execute(SqlStatement.of("""
                        UPDATE rider_capacity_reservations
                        SET status = 'RELEASED', updated_at = ?
                        WHERE order_id = ? AND status IN ('RESERVED', 'COMMITTED')
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(orderId)
                ));
            } else if (targetStatus == OrderStatus.CANCELLED && assignedRiderId != null) {
                tx.execute(SqlStatement.of("""
                        UPDATE riders
                        SET active_orders = active_orders - 1,
                            version = version + 1,
                            updated_at = ?
                        WHERE id = ? AND active_orders > 0
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(assignedRiderId)
                ));
                tx.execute(SqlStatement.of("""
                        UPDATE order_assignments
                        SET status = 'RELEASED', released_at = ?
                        WHERE order_id = ? AND status = 'ASSIGNED'
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(orderId)
                ));
                tx.execute(SqlStatement.of("""
                        UPDATE rider_capacity_reservations
                        SET status = 'RELEASED', updated_at = ?
                        WHERE order_id = ? AND status IN ('RESERVED', 'COMMITTED')
                        """,
                        SqlParameter.text(nowIso),
                        SqlParameter.text(orderId)
                ));
            }
            return true;
        });

        if (!updated) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Order was modified concurrently; please reload and retry");
        }

        // Post-commit: publish READY dispatch asynchronously to RabbitMQ (NEVER run discovery in HTTP thread)
        if (dispatchEventToOutbox != null && dispatchPublisher != null) {
            try {
                dispatchPublisher.publishOrderDispatchRequested(dispatchEventToOutbox);
            } catch (RuntimeException ignored) {
                // Transactional outbox row remains PENDING; DispatchOutboxRelayScheduler retries automatically
            }
        }

        // Post-commit: cancel any PENDING dispatch offers when an order is cancelled mid-dispatch
        if (targetStatus == OrderStatus.CANCELLED && dispatchOfferService != null) {
            dispatchOfferService.cancelPendingOffersForOrder(orderId, now);
        }

        eventHub.publish(orderId, "order.status", Map.of(
                "orderId", orderId,
                "status", targetStatus.name(),
                "note", note,
                "timestamp", nowIso
        ));
        eventHub.publishStatus(orderId, targetStatus.name());
        eventHub.publishDeliveryUpdate(
                orderId,
                OrderTrackingController.statusMessage(targetStatus, false, null)
        );

        SqlRow fresh = findOrderRow(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
        return mapOrderResponse(fresh, findOrderItems(orderId), historyRepository.findByOrderId(orderId));
    }

    private Phase2OrderResponse persistOrder(
            String customerId,
            CreatePhase2OrderRequest request,
            AuthenticatedUser user,
            Instant now
    ) {
        RestaurantRecord restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found"));
        if (!restaurant.open()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Restaurant is currently closed");
        }

        List<String> requestedIds = request.items().stream().map(OrderItemInput::menuItemId).distinct().toList();
        Map<String, MenuItemRecord> menuById = restaurantRepository
                .findMenuItemsByIds(restaurant.id(), requestedIds)
                .stream()
                .collect(Collectors.toMap(MenuItemRecord::id, m -> m));

        long subtotalCents = 0L;
        String currency = "USD";
        List<OrderItemSnapshot> snapshots = new ArrayList<>();
        for (OrderItemInput input : request.items()) {
            MenuItemRecord menuItem = menuById.get(input.menuItemId());
            if (menuItem == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Unavailable or unknown menu item: " + input.menuItemId());
            }
            long lineTotal = Math.multiplyExact(menuItem.priceCents(), input.quantity());
            subtotalCents = Math.addExact(subtotalCents, lineTotal);
            currency = menuItem.currency();
            snapshots.add(new OrderItemSnapshot(
                    UUID.randomUUID().toString(),
                    menuItem.id(),
                    menuItem.name(),
                    input.quantity(),
                    menuItem.priceCents(),
                    lineTotal
            ));
        }

        long deliveryFeeCents = defaultDeliveryFeeCents;
        long totalCents = Math.addExact(subtotalCents, deliveryFeeCents);
        String orderId = "order-" + UUID.randomUUID();
        String nowIso = now.toString();
        String address = request.deliveryAddress().trim();
        String finalCurrency = currency;
        long finalSubtotal = subtotalCents;

        db.inTransaction(tx -> {
            tx.execute(SqlStatement.of("""
                    INSERT INTO orders (
                        id, customer_id, restaurant_id, assigned_rider_id, status,
                        subtotal_cents, delivery_fee_cents, discount_cents, offer_code,
                        total_cents, currency, delivery_address, version, created_at, updated_at
                    ) VALUES (?, ?, ?, NULL, 'PLACED', ?, ?, 0, NULL, ?, ?, ?, 0, ?, ?)
                    """,
                    SqlParameter.text(orderId),
                    SqlParameter.text(customerId),
                    SqlParameter.text(restaurant.id()),
                    SqlParameter.integer(finalSubtotal),
                    SqlParameter.integer(deliveryFeeCents),
                    SqlParameter.integer(totalCents),
                    SqlParameter.text(finalCurrency),
                    SqlParameter.text(address),
                    SqlParameter.text(nowIso),
                    SqlParameter.text(nowIso)
            ));

            for (OrderItemSnapshot item : snapshots) {
                tx.execute(SqlStatement.of("""
                        INSERT INTO order_items (
                            id, order_id, menu_item_id, item_name_snapshot, quantity, unit_price_cents
                        ) VALUES (?, ?, ?, ?, ?, ?)
                        """,
                        SqlParameter.text(item.id()),
                        SqlParameter.text(orderId),
                        SqlParameter.text(item.menuItemId()),
                        SqlParameter.text(item.name()),
                        SqlParameter.integer(item.quantity()),
                        SqlParameter.integer(item.unitPriceCents())
                ));
            }

            tx.execute(SqlStatement.of("""
                    INSERT INTO order_status_history (
                        id, order_id, from_status, to_status, actor_role, actor_id, note, created_at
                    ) VALUES (?, ?, NULL, 'PLACED', ?, ?, 'Order placed by customer', ?)
                    """,
                    SqlParameter.text(UUID.randomUUID().toString()),
                    SqlParameter.text(orderId),
                    SqlParameter.text(user.role().name()),
                    SqlParameter.text(user.userId()),
                    SqlParameter.text(nowIso)
            ));
            return null;
        });

        List<OrderStatusHistoryRecord> history = List.of(new OrderStatusHistoryRecord(
                "initial", orderId, null, OrderStatus.PLACED, user.role().name(), user.userId(),
                "Order placed by customer", now
        ));
        return new Phase2OrderResponse(
                orderId,
                OrderStatus.PLACED,
                totalCents,
                finalSubtotal,
                deliveryFeeCents,
                finalCurrency,
                customerId,
                restaurant.id(),
                null,
                address,
                snapshots,
                history,
                now,
                now
        );
    }

    private Optional<SqlRow> findOrderRow(String orderId) {
        return db.execute(SqlStatement.of("""
                SELECT id, customer_id, restaurant_id, assigned_rider_id, status,
                       subtotal_cents, delivery_fee_cents, total_cents, currency,
                       delivery_address, version, created_at, updated_at
                FROM orders
                WHERE id = ?
                """, SqlParameter.text(orderId))).firstRow();
    }

    private List<OrderItemSnapshot> findOrderItems(String orderId) {
        SqlResult res = db.execute(SqlStatement.of("""
                SELECT id, menu_item_id, item_name_snapshot, quantity, unit_price_cents
                FROM order_items
                WHERE order_id = ?
                ORDER BY id ASC
                """, SqlParameter.text(orderId)));
        return res.rows().stream()
                .map(r -> {
                    long qty = r.getLong("quantity");
                    long unit = r.getLong("unit_price_cents");
                    return new OrderItemSnapshot(
                            r.getString("id"),
                            r.getString("menu_item_id"),
                            r.getString("item_name_snapshot"),
                            (int) qty,
                            unit,
                            unit * qty
                    );
                })
                .toList();
    }

    private void enforceReadAccess(AuthenticatedUser user, SqlRow row) {
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        String customerId = row.getString("customer_id");
        String restaurantId = row.getString("restaurant_id");
        String assignedRiderId = row.getString("assigned_rider_id");

        if (user.role() == UserRole.CUSTOMER
                && customerId.equals(user.customerId() != null ? user.customerId() : user.userId())) {
            return;
        }
        if (user.role() == UserRole.RESTAURANT
                && user.restaurantId() != null
                && user.restaurantId().equals(restaurantId)) {
            return;
        }
        if (user.role() == UserRole.RIDER && user.riderId() != null) {
            if (user.riderId().equals(assignedRiderId)) {
                return;
            }
            String orderId = row.getString("id");
            boolean hasActiveOffer = db.execute(SqlStatement.of("""
                    SELECT id FROM dispatch_offers
                    WHERE order_id = ?
                      AND rider_id = ?
                      AND status = 'PENDING'
                      AND expires_at > ?
                    LIMIT 1
                    """,
                    SqlParameter.text(orderId),
                    SqlParameter.text(user.riderId()),
                    SqlParameter.text(Instant.now().toString())
            )).firstRow().isPresent();
            if (hasActiveOffer) {
                return;
            }
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not authorized to access this order");
    }

    private void enforceStatusOwnership(
            AuthenticatedUser user,
            String customerId,
            String restaurantId,
            String assignedRiderId,
            OrderStatus from,
            OrderStatus to
    ) {
        if (user.role() == UserRole.ADMIN) {
            return;
        }
        if (user.role() == UserRole.CUSTOMER) {
            String callerCustomerId = user.customerId() != null ? user.customerId() : user.userId();
            if (!customerId.equals(callerCustomerId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Order belongs to another customer");
            }
            return;
        }
        if (user.role() == UserRole.RESTAURANT) {
            if (user.restaurantId() == null || !user.restaurantId().equals(restaurantId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Order belongs to another restaurant");
            }
            return;
        }
        if (user.role() == UserRole.RIDER) {
            if (user.riderId() == null) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Rider profile required");
            }
            boolean claimingReadyOrder = from == OrderStatus.READY
                    && to == OrderStatus.PICKED_UP
                    && assignedRiderId == null;
            if (!claimingReadyOrder && !user.riderId().equals(assignedRiderId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Order is assigned to another rider");
            }
        }
    }

    private static Phase2OrderResponse mapOrderResponse(
            SqlRow row,
            List<OrderItemSnapshot> items,
            List<OrderStatusHistoryRecord> history
    ) {
        return new Phase2OrderResponse(
                row.getString("id"),
                OrderStatus.valueOf(row.getString("status")),
                row.getLong("total_cents"),
                row.getLong("subtotal_cents"),
                row.getLong("delivery_fee_cents"),
                row.getString("currency"),
                row.getString("customer_id"),
                row.getString("restaurant_id"),
                row.getString("assigned_rider_id"),
                row.getString("delivery_address"),
                items,
                history,
                Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at"))
        );
    }

    static String canonicalRequestHash(String customerId, CreatePhase2OrderRequest request) {
        String normalizedItems = request.items().stream()
                .sorted(Comparator.comparing(OrderItemInput::menuItemId))
                .map(i -> i.menuItemId().trim() + ":" + i.quantity())
                .collect(Collectors.joining(","));
        String canonical = customerId + "|" + request.restaurantId().trim() + "|"
                + request.deliveryAddress().trim() + "|" + normalizedItems;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record OrderItemInput(
            @NotBlank String menuItemId,
            @Min(1) @Max(100) int quantity
    ) {}

    public record CreatePhase2OrderRequest(
            @NotBlank String restaurantId,
            @NotBlank String deliveryAddress,
            @NotEmpty @Valid List<OrderItemInput> items
    ) {}

    public record UpdateOrderStatusRequest(
            @NotNull OrderStatus status,
            String note
    ) {}

    public record OrderItemSnapshot(
            String id,
            String menuItemId,
            String name,
            int quantity,
            long unitPriceCents,
            long lineTotalCents
    ) {}

    public record Phase2OrderResponse(
            String id,
            OrderStatus status,
            long total,
            long subtotal,
            long deliveryFee,
            String currency,
            String customerId,
            String restaurantId,
            String assignedRiderId,
            String deliveryAddress,
            List<OrderItemSnapshot> items,
            List<OrderStatusHistoryRecord> history,
            Instant createdAt,
            Instant updatedAt
    ) {}
}
